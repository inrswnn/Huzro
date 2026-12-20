package main

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
)

// Listener receives every message a phone sends (used by the Telegram bot). device is the device key.
type Listener func(device string, msg map[string]any)

type conn struct {
	ws      *websocket.Conn
	mu      sync.Mutex // one writer at a time
	session string     // device session behind a dashboard, if any (closed when revoked)
}

func (c *conn) send(v any) bool {
	b, err := json.Marshal(v)
	if err != nil {
		return false
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return c.ws.Write(ctx, websocket.MessageText, b) == nil
}

// Hub tracks connected phones and dashboards and routes messages between them.
// Phones open an outgoing WebSocket to the server, so the server never needs the phone's IP.
// Every phone and dashboard belongs to one account; messages never cross accounts.
// Phones are keyed by device key (see devKey): the owner's plain name, or "a<id>/<name>" for a buyer.
type Hub struct {
	db         *Store
	mu         sync.Mutex
	devices    map[string]*conn
	status     map[string]map[string]any
	dashboards map[*conn]int64
	approvals  map[string]map[string]any
	questions  map[string]map[string]any
	shots      map[string]chan string
	recent     map[int64][]map[string]any // decisions closed in the last day, newest last (what happened after a yes or no)
	listeners  []Listener
	revoked    map[string]bool // device sessions revoked while this process runs (closes racing connections)
}

// NewHub creates an empty hub.
func NewHub(db *Store) *Hub {
	return &Hub{
		db: db, devices: map[string]*conn{}, status: map[string]map[string]any{},
		dashboards: map[*conn]int64{}, approvals: map[string]map[string]any{},
		questions: map[string]map[string]any{}, shots: map[string]chan string{}, recent: map[int64][]map[string]any{},
	}
}

// AddListener registers a function that sees every phone message.
func (h *Hub) AddListener(fn Listener) {
	h.mu.Lock()
	h.listeners = append(h.listeners, fn)
	h.mu.Unlock()
}

// OnlineAll lists every connected device key (admin counts only).
func (h *Hub) OnlineAll() []string {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := make([]string, 0, len(h.devices))
	for n := range h.devices {
		out = append(out, n)
	}
	return out
}

// Online lists the connected phone names of one account.
func (h *Hub) Online(acct int64) []string {
	out := []string{}
	for _, k := range h.OnlineAll() {
		if devAcct(k) == acct {
			out = append(out, devName(k))
		}
	}
	return out
}

// IsOnline reports whether a phone (device key) is connected.
func (h *Hub) IsOnline(key string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.devices[key] != nil
}

// Status returns the last status a phone (device key) reported.
func (h *Hub) Status(key string) map[string]any {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.status[key]
}

// Pick chooses a target phone key inside an account: the requested one if online, else any online phone
// of the account, else its last seen phone. preferred is a plain phone name.
func (h *Hub) Pick(acct int64, preferred string) string {
	want := devKey(acct, preferred)
	h.mu.Lock()
	if want != "" && h.devices[want] != nil {
		h.mu.Unlock()
		return want
	}
	for k := range h.devices {
		if devAcct(k) == acct {
			h.mu.Unlock()
			return k
		}
	}
	h.mu.Unlock()
	if want != "" {
		return want
	}
	if r := h.db.One(`SELECT name FROM devices WHERE account_id=? ORDER BY last_seen DESC LIMIT 1`, acct); r != nil {
		return str(r["name"])
	}
	return ""
}

// Connect registers a phone (device key) and sends it any queued tasks of its account.
func (h *Hub) Connect(key string, c *conn) bool {
	acct := devAcct(key)
	h.mu.Lock()
	if c.session != "" && h.revoked[c.session] {
		h.mu.Unlock()
		return false
	}
	old := h.devices[key]
	h.devices[key] = c
	st, _ := json.Marshal(orEmpty(h.status[key]))
	h.mu.Unlock()
	if old != nil && old != c {
		old.ws.Close(websocket.StatusPolicyViolation, "replaced by a newer connection")
	}
	_, _ = h.db.Exec(`INSERT INTO devices(name,last_seen,status,account_id) VALUES(?,?,?,?) ON CONFLICT(name) DO UPDATE SET last_seen=excluded.last_seen`, key, now(), string(st), acct)
	h.Broadcast(acct, map[string]any{"type": "device", "name": devName(key), "online": true})
	rows, _ := h.db.Query(`SELECT id FROM tasks WHERE status='queued' AND account_id=? AND (device=? OR device='') ORDER BY id`, acct, key)
	for _, r := range rows {
		id, _ := num(r["id"])
		h.Dispatch(int64(id), key)
	}
	return true
}

// Disconnect removes a phone if this is still its current connection.
func (h *Hub) Disconnect(key string, c *conn) {
	h.mu.Lock()
	same := h.devices[key] == c
	if same {
		delete(h.devices, key)
	}
	h.mu.Unlock()
	if same {
		h.Broadcast(devAcct(key), map[string]any{"type": "device", "name": devName(key), "online": false})
	}
}

// DropAccount disconnects every phone and dashboard of an account (used when it is suspended).
func (h *Hub) DropAccount(acct int64) {
	h.mu.Lock()
	var cs []*conn
	for k, c := range h.devices {
		if devAcct(k) == acct {
			cs = append(cs, c)
		}
	}
	for c, a := range h.dashboards {
		if a == acct {
			cs = append(cs, c)
		}
	}
	h.mu.Unlock()
	for _, c := range cs {
		c.ws.Close(websocket.StatusPolicyViolation, "account suspended")
	}
}

// Send delivers a message to a phone (device key); false if it is offline.
func (h *Hub) Send(key string, msg map[string]any) bool {
	h.mu.Lock()
	c := h.devices[key]
	h.mu.Unlock()
	return c != nil && c.send(msg)
}

// Dispatch sends a task to a phone of the task's account; if offline the task stays queued.
func (h *Hub) Dispatch(id int64, key string) bool {
	t := h.db.One(`SELECT * FROM tasks WHERE id=?`, id)
	if t == nil {
		return false
	}
	acctF, _ := num(t["account_id"])
	acct := int64(acctF)
	if acct == 0 {
		acct = ownerID
	}
	if key == "" {
		key = str(t["device"])
	}
	if key != "" && devAcct(key) != acct {
		return false // never send a task to another account's phone
	}
	name := h.Pick(acct, devName(key))
	if name == "" || devAcct(name) != acct {
		return false
	}
	if h.Send(name, map[string]any{"type": "task", "goal": t["goal"], "source": t["source"], "task_id": id}) {
		_, _ = h.db.Exec(`UPDATE tasks SET status='sent', device=?, updated_at=? WHERE id=?`, name, now(), id)
		h.Broadcast(acct, map[string]any{"type": "task", "id": id, "status": "sent", "device": devName(name)})
		return true
	}
	return false
}

// CreateTask stores and sends a task for an account. device is a plain phone name ("" = any of the account's phones).
func (h *Hub) CreateTask(acct int64, goal, device, source string) int64 {
	key := devKey(acct, device)
	id := h.db.AddTask(acct, key, goal, source)
	h.Dispatch(id, key)
	return id
}

func randID() string {
	b := make([]byte, 5)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// RequestScreenshot asks a phone for a screenshot and waits for the JPEG (base64).
func (h *Hub) RequestScreenshot(key string, timeout time.Duration) string {
	req := randID()
	ch := make(chan string, 1)
	h.mu.Lock()
	h.shots[req] = ch
	h.mu.Unlock()
	defer func() { h.mu.Lock(); delete(h.shots, req); h.mu.Unlock() }()
	if !h.Send(key, map[string]any{"type": "screenshot", "req": req}) {
		return ""
	}
	select {
	case b := <-ch:
		return b
	case <-time.After(timeout):
		return ""
	}
}

// Handle processes one message from a phone (device key).
func (h *Hub) Handle(key string, msg map[string]any) {
	acct := devAcct(key)
	name := devName(key)
	switch str(msg["type"]) {
	case "status":
		data, _ := msg["data"].(map[string]any)
		if data == nil {
			data = map[string]any{}
		}
		raw, _ := json.Marshal(data)
		data["seen"] = now()
		h.mu.Lock()
		h.status[key] = data
		h.mu.Unlock()
		_, _ = h.db.Exec(`UPDATE devices SET last_seen=?, status=? WHERE name=?`, now(), string(raw), key)
		h.Broadcast(acct, map[string]any{"type": "status", "name": name, "data": data})
	case "report":
		text := str(msg["text"])
		_, _ = h.db.Exec(`INSERT INTO reports(device,at,text,account_id) VALUES(?,?,?,?)`, key, now(), text, acct)
		h.Broadcast(acct, map[string]any{"type": "report", "name": name, "text": text, "at": now()})
	case "approval_request":
		timeout := msg["timeout_ms"]
		if timeout == nil {
			timeout = 120000
		}
		item := map[string]any{"id": msg["id"], "device": key, "title": str(msg["title"]), "reason": str(msg["reason"]),
			"auto": str(msg["auto"]), "timeout_ms": timeout, "created": now()}
		// optional parts, so a phone can lay the decision out (who, which channel, the customer's words, the draft, why
		// it was held); kept short, and covered by the hash like the rest of what is shown
		for k, max := range approvalParts {
			if v := clip(str(msg[k]), max); v != "" {
				item[k] = v
			}
		}
		// every request gets a deadline: the phone's own timeout, at most 30 minutes; 10 minutes when it set none
		ms, _ := num(timeout)
		if ms <= 0 || ms > 30*60*1000 {
			ms = 10 * 60 * 1000
		}
		item["expires_at"] = now() + ms/1000
		h.mu.Lock()
		h.approvals[apKey(acct, str(msg["id"]))] = item // ids are chosen by phones, so they are scoped to the account
		h.mu.Unlock()
		h.Broadcast(acct, map[string]any{"type": "approval", "item": publicItem(item)})
	case "approval_closed":
		h.mu.Lock()
		item := h.approvals[apKey(acct, str(msg["id"]))]
		if item != nil && str(item["device"]) == key {
			delete(h.approvals, apKey(acct, str(msg["id"])))
		} else {
			item = nil // another device's request: never closed or described by this one
		}
		res := closedResult(str(msg["result"]))
		h.noteRecent(acct, key, str(msg["id"]), res, clip(str(msg["note"]), 200), item, str(msg["decided_by"]))
		h.mu.Unlock()
		h.Broadcast(acct, map[string]any{"type": "approval_closed", "id": msg["id"], "result": res})
		if item != nil {
			msg["title"] = item["title"]
		}
	case "question":
		item := map[string]any{"id": msg["id"], "device": key, "text": str(msg["text"]), "created": now()}
		h.mu.Lock()
		h.questions[key] = item
		h.mu.Unlock()
		h.Broadcast(acct, map[string]any{"type": "question", "item": publicItem(item)})
	case "screenshot":
		h.mu.Lock()
		ch := h.shots[str(msg["req"])]
		h.mu.Unlock()
		if ch != nil {
			select {
			case ch <- str(msg["b64"]):
			default:
			}
		}
	case "task_update":
		state := str(msg["status"])
		if state == "running" || state == "done" || state == "failed" || state == "cancelled" {
			id, _ := num(msg["task_id"])
			res := str(msg["result"])
			if len(res) > 4000 {
				res = res[:4000]
			}
			// a phone can only update tasks of its own account
			_, _ = h.db.Exec(`UPDATE tasks SET status=?, result=?, updated_at=? WHERE id=? AND account_id=?`, state, res, now(), int64(id), acct)
			h.Broadcast(acct, map[string]any{"type": "task", "id": int64(id), "status": state, "device": name})
		}
	case "events":
		items, _ := msg["items"].([]any)
		n := h.db.AddEvents(acct, key, items)
		h.Broadcast(acct, map[string]any{"type": "events", "name": name, "count": n})
	}
	h.mu.Lock()
	ls := append([]Listener(nil), h.listeners...)
	h.mu.Unlock()
	for _, fn := range ls {
		func() {
			defer func() {
				if r := recover(); r != nil {
					log.Printf("listener error: %v", r) // a listener must never take the hub down
				}
			}()
			fn(key, msg)
		}()
	}
}

// publicItem shows the plain phone name instead of the internal device key.
func publicItem(item map[string]any) map[string]any {
	out := map[string]any{}
	for k, v := range item {
		out[k] = v
	}
	out["device"] = devName(str(item["device"]))
	out["hash"] = approvalHash(item)
	return out
}

// approvalHash fingerprints what an approval asks, so an answer can be bound to exactly that content.
func approvalHash(item map[string]any) string {
	c := map[string]any{}
	for k, v := range item {
		if k != "hash" && k != "device" {
			c[k] = v
		}
	}
	c["device"] = devName(str(item["device"]))
	b, _ := json.Marshal(c) // map keys are sorted, so this is stable
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:16])
}

// apKey scopes a phone-chosen approval id to its account, so one account's phone cannot displace another's approval.
func apKey(acct int64, id string) string { return strconv.FormatInt(acct, 10) + ":" + id }

// ApprovalAccount returns the account an approval belongs to (0 if unknown).
func (h *Hub) ApprovalAccount(id string) int64 {
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, item := range h.approvals {
		if str(item["id"]) == id {
			return devAcct(str(item["device"]))
		}
	}
	return 0
}

// AnswerApproval forwards an approval answer to the phone that asked, only if it belongs to acct and has not expired.
func (h *Hub) AnswerApproval(acct int64, id string, ok bool) bool {
	sent, _ := h.AnswerApprovalHash(acct, id, ok, "")
	return sent
}

var errNoApproval = errors.New("no such request (it may have been answered or closed)")

// AnswerApprovalHash answers one approval: in one step it checks that the request still exists, has not expired
// and (when a hash is given) still has the content that was shown, and takes it out, so the answer can only reach
// exactly that request and only once.
func (h *Hub) AnswerApprovalHash(acct int64, id string, ok bool, hash string, edited ...string) (bool, error) {
	text := ""
	if len(edited) > 0 {
		text = strings.TrimSpace(edited[0])
	}
	h.mu.Lock()
	k := apKey(acct, id)
	item := h.approvals[k]
	if item == nil || devAcct(str(item["device"])) != acct {
		h.mu.Unlock()
		return false, errNoApproval
	}
	if exp, has := num(item["expires_at"]); has && exp > 0 && now() >= exp {
		delete(h.approvals, k)
		h.mu.Unlock()
		return false, errors.New("this request has expired")
	}
	if hash != "" && subtle.ConstantTimeCompare([]byte(approvalHash(item)), []byte(hash)) != 1 {
		h.mu.Unlock()
		return false, errors.New("the request changed after you saw it; look again")
	}
	// an edited reply: only a yes to a drafted reply may carry the owner's own words, and they replace the draft as sent
	if text != "" && (!ok || str(item["kind"]) != "reply") {
		h.mu.Unlock()
		return false, errNotEditable
	}
	delete(h.approvals, k)
	device := str(item["device"])
	first := "declined"
	if ok {
		first = "approved"
	}
	h.noteRecent(acct, device, id, first, "", item, "")
	h.mu.Unlock()
	msg := map[string]any{"type": "approval_answer", "id": id, "ok": ok}
	if text != "" {
		msg["text"] = clip(text, approvalParts["draft"])
	}
	return h.Send(device, msg), nil
}

// DropSession closes every connection opened with a revoked device session and refuses new ones.
func (h *Hub) DropSession(id string) {
	if id == "" {
		return
	}
	h.mu.Lock()
	if h.revoked == nil {
		h.revoked = map[string]bool{}
	}
	h.revoked[id] = true
	var cs []*conn
	for c := range h.dashboards {
		if c.session == id {
			cs = append(cs, c)
		}
	}
	for _, c := range h.devices {
		if c.session == id {
			cs = append(cs, c)
		}
	}
	h.mu.Unlock()
	for _, c := range cs {
		_ = c.ws.Close(websocket.StatusPolicyViolation, "device removed")
	}
}

// HasQuestion reports whether a phone (device key) is waiting for an answer.
func (h *Hub) HasQuestion(key string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.questions[key] != nil
}

// AnswerQuestion forwards an answer to the agent's question (device key).
func (h *Hub) AnswerQuestion(key, text string) bool {
	h.mu.Lock()
	_, ok := h.questions[key]
	delete(h.questions, key)
	h.mu.Unlock()
	return ok && h.Send(key, map[string]any{"type": "answer", "text": text})
}

// Approvals lists pending approvals of one account.
func (h *Hub) Approvals(acct int64) []map[string]any {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := []map[string]any{}
	for _, v := range h.approvals {
		if devAcct(str(v["device"])) == acct {
			out = append(out, publicItem(v))
		}
	}
	return out
}

// Questions lists open questions of one account.
func (h *Hub) Questions(acct int64) []map[string]any {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := []map[string]any{}
	for k, v := range h.questions {
		if devAcct(k) == acct {
			out = append(out, publicItem(v))
		}
	}
	return out
}

// AddDashboard / RemoveDashboard track open dashboards per account.
func (h *Hub) AddDashboard(c *conn, acct int64) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	if c.session != "" && h.revoked[c.session] {
		return false
	}
	h.dashboards[c] = acct
	return true
}
func (h *Hub) RemoveDashboard(c *conn) { h.mu.Lock(); delete(h.dashboards, c); h.mu.Unlock() }

// Broadcast sends a message to every open dashboard of one account.
func (h *Hub) Broadcast(acct int64, msg map[string]any) {
	h.mu.Lock()
	ds := make([]*conn, 0, len(h.dashboards))
	for c, a := range h.dashboards {
		if a == acct {
			ds = append(ds, c)
		}
	}
	h.mu.Unlock()
	for _, c := range ds {
		if !c.send(msg) {
			h.RemoveDashboard(c)
		}
	}
}

// Snapshot is the full state of one account for a newly opened dashboard.
func (h *Hub) Snapshot(acct int64) map[string]any {
	h.mu.Lock()
	st := map[string]any{}
	for k, v := range h.status {
		if devAcct(k) == acct {
			st[devName(k)] = v
		}
	}
	h.mu.Unlock()
	return map[string]any{"type": "snapshot", "online": h.Online(acct), "status": st, "approvals": h.Approvals(acct), "questions": h.Questions(acct)}
}

// approvalParts are the optional fields of an approval request and their longest length in characters.
// errNotEditable answers an edited text sent with a no, or for something other than a drafted reply.
var errNotEditable = errors.New("only a drafted reply can be edited, and only with a yes")

var approvalParts = map[string]int{"kind": 16, "channel": 40, "contact": 120, "by": 60, "customer": 2000, "draft": 2000, "held": 300}

// closedResults are the words a computer or phone may use for what happened to a decision (SendRules.Result in
// the apps). Anything else is reported as "done".
var closedResults = map[string]bool{"approved": true, "declined": true, "sending": true, "sent": true, "failed": true,
	"skipped": true, "held": true, "expired": true, "changed": true, "done": true}

func closedResult(r string) string {
	if closedResults[r] {
		return r
	}
	return "done"
}

const recentMax = 30

// noteRecent keeps what happened to one decision for a day, so a phone that was away can still see that a reply
// went out or failed. The same id is updated in place (approved, then sending, then sent). Called with h.mu held.
func (h *Hub) noteRecent(acct int64, device, id, result, note string, item map[string]any, by string) {
	if id == "" {
		return
	}
	list := h.recent[acct]
	cut := now() - 24*3600
	kept := list[:0]
	var e map[string]any
	for _, r := range list {
		at, _ := num(r["at"])
		if at < cut {
			continue
		}
		if str(r["id"]) == id && str(r["device_key"]) == device {
			e = r
			continue
		}
		kept = append(kept, r)
	}
	if e == nil {
		e = map[string]any{"id": id, "device_key": device, "device": devName(device), "first": now()}
	}
	if item != nil {
		e["title"] = str(item["title"])
		for _, k := range []string{"kind", "channel", "contact"} {
			if v := str(item[k]); v != "" {
				e[k] = v
			}
		}
	}
	if by == "phone" || by == "computer" || by == "dashboard" {
		e["decided_by"] = by
	}
	e["result"] = result
	e["at"] = now()
	if note != "" {
		e["note"] = note
	} else {
		delete(e, "note")
	}
	kept = append(kept, e)
	if len(kept) > recentMax {
		kept = kept[len(kept)-recentMax:]
	}
	h.recent[acct] = kept
}

// Recent lists the decisions closed in the last day, newest first, without the device key.
func (h *Hub) Recent(acct int64) []map[string]any {
	h.mu.Lock()
	defer h.mu.Unlock()
	cut := now() - 24*3600
	out := []map[string]any{}
	list := h.recent[acct]
	for i := len(list) - 1; i >= 0; i-- {
		r := list[i]
		if at, _ := num(r["at"]); at < cut {
			continue
		}
		c := map[string]any{}
		for k, v := range r {
			if k != "device_key" {
				c[k] = v
			}
		}
		out = append(out, c)
	}
	return out
}

// RecentBy records where an answer came from (a paired phone or the owner's dashboard) on the newest entry for id.
func (h *Hub) RecentBy(acct int64, id, by string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	list := h.recent[acct]
	for i := len(list) - 1; i >= 0; i-- {
		if str(list[i]["id"]) == id {
			list[i]["decided_by"] = by
			return
		}
	}
}
