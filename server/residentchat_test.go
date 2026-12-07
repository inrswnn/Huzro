package main

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func postChat(t *testing.T, ts *httptest.Server, body map[string]any, origin, ip string) (int, map[string]any) {
	t.Helper()
	b, _ := json.Marshal(body)
	req, _ := http.NewRequest("POST", ts.URL+"/api/public/world/chat", bytes.NewReader(b))
	req.Header.Set("content-type", "application/json")
	if origin != "" {
		req.Header.Set("origin", origin)
	}
	req.Header.Set("x-forwarded-for", ip)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	_ = json.NewDecoder(resp.Body).Decode(&m)
	return resp.StatusCode, m
}

func TestResidentChat(t *testing.T) {
	s, ts := newTestServer(t)
	s.cfg.TrustProxyHeader = "x-forwarded-for"
	s.cfg.PublicWorld = true
	s.cfg.ChatDaily = 3
	s.cfg.ChatGlobalDaily = 100
	s.cfg.ChatModel = "test-model"
	w := NewWorld(s.db, 10*time.Minute, 42)
	if err := w.Seed("Risky"); err != nil {
		t.Fatal(err)
	}
	w.Tick()
	s.world = w
	aruID := toInt(s.db.One(`SELECT id FROM w_entities WHERE name='Aru'`)["id"])
	_, _ = s.db.Exec(`INSERT INTO w_memories(entity_id,at,text,importance) VALUES(?,?,?,?)`, aruID, now(), "Talked with Risky about his plans", 9.0)

	// a fake model endpoint that records the prompt it was sent
	var gotSystem, gotModel, gotAuth string
	var calls int
	up := httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		calls++
		gotAuth = r.Header.Get("authorization")
		var in struct {
			Model    string           `json:"model"`
			Messages []map[string]any `json:"messages"`
		}
		b, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(b, &in)
		gotModel = in.Model
		gotSystem = str(in.Messages[0]["content"])
		_ = json.NewEncoder(rw).Encode(map[string]any{"choices": []any{map[string]any{"message": map[string]any{
			"content": "<think>plan</think>Halo! Aku resident digital di Huzro World."}}}})
	}))
	defer up.Close()

	aru := toInt(s.db.One(`SELECT id FROM w_entities WHERE name='Aru'`)["id"])
	owner := toInt(s.db.Get("owner_entity", "0"))
	if aru == 0 || owner == 0 {
		t.Fatal("world not seeded")
	}

	// off without a key
	if c, _ := postChat(t, ts, map[string]any{"resident": aru, "message": "halo"}, "https://huzro.com", "9.9.9.1"); c != 503 {
		t.Fatalf("chat without key: %d", c)
	}
	s.cfg.ChatURL, s.cfg.ChatKey = up.URL, "k-test"

	c, m := postChat(t, ts, map[string]any{"resident": aru, "message": "halo, kamu manusia?",
		"history": []any{map[string]any{"role": "visitor", "text": "hai"}, map[string]any{"role": "resident", "text": "hai juga"}}}, "https://id.huzro.com", "9.9.9.1")
	if c != 200 || str(m["reply"]) != "Halo! Aku resident digital di Huzro World." || str(m["resident"]) != "Aru" {
		t.Fatalf("chat: %d %v", c, m)
	}
	if gotModel != "test-model" || gotAuth != "Bearer k-test" {
		t.Fatalf("model call: %q %q", gotModel, gotAuth)
	}
	for _, want := range []string{"You are Aru", "digital resident", "Constitutional Court", "Never claim to be"} {
		if !strings.Contains(gotSystem, want) {
			t.Fatalf("system prompt lacks %q", want)
		}
	}
	if strings.Contains(gotSystem, "Risky") {
		t.Fatal("the owner's name leaked into a resident's prompt")
	}

	// the owner's own representation is never offered, nor unknown ids
	if c, _ := postChat(t, ts, map[string]any{"resident": owner, "message": "halo"}, "https://huzro.com", "9.9.9.2"); c != 404 {
		t.Fatalf("owner entity: %d", c)
	}
	if c, _ := postChat(t, ts, map[string]any{"resident": 99999, "message": "halo"}, "https://huzro.com", "9.9.9.2"); c != 404 {
		t.Fatalf("unknown resident: %d", c)
	}
	// bad input and foreign sites
	if c, _ := postChat(t, ts, map[string]any{"resident": aru, "message": strings.Repeat("a", 401)}, "https://huzro.com", "9.9.9.3"); c != 400 {
		t.Fatalf("long message: %d", c)
	}
	if c, _ := postChat(t, ts, map[string]any{"resident": aru, "message": "halo"}, "https://evil.example", "9.9.9.3"); c != 403 {
		t.Fatalf("foreign origin: %d", c)
	}
	// per-visitor daily limit (3): two more pass, the next is refused
	for i := 0; i < 2; i++ {
		if c, _ := postChat(t, ts, map[string]any{"resident": aru, "message": "lagi"}, "https://huzro.com", "9.9.9.1"); c != 200 {
			t.Fatalf("message %d: %d", i+2, c)
		}
	}
	if c, _ := postChat(t, ts, map[string]any{"resident": aru, "message": "lagi"}, "https://huzro.com", "9.9.9.1"); c != 429 {
		t.Fatalf("over the daily limit: %d", c)
	}
	// nothing the visitor wrote is stored; only a day counter
	if n := s.db.One(`SELECT COUNT(*) AS n FROM w_events WHERE text LIKE '%manusia%'`); toInt(n["n"]) != 0 {
		t.Fatal("a visitor's message was stored")
	}
	if calls != 3 {
		t.Fatalf("model called %d times, want 3", calls)
	}
}

func TestCleanReply(t *testing.T) {
	if got := cleanReply("<think>a</think> hi <think>b"); got != "hi" {
		t.Fatalf("got %q", got)
	}
}
