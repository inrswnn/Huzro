package main

import (
	"context"
	"encoding/json"
	"net/url"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/coder/websocket"
)

func join(t *testing.T, s *Server, tsURL string, name string) (int64, string) {
	t.Helper()
	id, code, err := s.CreateInvite(name, 365)
	if err != nil {
		t.Fatal(err)
	}
	_, tok := mustRedeem(t, s, code)
	return id, tok
}

func mustRedeem(t *testing.T, s *Server, code string) (Account, string) {
	t.Helper()
	a, tok, err := s.RedeemInvite(code)
	if err != nil {
		t.Fatal(err)
	}
	return a, tok
}

func dialPhone(t *testing.T, base, token, name string) *websocket.Conn {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	ws, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(base, "http")+"/ws/device?token="+url.QueryEscape(token)+"&name="+url.QueryEscape(name), nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ws.Close(websocket.StatusNormalClosure, "") })
	return ws
}

func readMsg(t *testing.T, ws *websocket.Conn) map[string]any {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	_, data, err := ws.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	var m map[string]any
	_ = json.Unmarshal(data, &m)
	return m
}

func waitFor(cond func() bool) bool {
	for i := 0; i < 100; i++ {
		if cond() {
			return true
		}
		time.Sleep(30 * time.Millisecond)
	}
	return false
}

func TestInviteJoinFlow(t *testing.T) {
	s, ts := newTestServer(t)
	c, b := call(t, ts, "POST", "/api/admin/invites", map[string]any{"name": "Budi", "days": 365}, tok)
	if c != 200 {
		t.Fatalf("invite: %d %s", c, b)
	}
	var inv map[string]any
	_ = json.Unmarshal(b, &inv)
	code := str(inv["code"])
	if !strings.HasPrefix(code, "HZ-") {
		t.Fatalf("code: %s", code)
	}
	c, b = call(t, ts, "POST", "/api/join", map[string]any{"code": strings.ToLower(code)}, "")
	if c != 200 || !strings.Contains(string(b), `"token":"hz_`) {
		t.Fatalf("join: %d %s", c, b)
	}
	var j map[string]any
	_ = json.Unmarshal(b, &j)
	btok := str(j["token"])
	if c, _ := call(t, ts, "POST", "/api/join", map[string]any{"code": code}, ""); c != 400 {
		t.Fatalf("invite reused: %d", c)
	}
	c, b = call(t, ts, "GET", "/api/me", nil, btok)
	if c != 200 || !strings.Contains(string(b), `"name":"Budi"`) || !strings.Contains(string(b), `"owner":false`) {
		t.Fatalf("me: %d %s", c, b)
	}
	// the owner list has no tokens
	_, b = call(t, ts, "GET", "/api/admin/accounts", nil, tok)
	if !strings.Contains(string(b), `"Budi"`) || strings.Contains(string(b), "hz_") || strings.Contains(string(b), "token_hash") {
		t.Fatalf("admin list leaks or misses: %s", b)
	}
	if row := s.db.One(`SELECT token_hash FROM accounts WHERE name='Budi'`); str(row["token_hash"]) == btok {
		t.Fatal("token stored in clear text")
	}
	// buyers cannot use admin routes or manage the world
	for _, p := range []string{"/api/admin/accounts"} {
		if c, _ := call(t, ts, "GET", p, nil, btok); c != 403 {
			t.Fatalf("%s want 403, got %d", p, c)
		}
	}
	if c, _ := call(t, ts, "POST", "/api/admin/invites", map[string]any{"name": "x"}, btok); c != 403 {
		t.Fatalf("buyer made an invite: %d", c)
	}
	// suspend: the buyer token stops working
	id, _ := num(j["account"])
	if c, _ := call(t, ts, "POST", "/api/admin/accounts/"+str(int64(id))+"/status", map[string]any{"status": "suspended"}, tok); c != 200 {
		t.Fatalf("suspend: %d", c)
	}
	if c, _ := call(t, ts, "GET", "/api/me", nil, btok); c != 401 {
		t.Fatalf("suspended buyer still in: %d", c)
	}
	if c, _ := call(t, ts, "POST", "/api/admin/accounts/1/status", map[string]any{"status": "suspended"}, tok); c != 404 {
		t.Fatalf("owner could suspend itself: %d", c)
	}
}

func TestBuyersAreIsolated(t *testing.T) {
	s, ts := newTestServer(t)
	_, budi := join(t, s, ts.URL, "Budi")
	_, sari := join(t, s, ts.URL, "Sari")
	// owner data that existed before
	call(t, ts, "POST", "/api/tasks", map[string]any{"goal": "owner secret task"}, tok)
	call(t, ts, "POST", "/api/memory/push", []byte(`{"owner":"memory"}`), tok)
	call(t, ts, "POST", "/api/schedules", map[string]any{"goal": "owner schedule", "kind": "daily", "time": "08:00"}, tok)
	s.kb.Add(ownerID, "owner.txt", []byte("Owner private price list."))

	_, b := call(t, ts, "GET", "/api/tasks", nil, budi)
	if strings.Contains(string(b), "owner secret") {
		t.Fatalf("buyer sees owner tasks: %s", b)
	}
	if c, _ := call(t, ts, "GET", "/api/memory/pull", nil, budi); c != 404 {
		t.Fatalf("buyer pulled owner memory: %d", c)
	}
	if _, b = call(t, ts, "GET", "/api/schedules", nil, budi); strings.Contains(string(b), "owner schedule") {
		t.Fatalf("buyer sees owner schedules: %s", b)
	}
	if _, b = call(t, ts, "POST", "/api/kb/search", map[string]any{"q": "price list"}, budi); strings.Contains(string(b), "Owner private") {
		t.Fatalf("buyer searched owner KB: %s", b)
	}

	// three phones, two with the same name, plus a name that tries to look like another account
	po := dialPhone(t, ts.URL, tok, "Phone")
	readMsg(t, po) // the owner's queued task
	pb := dialPhone(t, ts.URL, budi, "Phone")
	ps := dialPhone(t, ts.URL, sari, "a2/Phone")
	if !waitFor(func() bool { return len(s.hub.OnlineAll()) == 3 }) {
		t.Fatalf("online: %v", s.hub.OnlineAll())
	}
	for _, k := range s.hub.OnlineAll() {
		if strings.Count(k, "/") > 1 {
			t.Fatalf("phone name escaped its account: %v", s.hub.OnlineAll())
		}
	}
	_, b = call(t, ts, "GET", "/api/devices", nil, budi)
	if strings.Count(string(b), `"name"`) != 1 || strings.Contains(string(b), "a2/") {
		t.Fatalf("buyer devices: %s", b)
	}
	// Budi's task reaches Budi's phone only
	_, b = call(t, ts, "POST", "/api/tasks", map[string]any{"goal": "budi task"}, budi)
	if !strings.Contains(string(b), `"sent"`) || strings.Contains(string(b), "a2/") {
		t.Fatalf("budi task: %s", b)
	}
	if m := readMsg(t, pb); m["goal"] != "budi task" {
		t.Fatalf("budi phone got %v", m)
	}
	// Sari's phone tries to mark Budi's task done: ignored
	var tid int64
	if r := s.db.One(`SELECT id FROM tasks WHERE goal='budi task'`); r != nil {
		f, _ := num(r["id"])
		tid = int64(f)
	}
	up, _ := json.Marshal(map[string]any{"type": "task_update", "task_id": tid, "status": "done", "result": "hijack"})
	_ = ps.Write(context.Background(), websocket.MessageText, up)
	time.Sleep(150 * time.Millisecond)
	if r := s.db.One(`SELECT status FROM tasks WHERE id=?`, tid); str(r["status"]) == "done" {
		t.Fatal("another account's phone updated the task")
	}
	// screenshots and commands to another buyer's phone name stay inside the caller's account
	if c, b := call(t, ts, "POST", "/api/devices/Phone/command", map[string]any{"type": "stop"}, sari); c != 200 || strings.Contains(string(b), `"sent":true`) {
		t.Fatalf("sari stopped someone else's Phone: %d %s", c, b)
	}
	// owner does not see buyers' tasks either
	if _, b = call(t, ts, "GET", "/api/tasks", nil, tok); strings.Contains(string(b), "budi task") {
		t.Fatalf("owner sees buyer task: %s", b)
	}
	// buyers get the public world view
	_ = po
}

type tgCapture struct {
	mu   sync.Mutex
	msgs []url.Values
}

func (c *tgCapture) hook(method string, f url.Values) map[string]any {
	c.mu.Lock()
	defer c.mu.Unlock()
	f.Set("_method", method)
	c.msgs = append(c.msgs, f)
	return map[string]any{"ok": true, "result": map[string]any{"message_id": float64(len(c.msgs))}}
}

func (c *tgCapture) last(chat string) url.Values {
	c.mu.Lock()
	defer c.mu.Unlock()
	for i := len(c.msgs) - 1; i >= 0; i-- {
		if c.msgs[i].Get("chat_id") == chat {
			return c.msgs[i]
		}
	}
	return url.Values{}
}

func tgMsg(chat, text string) map[string]any {
	return map[string]any{"message": map[string]any{"text": text, "chat": map[string]any{"id": chat, "type": "private"}}}
}

func TestTelegramSharedBot(t *testing.T) {
	s, ts := newTestServer(t)
	s.cfg.TelegramToken = "x"
	s.tg = NewTelegram(s)
	cap := &tgCapture{}
	s.tg.sendHook = cap.hook
	s.db.Put("tg_chat", "100") // the owner claimed the bot before 1.2.0
	s.syncOwnerChat()

	s.tg.SetCommands()
	var def, own string
	for _, m := range cap.msgs {
		if m.Get("_method") == "setMyCommands" {
			if m.Get("scope") == "" {
				def = m.Get("commands")
			} else if strings.Contains(m.Get("scope"), `"chat_id":100`) {
				own = m.Get("commands")
			}
		}
	}
	if !strings.Contains(def, `"link"`) || strings.Contains(def, `"users"`) || !strings.Contains(own, `"users"`) || !strings.Contains(own, `"invite"`) {
		t.Fatalf("menus: default=%s owner=%s", def, own)
	}

	_, budi := join(t, s, ts.URL, "Budi")
	// a stranger only gets the welcome
	s.tg.handle(tgMsg("200", "/status"))
	if !strings.Contains(cap.last("200").Get("text"), "/link") {
		t.Fatalf("stranger: %v", cap.last("200"))
	}
	s.tg.handle(tgMsg("200", "/link HZ-WRONG1"))
	if !strings.Contains(cap.last("200").Get("text"), "did not work") {
		t.Fatalf("bad code: %v", cap.last("200"))
	}
	// Budi makes a code and links his chat
	_, b := call(t, ts, "POST", "/api/telegram/pair", nil, budi)
	var p map[string]any
	_ = json.Unmarshal(b, &p)
	s.tg.handle(tgMsg("200", "/link "+strings.ToLower(str(p["code"]))))
	if !strings.Contains(cap.last("200").Get("text"), `"Budi"`) {
		t.Fatalf("link: %v", cap.last("200"))
	}
	if !strings.Contains(cap.last("100").Get("text"), "Budi") {
		t.Fatalf("owner not told: %v", cap.last("100"))
	}
	// the code works once
	s.tg.handle(tgMsg("300", "/link "+str(p["code"])))
	if !strings.Contains(cap.last("300").Get("text"), "did not work") {
		t.Fatalf("code reused: %v", cap.last("300"))
	}
	// Budi's /world is the public one; admin commands are not his
	s.tg.handle(tgMsg("200", "/users"))
	if !strings.Contains(cap.last("200").Get("text"), "Unknown command") {
		t.Fatalf("buyer ran /users: %v", cap.last("200"))
	}
	// owner admin
	s.tg.handle(tgMsg("100", "/users"))
	if !strings.Contains(cap.last("100").Get("text"), "Budi") || !strings.Contains(cap.last("100").Get("text"), "Telegram") {
		t.Fatalf("owner /users: %v", cap.last("100"))
	}
	s.tg.handle(tgMsg("100", "/invite Sari Wulan 30"))
	if txt := cap.last("100").Get("text"); !strings.Contains(txt, "Sari Wulan") || !strings.Contains(txt, "HZ-") {
		t.Fatalf("owner /invite: %v", txt)
	}
	// group chats are ignored
	n := len(cap.msgs)
	s.tg.handle(map[string]any{"message": map[string]any{"text": "/status", "chat": map[string]any{"id": "-5", "type": "group"}}})
	if len(cap.msgs) != n {
		t.Fatal("bot answered a group")
	}
	// Budi's phone asks for approval: Budi is informed without buttons, the owner hears nothing
	pb := dialPhone(t, ts.URL, budi, "Phone")
	ar, _ := json.Marshal(map[string]any{"type": "approval_request", "id": "ap1", "title": "Pay Rp 50.000", "reason": "transfer"})
	_ = pb.Write(context.Background(), websocket.MessageText, ar)
	if !waitFor(func() bool { return strings.Contains(cap.last("200").Get("text"), "Pay Rp 50.000") }) {
		t.Fatalf("buyer approval notice: %v", cap.last("200"))
	}
	if cap.last("200").Get("reply_markup") != "" {
		t.Fatal("buyer got approve buttons on Telegram")
	}
	if strings.Contains(cap.last("100").Get("text"), "Pay Rp 50.000") {
		t.Fatal("owner saw a buyer's approval")
	}
	// even a forged callback from Budi's chat cannot approve
	s.tg.handle(map[string]any{"callback_query": map[string]any{"id": "c1", "data": "ap:ap1:1", "from": map[string]any{"id": "200"}}})
	if s.hub.ApprovalAccount("ap1") == 0 {
		t.Fatal("approval vanished")
	}
	// unlink
	s.tg.handle(tgMsg("200", "/unlink"))
	s.tg.handle(tgMsg("200", "/status"))
	if !strings.Contains(cap.last("200").Get("text"), "/link") {
		t.Fatalf("still linked after /unlink: %v", cap.last("200"))
	}
}

func TestUpgradeKeepsOwnerData(t *testing.T) {
	dir := t.TempDir()
	all := migrations
	migrations = all[:4] // a 1.1.0 database
	old, err := OpenStore(dir)
	if err != nil {
		migrations = all
		t.Fatal(err)
	}
	_, _ = old.Exec(`INSERT INTO tasks(device,goal,source,status,created_at,updated_at,result) VALUES('Phone','old task','telegram','done',1,1,'')`)
	_, _ = old.Exec(`INSERT INTO devices(name,last_seen,status) VALUES('Phone',1,'{}')`)
	old.Put("tg_chat", "100")
	old.Close()
	migrations = all
	db, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if r := db.One(`SELECT account_id FROM tasks WHERE goal='old task'`); toInt(r["account_id"]) != 1 {
		t.Fatalf("old task not owner's: %v", r)
	}
	if r := db.One(`SELECT role FROM accounts WHERE id=1`); str(r["role"]) != "owner" {
		t.Fatalf("owner account missing: %v", r)
	}
	s := &Server{cfg: Config{Token: tok}, db: db, hub: NewHub(db)}
	s.syncOwnerChat()
	if s.ownerChat() != "100" {
		t.Fatalf("owner chat lost: %q", s.ownerChat())
	}
	if a, ok := s.accountForChat("100"); !ok || !a.Owner() {
		t.Fatal("owner chat not recognised")
	}
}
