package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func postWaitlist(t *testing.T, ts *httptest.Server, body map[string]any, origin, ip string) (int, map[string]any, http.Header) {
	t.Helper()
	b, _ := json.Marshal(body)
	req, _ := http.NewRequest("POST", ts.URL+"/api/public/waitlist", bytes.NewReader(b))
	req.Header.Set("content-type", "application/json")
	if origin != "" {
		req.Header.Set("origin", origin)
	}
	if ip != "" {
		req.Header.Set("x-forwarded-for", ip)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	_ = json.NewDecoder(resp.Body).Decode(&m)
	return resp.StatusCode, m, resp.Header
}

func TestWaitlistContact(t *testing.T) {
	for in, want := range map[string]string{"a@b.co": "a@b.co", "@risky_k": "@risky_k", "risky_k": "@risky_k", "https://t.me/risky_k": "@risky_k"} {
		if got, _, ok := waitlistContact(in); !ok || got != want {
			t.Fatalf("%q -> %q %v", in, got, ok)
		}
	}
	for _, bad := range []string{"", "a@b", "<a@b.co>", "abc", "@1abc", strings.Repeat("a", 130) + "@b.co"} {
		if _, _, ok := waitlistContact(bad); ok {
			t.Fatalf("accepted %q", bad)
		}
	}
	s := &Server{}
	for o, want := range map[string]bool{"https://huzro.com": true, "https://id.huzro.com": true, "https://evilhuzro.com": false,
		"http://huzro.com": false, "https://x.com/.huzro.com": false, "https://a@b.huzro.com": false, "": false} {
		if s.waitlistOrigin(o) != want {
			t.Fatalf("origin %q", o)
		}
	}
}

func TestWaitlistFlow(t *testing.T) {
	s, ts := newTestServer(t)
	s.cfg.TrustProxyHeader = "x-forwarded-for"
	s.cfg.TelegramToken = "x"
	s.tg = NewTelegram(s)
	cap := &tgCapture{}
	s.tg.sendHook = cap.hook
	s.db.Put("tg_chat", "100")
	s.syncOwnerChat()

	// preflight from the website gets CORS headers; another site does not
	req, _ := http.NewRequest("OPTIONS", ts.URL+"/api/public/waitlist", nil)
	req.Header.Set("origin", "https://id.huzro.com")
	resp, _ := http.DefaultClient.Do(req)
	if resp.StatusCode != 204 || resp.Header.Get("access-control-allow-origin") != "https://id.huzro.com" {
		t.Fatalf("preflight: %d %q", resp.StatusCode, resp.Header.Get("access-control-allow-origin"))
	}
	if code, _, h := postWaitlist(t, ts, map[string]any{"name": "X", "contact": "x@y.co", "platform": "android"}, "https://evil.example", "9.9.9.9"); code != 403 || h.Get("access-control-allow-origin") != "" {
		t.Fatalf("another site: %d %q", code, h.Get("access-control-allow-origin"))
	}

	code, m, h := postWaitlist(t, ts, map[string]any{"name": "  Ana   Putri ", "contact": "@ana_putri", "platform": "Android", "lang": "id",
		"country": "Indonesia", "reason": "I want my grandmother's stories kept.", "collaborate": true, "skills": []string{"research", "Translation", "hacking"}, "source": "X"}, "https://huzro.com", "1.1.1.1")
	if code != 200 || m["ok"] != true || h.Get("access-control-allow-origin") != "https://huzro.com" {
		t.Fatalf("sign-up: %d %v", code, m)
	}
	// the owner is told on Telegram
	found := false
	for _, msg := range cap.msgs {
		if msg.Get("_method") == "sendMessage" && msg.Get("chat_id") == "100" && strings.Contains(msg.Get("text"), "Ana Putri · @ana_putri") &&
			strings.Contains(msg.Get("text"), "Wants to collaborate: research, translation") && strings.Contains(msg.Get("text"), "country: Indonesia") {
			found = true
		}
	}
	if !found {
		t.Fatal("owner not notified")
	}
	// duplicates are not stored twice; bad input is refused; the honeypot stores nothing
	if _, m, _ := postWaitlist(t, ts, map[string]any{"name": "Ana", "contact": "@ANA_PUTRI", "platform": "ios"}, "https://huzro.com", "1.1.1.2"); m["already"] != true {
		t.Fatalf("duplicate: %v", m)
	}
	if code, _, _ := postWaitlist(t, ts, map[string]any{"name": "B", "contact": "nope", "platform": "android"}, "", "1.1.1.3"); code != 400 {
		t.Fatalf("bad contact: %d", code)
	}
	if code, _, _ := postWaitlist(t, ts, map[string]any{"name": "B", "contact": "b@c.co", "platform": "symbian"}, "", "1.1.1.3"); code != 400 {
		t.Fatalf("bad platform: %d", code)
	}
	if code, _, _ := postWaitlist(t, ts, map[string]any{"name": "B", "contact": "b@c.co", "platform": "android", "reason": strings.Repeat("x", 601)}, "", "1.1.1.3"); code != 400 {
		t.Fatalf("long reason: %d", code)
	}
	if code, _, _ := postWaitlist(t, ts, map[string]any{"name": "Bot", "contact": "bot@c.co", "platform": "android", "website": "x"}, "", "1.1.1.4"); code != 200 {
		t.Fatalf("honeypot: %d", code)
	}
	if r := s.db.One(`SELECT COUNT(*) AS n FROM waitlist`); toInt(r["n"]) != 1 {
		t.Fatalf("stored %v", r["n"])
	}
	// the raw IP is never stored
	if r := s.db.One(`SELECT ip_hash FROM waitlist`); strings.Contains(str(r["ip_hash"]), "1.1.1.1") || len(str(r["ip_hash"])) != 16 {
		t.Fatalf("ip stored: %v", r)
	}
	// rate limit: 5 per hour per address
	for i := 0; i < 6; i++ {
		code, _, _ = postWaitlist(t, ts, map[string]any{"name": "C", "contact": "c" + itoa(i) + "@d.co", "platform": "linux"}, "", "2.2.2.2")
	}
	if code != 429 {
		t.Fatalf("rate limit: %d", code)
	}

	// owner list, mark sent, delete; nobody else can
	if code, _ := call(t, ts, "GET", "/api/waitlist", nil, ""); code != 401 {
		t.Fatalf("list without token: %d", code)
	}
	code, b := call(t, ts, "GET", "/api/waitlist", nil, tok)
	var rows []map[string]any
	_ = json.Unmarshal(b, &rows)
	if code != 200 || len(rows) != 6 {
		t.Fatalf("list: %d %d", code, len(rows))
	}
	ana := ""
	for _, r := range rows {
		if r["contact"] == "@ana_putri" {
			ana = itoa(int(r["id"].(float64)))
		}
	}
	if code, _ := call(t, ts, "POST", "/api/waitlist/"+ana+"/sent", nil, tok); code != 200 {
		t.Fatalf("sent: %d", code)
	}
	if r := s.db.One(`SELECT status FROM waitlist WHERE id=?`, ana); str(r["status"]) != "sent" {
		t.Fatal("not marked sent")
	}
	if !strings.Contains(s.waitlistText(), "#") || strings.Contains(s.waitlistText(), "@ana_putri") {
		t.Fatalf("waitlist text: %s", s.waitlistText())
	}
	if code, _ := call(t, ts, "DELETE", "/api/waitlist/"+ana, nil, tok); code != 200 {
		t.Fatalf("delete: %d", code)
	}
	if code, _ := call(t, ts, "DELETE", "/api/waitlist/"+ana, nil, tok); code != 404 {
		t.Fatalf("delete twice: %d", code)
	}
}

func TestWaitlistPhone(t *testing.T) {
	for in, want := range map[string]string{"+62 812-3456-7890": "+6281234567890", "0812 3456 7890": "081234567890", "(021) 555.1234": "0215551234"} {
		if got, ok := waitlistPhone(in); !ok || got != want {
			t.Fatalf("%q -> %q %v", in, got, ok)
		}
	}
	for _, bad := range []string{"", "12345", "0812abc", "62+812345678", strings.Repeat("1", 16)} {
		if _, ok := waitlistPhone(bad); ok {
			t.Fatalf("accepted %q", bad)
		}
	}
}

func TestBusinessPilotApplication(t *testing.T) {
	s, ts := newTestServer(t)
	s.cfg.TrustProxyHeader = "x-forwarded-for"
	s.cfg.TelegramToken = "x"
	s.tg = NewTelegram(s)
	cap := &tgCapture{}
	s.tg.sendHook = cap.hook
	s.db.Put("tg_chat", "100")
	s.syncOwnerChat()
	texts := func() string {
		var all []string
		for _, m := range cap.msgs {
			if m.Get("_method") == "sendMessage" {
				all = append(all, m.Get("text"))
			}
		}
		return strings.Join(all, "\n---\n")
	}

	// already on the free waitlist with the same email
	if code, _, _ := postWaitlist(t, ts, map[string]any{"name": "Dewi", "contact": "dewi@toko.id", "platform": "android"}, "https://huzro.com", "3.3.3.1"); code != 200 {
		t.Fatal(code)
	}
	pilot := map[string]any{"name": "Dewi", "contact": "dewi@toko.id", "phone": "+62 812-3456-7890", "platform": "android", "lang": "id",
		"country": "Batam", "reason": "PILOT\nType: Online shop\nChannels: WhatsApp Business, Lazada", "source": "business-pilot-id"}
	code, m, _ := postWaitlist(t, ts, pilot, "https://id.huzro.com", "3.3.3.2")
	if code != 200 || m["ok"] != true || m["already"] == true {
		t.Fatalf("pilot after free sign-up: %d %v", code, m)
	}
	if x := texts(); !strings.Contains(x, "New business pilot application") || !strings.Contains(x, "WA: +6281234567890") || !strings.Contains(x, "Lazada") {
		t.Fatalf("owner not told about the pilot:\n%s", x)
	}
	// a pilot application needs a number
	bad := map[string]any{}
	for k, v := range pilot {
		bad[k] = v
	}
	bad["contact"], bad["phone"] = "other@toko.id", "abc"
	if code, _, _ := postWaitlist(t, ts, bad, "", "3.3.3.3"); code != 400 {
		t.Fatalf("no number: %d", code)
	}
	// applying twice is not stored twice, but the owner still hears about it
	if _, m, _ := postWaitlist(t, ts, pilot, "", "3.3.3.4"); m["already"] != true {
		t.Fatalf("second pilot: %v", m)
	}
	if !strings.Contains(texts(), "applied again") {
		t.Fatal("second application not forwarded")
	}
	if r := s.db.One(`SELECT COUNT(*) AS n FROM waitlist`); toInt(r["n"]) != 2 {
		t.Fatalf("stored %v", r["n"])
	}
}
