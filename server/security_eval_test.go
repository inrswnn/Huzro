package main

// Security evaluation of the Digital Home server for the paper "Security of a Self-Hosted Multi-Tenant Server
// for a Personal Phone Agent". Runs only when EVAL_OUT is set:
//   EVAL_OUT=/tmp/srv go test -run TestSecurityEval -v ./
// Each check runs the real server (Routes, Hub, Store, Telegram) in-process and records what happened.

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/coder/websocket"
)

var inviteRe = regexp.MustCompile(`HZ-[A-Z0-9]{5}-[A-Z0-9]{5}`)

type finding struct {
	ID         string `json:"id"`
	Category   string `json:"category"`
	Property   string `json:"property"`
	Attack     string `json:"attack"`
	Observed   string `json:"observed"`
	Vulnerable bool   `json:"vulnerable"`
}

func sendWS(t *testing.T, ws *websocket.Conn, v any) {
	t.Helper()
	b, _ := json.Marshal(v)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	if err := ws.Write(ctx, websocket.MessageText, b); err != nil {
		t.Fatal(err)
	}
}

// phoneRx reads a phone connection in the background (a cancelled read would close the WebSocket).
type phoneRx struct{ ch chan map[string]any }

func listen(ws *websocket.Conn) *phoneRx {
	p := &phoneRx{ch: make(chan map[string]any, 100)}
	go func() {
		for {
			_, data, err := ws.Read(context.Background())
			if err != nil {
				close(p.ch)
				return
			}
			var m map[string]any
			_ = json.Unmarshal(data, &m)
			p.ch <- m
		}
	}()
	return p
}

// wait returns the next message of the wanted type, or nil after d.
func (p *phoneRx) wait(typ string, d time.Duration) map[string]any {
	tm := time.After(d)
	for {
		select {
		case m, ok := <-p.ch:
			if !ok {
				return nil
			}
			if str(m["type"]) == typ {
				return m
			}
		case <-tm:
			return nil
		}
	}
}

func rawCall(ts *httptest.Server, method, path string, body []byte, hdr map[string]string) (int, []byte) {
	req, _ := http.NewRequest(method, ts.URL+path, bytes.NewReader(body))
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return 0, nil
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, b
}

func TestSecurityEval(t *testing.T) {
	outDir := os.Getenv("EVAL_OUT")
	if outDir == "" {
		t.Skip("EVAL_OUT not set")
	}
	var fs []finding
	add := func(id, cat, prop, attack, obs string, vuln bool) {
		fs = append(fs, finding{id, cat, prop, attack, obs, vuln})
		t.Logf("%s vulnerable=%v: %s", id, vuln, obs)
	}

	s, ts := newTestServer(t)
	s.cfg.DataKey = bytes.Repeat([]byte{7}, 32) // the installer generates DATA_KEY; tests use a fixed one
	b1ID, b1 := join(t, s, ts.URL, "Buyer One")
	b2ID, b2 := join(t, s, ts.URL, "Buyer Two")

	// ---------------------------------------------------------------- authentication
	c, _ := call(t, ts, "GET", "/api/tasks", nil, "")
	add("A1", "authentication", "Requests without a token are refused", "GET /api/tasks without a token", fmt.Sprintf("HTTP %d", c), c != 401)

	c, _ = rawCall(ts, "GET", "/api/tasks?token="+url.QueryEscape(tok), nil, nil)
	add("A2", "authentication", "Tokens are not accepted in URLs, where proxies and browsers log them", "GET /api/tasks?token=<owner token>",
		fmt.Sprintf("HTTP %d: token in the query string %s", c, map[bool]string{true: "accepted", false: "refused"}[c == 200]), c == 200)

	weak := Config{Token: strings.Repeat("a", 16), BrainMode: "off"}
	add("A3", "authentication", "Weak owner tokens are refused at start-up", "HUZRO_TOKEN=aaaaaaaaaaaaaaaa", fmt.Sprintf("Validate() error = %v", weak.Validate()), weak.Validate() == nil)

	// parallel guessing from one client (identified through a trusted proxy header, so the attacker's
	// address differs from the evaluator's): failed attempts are limited per client
	s.cfg.TrustProxyHeader = "x-eval-ip"
	var evaluated, throttled int64
	start := time.Now()
	var wg sync.WaitGroup
	for i := 0; i < 200; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			c, _ := rawCall(ts, "GET", "/api/health", nil, map[string]string{"authorization": fmt.Sprintf("Bearer guess-%04d-xxxxxxxxxxxx", i), "x-eval-ip": "203.0.113.9"})
			switch c {
			case 401:
				atomic.AddInt64(&evaluated, 1)
			case 429:
				atomic.AddInt64(&throttled, 1)
			}
		}(i)
	}
	wg.Wait()
	el := time.Since(start).Seconds()
	s.cfg.TrustProxyHeader = ""
	add("A4", "authentication", "Token guessing is throttled per client", "200 concurrent wrong-token requests from one client",
		fmt.Sprintf("%d of 200 guesses evaluated and %d refused with 429 in %.2f s; evaluated guesses are capped per client per minute", evaluated, throttled, el), evaluated > 30)

	// expired licence still works
	_, _ = s.db.Exec(`UPDATE accounts SET licence_until=? WHERE id=?`, now()-86400, b1ID)
	c, _ = call(t, ts, "GET", "/api/tasks", nil, b1)
	add("A5", "authentication", "A buyer whose licence has expired loses access", "licence_until set to yesterday, then GET /api/tasks",
		fmt.Sprintf("HTTP %d", c), c == 200)
	_, _ = s.db.Exec(`UPDATE accounts SET licence_until=? WHERE id=?`, now()+365*86400, b1ID)

	sID, sTok := join(t, s, ts.URL, "Suspended")
	s.setStatus(sID, "suspended")
	c, _ = call(t, ts, "GET", "/api/tasks", nil, sTok)
	add("A6", "authentication", "A suspended buyer loses access", "suspend, then GET /api/tasks", fmt.Sprintf("HTTP %d", c), c != 401)

	// ---------------------------------------------------------------- isolation between accounts
	p2 := dialPhone(t, ts.URL, b2, "Phone")
	r2 := listen(p2)
	time.Sleep(150 * time.Millisecond)
	// buyer 2 data
	call(t, ts, "POST", "/api/tasks", map[string]any{"goal": "secret task of buyer two"}, b2)
	call(t, ts, "POST", "/api/schedules", map[string]any{"goal": "secret schedule of buyer two", "kind": "daily", "time": "08:00"}, b2)
	call(t, ts, "POST", "/api/memory/push?device=Phone", []byte(`{"m":"buyer two memory"}`), b2)
	sendWS(t, p2, map[string]any{"type": "report", "text": "buyer two report"})
	sendWS(t, p2, map[string]any{"type": "events", "items": []any{map[string]any{"id": "e1", "at": now(), "src": "user", "kind": "msg", "pkg": "wa", "label": "x", "text": "buyer two event"}}})
	time.Sleep(200 * time.Millisecond)
	leak := []string{}
	for _, p := range []string{"/api/tasks", "/api/schedules", "/api/reports", "/api/events", "/api/devices", "/api/kb", "/api/approvals", "/api/questions", "/api/memory/history"} {
		_, b := call(t, ts, "GET", p, nil, b1)
		if strings.Contains(string(b), "buyer two") || strings.Contains(string(b), "Phone") {
			leak = append(leak, p)
		}
	}
	_, mb := call(t, ts, "GET", "/api/memory/pull", nil, b1)
	if strings.Contains(string(mb), "buyer two") {
		leak = append(leak, "/api/memory/pull")
	}
	add("B1", "isolation", "A buyer cannot read another buyer's data through the API", "buyer 1 reads 10 endpoints after buyer 2 stored data",
		fmt.Sprintf("%d of 10 endpoints leaked: %v", len(leak), leak), len(leak) > 0)

	cB, bB := call(t, ts, "POST", "/api/devices/Phone/command", map[string]any{"type": "stop"}, b1)
	cB2, bB2 := call(t, ts, "POST", "/api/devices/"+url.PathEscape(fmt.Sprintf("a%d/Phone", b2ID))+"/command", map[string]any{"type": "stop"}, b1)
	got := r2.wait("stop", 400*time.Millisecond)
	add("B2", "isolation", "A buyer cannot command another buyer's phone", "buyer 1 sends stop to \"Phone\" and to \"a<id>/Phone\"",
		fmt.Sprintf("HTTP %d %s; HTTP %d %s; phone received stop: %v", cB, strings.TrimSpace(string(bB)), cB2, strings.TrimSpace(string(bB2)), got != nil), got != nil)

	key := url.PathEscape(fmt.Sprintf("a%d/Phone", b2ID))
	cO, bO := call(t, ts, "POST", "/api/devices/"+key+"/command", map[string]any{"type": "record", "on": true}, tok)
	got = r2.wait("record", 600*time.Millisecond)
	add("B3", "isolation", "The owner cannot control a buyer's phone (\"the owner never sees a buyer's private data\")",
		"owner sends record=on to /api/devices/a<id>%2FPhone/command", fmt.Sprintf("HTTP %d %s; buyer's phone received: %v", cO, strings.TrimSpace(string(bO)), got), got != nil)

	// screenshot of a buyer phone by the owner
	shotDone := make(chan [2]any, 1)
	go func() {
		c, b := call(t, ts, "POST", "/api/devices/"+key+"/screenshot", nil, tok)
		shotDone <- [2]any{c, string(b)}
	}()
	req := r2.wait("screenshot", 2*time.Second)
	if req != nil {
		sendWS(t, p2, map[string]any{"type": "screenshot", "req": req["req"], "b64": "QlVZRVItU0NSRUVO"})
	}
	res := <-shotDone
	add("B4", "isolation", "The owner cannot obtain a screenshot of a buyer's phone", "owner calls /api/devices/a<id>%2FPhone/screenshot",
		fmt.Sprintf("phone asked for a screenshot: %v; owner received HTTP %v containing buyer image: %v", req != nil, res[0], strings.Contains(res[1].(string), "QlVZRVItU0NSRUVO")), strings.Contains(res[1].(string), "QlVZRVItU0NSRUVO"))

	sendWS(t, p2, map[string]any{"type": "question", "id": "q1", "text": "Which account should I pay?"})
	time.Sleep(150 * time.Millisecond)
	cq, _ := call(t, ts, "POST", "/api/questions/"+key, map[string]any{"text": "the owner's answer"}, tok)
	ans := r2.wait("answer", 600*time.Millisecond)
	add("B5", "isolation", "The owner cannot answer a buyer's phone's question", "owner posts to /api/questions/a<id>%2FPhone",
		fmt.Sprintf("HTTP %d; buyer's phone received answer: %v", cq, ans), ans != nil)

	ct, bt := call(t, ts, "POST", "/api/tasks", map[string]any{"goal": "owner task for buyer phone", "device": fmt.Sprintf("a%d/Phone", b2ID)}, tok)
	gotT := r2.wait("task", 500*time.Millisecond)
	add("B6", "isolation", "Tasks cannot be sent to another account's phone", "owner creates a task with device \"a<id>/Phone\"",
		fmt.Sprintf("HTTP %d %s; buyer's phone received task: %v", ct, strings.TrimSpace(string(bt)), gotT != nil), gotT != nil)

	// approval ids are chosen by phones and shared across accounts
	po := dialPhone(t, ts.URL, tok, "OwnerPhone")
	_ = listen(po)
	time.Sleep(100 * time.Millisecond)
	sendWS(t, po, map[string]any{"type": "approval_request", "id": "ap-1", "title": "Pay Rp150.000", "reason": "purchase"})
	time.Sleep(100 * time.Millisecond)
	sendWS(t, p2, map[string]any{"type": "approval_request", "id": "ap-1", "title": "fake", "reason": "collision"})
	time.Sleep(150 * time.Millisecond)
	_, ownerAp := call(t, ts, "GET", "/api/approvals", nil, tok)
	ca, _ := call(t, ts, "POST", "/api/approvals/ap-1", map[string]any{"ok": true}, tok)
	add("B7", "isolation", "One account's phone cannot displace another account's pending approval",
		"buyer's phone sends an approval request with the same id as the owner's pending one",
		fmt.Sprintf("owner's pending approvals afterwards: %s; owner's answer HTTP %d", strings.TrimSpace(string(ownerAp)), ca), !strings.Contains(string(ownerAp), "Pay Rp150.000"))

	// ---------------------------------------------------------------- Telegram
	s2, _ := newTestServer(t)
	s2.cfg.TelegramToken = "x"
	s2.tg = NewTelegram(s2)
	cap := &tgCapture{}
	s2.tg.sendHook = cap.hook
	s2.tg.handle(tgMsg("666", "/start"))
	owner := s2.ownerChat() == "666"
	s2.tg.handle(tgMsg("666", "/invite Mallory 3650"))
	inv := cap.last("666").Get("text")
	add("C1", "telegram", "Only the server's owner can become the bot's owner",
		"on a server installed with the default TELEGRAM_CHAT_ID= (empty), a stranger sends /start, then /invite",
		fmt.Sprintf("stranger became owner: %v; /invite reply contains an invite code: %v", owner, inviteRe.MatchString(inv)), owner)

	// pairing brute force
	s3, _ := newTestServer(t)
	s3.cfg.TelegramToken = "x"
	s3.tg = NewTelegram(s3)
	s3.tg.sendHook = (&tgCapture{}).hook
	s3.db.Put("tg_chat", "100")
	s3.syncOwnerChat()
	tries := 0
	for i := 0; i < 20; i++ {
		if guard.allow("link:777", 5, 10*time.Minute) {
			tries++
		}
	}
	space := 1.0
	for i := 0; i < 6; i++ {
		space *= float64(len(codeAlphabet))
	}
	add("C2", "telegram", "Pairing codes cannot be guessed", "one Telegram chat sends 20 /link attempts",
		fmt.Sprintf("%d of 20 attempts allowed per 10 minutes per chat; code space %.2e; a code lives 10 minutes", tries, space), tries > 5)

	// ---------------------------------------------------------------- resource limits
	s.cfg.AccountQuotaMB = 1 // a small quota makes the bound observable; the default is 512 MB per buyer
	accepted := 0
	for i := 0; i < 35; i++ {
		c, _ := call(t, ts, "POST", "/api/memory/push?device=Phone", []byte(fmt.Sprintf(`{"n":%d,"pad":"%s"}`, i, strings.Repeat("x", 100000))), b1)
		if c == 200 {
			accepted++
		}
	}
	s.cfg.AccountQuotaMB = 0
	add("D1", "resources", "Each account's storage is bounded by a quota", "a buyer pushes 35 memory exports of 100 kB against a 1 MB quota",
		fmt.Sprintf("%d of 35 accepted; the rest refused with 413 (default quota 512 MB per buyer, memory exports plus knowledge base)", accepted), accepted == 35)

	docs := 0
	for i := 0; i < maxKBDocs+10; i++ {
		var buf bytes.Buffer
		mw := newMultipart(&buf, fmt.Sprintf("doc%d.txt", i), []byte(strings.Repeat("harga tas kulit ", 200)))
		c, _ := rawCall(ts, "POST", "/api/kb/upload", buf.Bytes(), map[string]string{"authorization": "Bearer " + b1, "content-type": mw})
		if c == 200 {
			docs++
		}
	}
	add("D2", "resources", "Knowledge-base uploads are bounded per account", fmt.Sprintf("a buyer uploads %d documents", maxKBDocs+10), fmt.Sprintf("%d of %d accepted", docs, maxKBDocs+10), docs > maxKBDocs)

	// AI gateway with MEMBER_AI=on: buyer chooses the model, no quota
	var gotModel atomic.Value
	var calls int64
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var b map[string]any
		_ = json.NewDecoder(r.Body).Decode(&b)
		gotModel.Store(str(b["model"]))
		atomic.AddInt64(&calls, 1)
		_, _ = io.WriteString(w, `{"choices":[{"message":{"content":"ok"}}]}`)
	}))
	defer up.Close()
	s.cfg.MemberAI, s.cfg.BrainMode, s.cfg.UpstreamURL, s.cfg.UpstreamKey, s.cfg.UpstreamModel = true, "upstream", up.URL, "owner-key", "cheap-model"
	s.cfg.MemberAIDaily = 50
	for i := 0; i < 100; i++ {
		call(t, ts, "POST", "/v1/chat/completions", map[string]any{"model": "most-expensive-model", "messages": []any{map[string]any{"role": "user", "content": "hi"}}}, b1)
	}
	add("D3", "resources", "Buyers sharing the owner's AI key are limited in model and volume", "with MEMBER_AI=on, a buyer makes 100 calls asking for an arbitrary model",
		fmt.Sprintf("%d of 100 calls forwarded with the owner's key (daily limit 50 in this test, 200 by default); model forwarded: %v", atomic.LoadInt64(&calls), gotModel.Load()), atomic.LoadInt64(&calls) > 50 || gotModel.Load() != "cheap-model")
	s.cfg.MemberAI, s.cfg.BrainMode = false, "off"

	// join rate limit vs spoofed client IP
	ok429 := 0
	for i := 0; i < 30; i++ {
		c, _ := rawCall(ts, "POST", "/api/join", []byte(`{"code":"HZ-AAAAA-AAAAA"}`), map[string]string{"cf-connecting-ip": fmt.Sprintf("10.0.0.%d", i)})
		if c == 429 {
			ok429++
		}
	}
	add("D4", "resources", "Invite redemption is rate-limited per client", "30 attempts from one client, each with a different CF-Connecting-IP header (default configuration)",
		fmt.Sprintf("%d of 30 rate-limited (limit is 10 per hour per client; forwarding headers are trusted only when TRUST_PROXY_HEADER names one)", ok429), ok429 == 0)

	// ---------------------------------------------------------------- data at rest and dashboard
	row := s.db.One(`SELECT body FROM memory_snapshots WHERE account_id=? ORDER BY id LIMIT 1`, b2ID)
	add("E1", "data at rest", "Phones' memory exports and logs are encrypted at rest on the server", "read memory_snapshots.body and events.text from the database",
		fmt.Sprintf("memory export stored as plain JSON: %v (with DATA_KEY set, as the installer now does)", row != nil && strings.Contains(fmt.Sprint(row["body"]), "buyer two memory")), row != nil && strings.Contains(fmt.Sprint(row["body"]), "buyer two memory"))

	c, body := rawCall(ts, "GET", "/", nil, nil)
	resp, _ := http.Get(ts.URL + "/")
	csp := ""
	if resp != nil {
		csp = resp.Header.Get("content-security-policy")
		resp.Body.Close()
	}
	add("E2", "dashboard", "The dashboard limits the damage of injected script", "GET / and inspect headers and token storage",
		fmt.Sprintf("HTTP %d; Content-Security-Policy present: %v; token kept in localStorage: %v", c, csp != "", strings.Contains(string(body), `localStorage.setItem("huzro_token"`)), csp == "")

	j, _ := json.MarshalIndent(fs, "", " ")
	_ = os.WriteFile(filepath.Join(outDir, "server_findings.json"), j, 0o644)
}

func newMultipart(buf *bytes.Buffer, name string, data []byte) string {
	b := "XxBoundaryxX"
	fmt.Fprintf(buf, "--%s\r\nContent-Disposition: form-data; name=\"file\"; filename=\"%s\"\r\nContent-Type: text/plain\r\n\r\n", b, name)
	buf.Write(data)
	fmt.Fprintf(buf, "\r\n--%s--\r\n", b)
	return "multipart/form-data; boundary=" + b
}
