package main

import (
	"context"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// A fresh server's bot must not be claimable by whoever sends /start first; only the claim code works, once.
func TestTelegramOwnerClaim(t *testing.T) {
	s, _ := newTestServer(t)
	s.cfg.TelegramToken = "x"
	s.tg = NewTelegram(s)
	cap := &tgCapture{}
	s.tg.sendHook = cap.hook

	code := s.ownerClaimCode()
	if len(code) != 12 {
		t.Fatalf("claim code %q", code)
	}
	s.tg.handle(tgMsg("666", "/start"))
	if s.ownerChat() != "" {
		t.Fatal("a bare /start claimed the bot")
	}
	s.tg.handle(tgMsg("666", "/start WRONGCODE123"))
	if s.ownerChat() != "" {
		t.Fatal("a wrong code claimed the bot")
	}
	s.tg.handle(tgMsg("100", "/start "+code))
	if s.ownerChat() != "100" {
		t.Fatalf("owner chat = %q after the right code", s.ownerChat())
	}
	if s.ownerClaimCode() != "" {
		t.Fatal("claim code still offered after the bot was claimed")
	}
	s.tg.handle(tgMsg("666", "/start "+code))
	if s.ownerChat() != "100" {
		t.Fatal("a used code claimed the bot again")
	}
}

// A name taken from a URL can never address another account's phone, for the owner or a buyer.
func TestDevKeyCannotReachOtherAccounts(t *testing.T) {
	for _, c := range []struct {
		acct int64
		name string
	}{{ownerID, "a5/Phone"}, {ownerID, "a5%2FPhone"}, {2, "a5/Phone"}, {2, "../a5/Phone"}} {
		if k := devKey(c.acct, c.name); devAcct(k) != c.acct {
			t.Errorf("devKey(%d, %q) = %q belongs to account %d", c.acct, c.name, k, devAcct(k))
		}
	}
	if apKey(1, "ap-1") == apKey(5, "ap-1") {
		t.Error("approval ids of different accounts collide")
	}
}

// The dashboard authenticates its WebSocket with the subprotocol "bearer.<token>", since browsers cannot set headers.
func TestDashboardSubprotocolAuth(t *testing.T) {
	_, ts := newTestServer(t)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	u := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws/dashboard"
	ws, _, err := websocket.Dial(ctx, u, &websocket.DialOptions{Subprotocols: []string{"huzro", "bearer." + tok}})
	if err != nil {
		t.Fatal(err)
	}
	if ws.Subprotocol() != "huzro" {
		t.Fatalf("subprotocol %q", ws.Subprotocol())
	}
	ws.Close(websocket.StatusNormalClosure, "")
	if _, _, err := websocket.Dial(ctx, u, &websocket.DialOptions{Subprotocols: []string{"huzro", "bearer.wrong"}}); err == nil {
		t.Fatal("wrong subprotocol token accepted")
	}
}

// Memory exports are encrypted at rest when DATA_KEY is set and come back unchanged.
func TestMemoryEncryptedAtRest(t *testing.T) {
	s, ts := newTestServer(t)
	s.cfg.DataKey = make([]byte, 32)
	body := []byte(`{"secret":"my private memory"}`)
	if c, b := call(t, ts, "POST", "/api/memory/push?device=Phone", body, tok); c != 200 {
		t.Fatalf("push %d %s", c, b)
	}
	row := s.db.One(`SELECT body FROM memory_snapshots ORDER BY id DESC LIMIT 1`)
	if strings.Contains(str(row["body"]), "private") {
		t.Fatal("memory stored in plain text")
	}
	if c, b := call(t, ts, "GET", "/api/memory/pull", nil, tok); c != 200 || !strings.Contains(string(b), "my private memory") {
		t.Fatalf("pull %d %s", c, b)
	}
}

// Legacy anchors only move forward, so a rolled-back vault cannot be re-anchored.
func TestLegacyAnchorAppendOnly(t *testing.T) {
	_, ts := newTestServer(t)
	h := strings.Repeat("ab", 32)
	if c, b := call(t, ts, "POST", "/api/legacy/anchor", map[string]any{"version": 5, "hash": h}, tok); c != 200 {
		t.Fatalf("%d %s", c, b)
	}
	if c, _ := call(t, ts, "POST", "/api/legacy/anchor", map[string]any{"version": 3, "hash": h}, tok); c != 409 {
		t.Fatalf("rollback accepted: %d", c)
	}
	if c, b := call(t, ts, "GET", "/api/legacy/anchor", nil, tok); c != 200 || !strings.Contains(string(b), `"version":5`) {
		t.Fatalf("%d %s", c, b)
	}
}
