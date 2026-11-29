package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

const tok = "test-token-1234567890-abcdefghijkl"

func newTestServer(t *testing.T) (*Server, *httptest.Server) {
	t.Helper()
	db, err := OpenStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	cfg := Config{Token: tok, BrainMode: "off", TZ: "Asia/Jakarta"}
	loc, _ := time.LoadLocation(cfg.TZ)
	hub := NewHub(db)
	s := &Server{cfg: cfg, db: db, hub: hub, loc: loc, httpc: http.DefaultClient, kb: &KB{db: db, cfg: cfg, httpc: http.DefaultClient}}
	ts := httptest.NewServer(s.Routes())
	t.Cleanup(ts.Close)
	return s, ts
}

func call(t *testing.T, ts *httptest.Server, method, path string, body any, token string) (int, []byte) {
	t.Helper()
	var rd io.Reader
	if body != nil {
		switch b := body.(type) {
		case []byte:
			rd = bytes.NewReader(b)
		default:
			j, _ := json.Marshal(b)
			rd = bytes.NewReader(j)
		}
	}
	req, _ := http.NewRequest(method, ts.URL+path, rd)
	if token != "" {
		req.Header.Set("authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	out, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, out
}

func TestConfigNeedsStrongToken(t *testing.T) {
	if (Config{Token: "short", BrainMode: "off"}).Validate() == nil {
		t.Fatal("short token accepted")
	}
	if (Config{Token: tok, BrainMode: "weird"}).Validate() == nil {
		t.Fatal("bad brain mode accepted")
	}
}

func TestAuthAndVersionAlias(t *testing.T) {
	_, ts := newTestServer(t)
	if c, _ := call(t, ts, "GET", "/api/health", nil, "wrong-token-xxxxxxxx"); c != 401 {
		t.Fatalf("want 401, got %d", c)
	}
	if c, _ := call(t, ts, "GET", "/healthz", nil, ""); c != 200 {
		t.Fatalf("healthz %d", c)
	}
	for _, p := range []string{"/api/health", "/api/v1/health"} {
		c, b := call(t, ts, "GET", p, nil, tok)
		if c != 200 || !strings.Contains(string(b), `"version":"`+Version) {
			t.Fatalf("%s: %d %s", p, c, b)
		}
	}
	if c, b := call(t, ts, "GET", "/", nil, ""); c != 200 || !strings.Contains(string(b), "Huzro") {
		t.Fatalf("dashboard: %d", c)
	}
}

func TestMemoryPushPull(t *testing.T) {
	_, ts := newTestServer(t)
	if c, _ := call(t, ts, "GET", "/api/memory/pull", nil, tok); c != 404 {
		t.Fatalf("empty pull want 404, got %d", c)
	}
	if c, _ := call(t, ts, "POST", "/api/memory/push", []byte("not json"), tok); c != 400 {
		t.Fatalf("invalid json want 400, got %d", c)
	}
	mem := []byte(`{"items":[{"k":"a","x":"halo"}]}`)
	if c, b := call(t, ts, "POST", "/api/memory/push", mem, tok); c != 200 || !strings.Contains(string(b), `"ok":true`) {
		t.Fatalf("push: %d %s", c, b)
	}
	if _, b := call(t, ts, "POST", "/api/memory/push", mem, tok); !strings.Contains(string(b), `"unchanged":true`) {
		t.Fatalf("same push should be unchanged: %s", b)
	}
	c, b := call(t, ts, "GET", "/api/memory/pull", nil, tok)
	if c != 200 || string(b) != string(mem) {
		t.Fatalf("pull: %d %s", c, b)
	}
}

func TestTaskFlowOverWebSocket(t *testing.T) {
	s, ts := newTestServer(t)
	// queue a task while no phone is online
	c, b := call(t, ts, "POST", "/api/tasks", map[string]any{"goal": "open WhatsApp"}, tok)
	if c != 200 || !strings.Contains(string(b), `"queued"`) {
		t.Fatalf("task: %d %s", c, b)
	}
	if c, _ := call(t, ts, "POST", "/api/tasks", map[string]any{"goal": "  "}, tok); c != 400 {
		t.Fatalf("empty goal want 400, got %d", c)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws/device?name=Test%20Phone"
	if _, _, err := websocket.Dial(ctx, wsURL, authDial("nope")); err == nil {
		t.Fatal("bad token websocket accepted")
	}
	if _, _, err := websocket.Dial(ctx, wsURL+"&token="+tok, nil); err == nil {
		t.Fatal("token in the URL accepted")
	}
	ws, _, err := websocket.Dial(ctx, wsURL, authDial(tok))
	if err != nil {
		t.Fatal(err)
	}
	defer ws.Close(websocket.StatusNormalClosure, "")
	_, data, err := ws.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	var msg map[string]any
	_ = json.Unmarshal(data, &msg)
	if msg["type"] != "task" || msg["goal"] != "open WhatsApp" {
		t.Fatalf("queued task not delivered: %s", data)
	}
	id := msg["task_id"]
	up, _ := json.Marshal(map[string]any{"type": "task_update", "task_id": id, "status": "done", "result": "ok"})
	_ = ws.Write(ctx, websocket.MessageText, up)
	st, _ := json.Marshal(map[string]any{"type": "status", "data": map[string]any{"battery": 80}})
	_ = ws.Write(ctx, websocket.MessageText, st)
	ev, _ := json.Marshal(map[string]any{"type": "events", "items": []any{map[string]any{"id": "e1", "at": 1.7e12, "src": "USER", "k": "tap", "t": "hello"}}})
	_ = ws.Write(ctx, websocket.MessageText, ev)
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		if r := s.db.One(`SELECT status FROM tasks WHERE id=?`, id); r != nil && str(r["status"]) == "done" {
			break
		}
		time.Sleep(30 * time.Millisecond)
	}
	if r := s.db.One(`SELECT status, result FROM tasks WHERE id=?`, id); str(r["status"]) != "done" || str(r["result"]) != "ok" {
		t.Fatalf("task not updated: %v", r)
	}
	time.Sleep(100 * time.Millisecond)
	_, b = call(t, ts, "GET", "/api/devices", nil, tok)
	if !strings.Contains(string(b), `"online":true`) || !strings.Contains(string(b), `"battery":80`) {
		t.Fatalf("devices: %s", b)
	}
	if _, b = call(t, ts, "GET", "/api/events?q=hello", nil, tok); !strings.Contains(string(b), `"e1"`) {
		t.Fatalf("events: %s", b)
	}
	// a new task goes straight to the online phone
	_, b = call(t, ts, "POST", "/api/tasks", map[string]any{"goal": "reply to Budi"}, tok)
	if !strings.Contains(string(b), `"sent"`) {
		t.Fatalf("online task should be sent: %s", b)
	}
}

func TestSchedules(t *testing.T) {
	loc, _ := time.LoadLocation("Asia/Jakarta")
	mon := time.Date(2026, 11, 16, 8, 5, 0, 0, loc) // Monday 08:05
	daily := Row{"enabled": int64(1), "kind": "daily", "time": "08:00", "days": "1,2,3", "last_day": "", "last_run": 0.0}
	if !isDue(daily, mon) {
		t.Fatal("daily should be due")
	}
	daily["last_day"] = "2026-11-16"
	if isDue(daily, mon) {
		t.Fatal("already ran today")
	}
	daily["last_day"], daily["days"] = "", "6,7"
	if isDue(daily, mon) {
		t.Fatal("wrong weekday")
	}
	daily["days"] = ""
	if isDue(daily, mon.Add(40*time.Minute)) {
		t.Fatal("too late (>30 min window)")
	}
	once := Row{"enabled": int64(1), "kind": "once", "run_at": float64(mon.Unix() - 10), "last_run": 0.0}
	if !isDue(once, mon) {
		t.Fatal("once should be due")
	}
	once["last_run"] = 5.0
	if isDue(once, mon) {
		t.Fatal("once ran already")
	}
	iv := Row{"enabled": int64(1), "kind": "interval", "interval_min": int64(10), "last_run": float64(mon.Unix() - 601)}
	if !isDue(iv, mon) {
		t.Fatal("interval should be due")
	}
	iv["enabled"] = int64(0)
	if isDue(iv, mon) {
		t.Fatal("disabled schedule ran")
	}
	_, ts := newTestServer(t)
	if c, _ := call(t, ts, "POST", "/api/schedules", map[string]any{"goal": "x", "kind": "weekly"}, tok); c != 400 {
		t.Fatalf("bad kind want 400, got %d", c)
	}
	c, b := call(t, ts, "POST", "/api/schedules", map[string]any{"goal": "check orders", "kind": "daily", "time": "08:00"}, tok)
	if c != 200 || !strings.Contains(string(b), `"check orders"`) {
		t.Fatalf("schedule: %d %s", c, b)
	}
}

func TestKnowledgeBase(t *testing.T) {
	if got := tokens("Harga tas kulit di Batam, the bag"); strings.Join(got, ",") != "harga,tas,kulit,batam,bag" {
		t.Fatalf("tokens: %v", got)
	}
	long := strings.Repeat("kata ", 400)
	parts := chunk("Para satu.\n\n"+long, 800, 120)
	if len(parts) < 2 {
		t.Fatalf("chunk: %d", len(parts))
	}
	for _, p := range parts {
		if len(p) > 800 {
			t.Fatalf("chunk too long: %d", len(p))
		}
	}
	s, ts := newTestServer(t)
	s.kb.Add(ownerID, "faq.txt", []byte("Ongkir ke Batam gratis untuk tas kulit.\n\nGaransi jahitan satu tahun.\n\nPembayaran lewat transfer bank."))
	_, b := call(t, ts, "POST", "/api/kb/search", map[string]any{"q": "garansi jahitan", "k": 2}, tok)
	if !strings.Contains(string(b), "Garansi jahitan") {
		t.Fatalf("search: %s", b)
	}
	if _, b = call(t, ts, "GET", "/api/kb", nil, tok); !strings.Contains(string(b), "faq.txt") {
		t.Fatalf("docs: %s", b)
	}
}

func TestBrainOff(t *testing.T) {
	_, ts := newTestServer(t)
	if c, _ := call(t, ts, "POST", "/v1/chat/completions", map[string]any{"model": "auto", "messages": []any{}}, tok); c != 503 {
		t.Fatalf("brain off want 503, got %d", c)
	}
	if c, b := call(t, ts, "GET", "/v1/models", nil, tok); c != 200 || !strings.Contains(string(b), `"auto"`) {
		t.Fatalf("models: %d %s", c, b)
	}
}

func TestBrainUpstreamProxy(t *testing.T) {
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("authorization") != "Bearer up-key" {
			w.WriteHeader(401)
			return
		}
		var body map[string]any
		_ = json.NewDecoder(r.Body).Decode(&body)
		_ = json.NewEncoder(w).Encode(map[string]any{"model": body["model"], "stream": body["stream"]})
	}))
	defer up.Close()
	s, ts := newTestServer(t)
	s.cfg.BrainMode, s.cfg.UpstreamURL, s.cfg.UpstreamKey, s.cfg.UpstreamModel = "upstream", up.URL, "up-key", "fast-model"
	_, b := call(t, ts, "POST", "/v1/chat/completions", map[string]any{"model": "auto", "stream": true, "messages": []any{}}, tok)
	if !strings.Contains(string(b), `"fast-model"`) || !strings.Contains(string(b), `"stream":false`) {
		t.Fatalf("proxy: %s", b)
	}
}

func TestMigrationsAreIdempotent(t *testing.T) {
	dir := t.TempDir()
	a, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	a.Put("x", "1")
	a.Close()
	b, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if b.Get("x", "") != "1" {
		t.Fatal("data lost across restart")
	}
	if r := b.One(`SELECT MAX(version) v FROM schema_migrations`); str(r["v"]) != fmt.Sprint(len(migrations)) {
		t.Fatalf("migrations: %v", r)
	}
}

// authDial sends the token in the Authorization header, as phones do.
func authDial(token string) *websocket.DialOptions {
	return &websocket.DialOptions{HTTPHeader: http.Header{"Authorization": {"Bearer " + token}}}
}
