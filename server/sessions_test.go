package main

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// pairDevice runs the whole pairing as the desktop (owner token) and the phone (no token) would.
func pairDevice(t *testing.T, ts interface{ URLFor(string) string }, call2 func(method, path string, body any, token string) (int, map[string]any), role string, proof ...map[string]any) (string, string) {
	t.Helper()
	code, p := call2("POST", "/api/pairing", map[string]any{}, tok)
	if code != 200 {
		t.Fatalf("start pairing: %d %v", code, p)
	}
	id, secret := p["id"].(string), p["secret"].(string)
	if code, _ := call2("POST", "/api/pairing/"+id+"/claim", map[string]any{"secret": "wrong", "name": "x"}, ""); code != 404 {
		t.Fatalf("wrong secret should fail, got %d", code)
	}
	cb := map[string]any{"secret": secret, "name": "Risky's phone", "platform": "android"}
	for _, p := range proof {
		for k, v := range p {
			cb[k] = v
		}
	}
	code, c := call2("POST", "/api/pairing/"+id+"/claim", cb, "")
	if code != 200 || len(c["match"].(string)) != 6 {
		t.Fatalf("claim: %d %v", code, c)
	}
	_, st := call2("GET", "/api/pairing/"+id, nil, tok)
	if st["match"] != c["match"] || st["name"] != "Risky's phone" {
		t.Fatalf("desktop should see the same match code: %v", st)
	}
	claim := c["claim"].(string)
	if code, _ := call2("POST", "/api/pairing/"+id+"/token", map[string]any{"secret": secret, "claim": claim}, ""); code != 202 {
		t.Fatalf("token before confirm should wait, got %d", code)
	}
	if code, cf := call2("POST", "/api/pairing/"+id+"/confirm", map[string]any{"role": role, "match": c["match"]}, tok); code != 200 {
		t.Fatalf("confirm: %d %v", code, cf)
	}
	// someone else who saw the QR code cannot collect the token
	if code, _ := call2("POST", "/api/pairing/"+id+"/token", map[string]any{"secret": secret}, ""); code != 403 {
		t.Fatalf("token without the claim secret should be 403, got %d", code)
	}
	code, tk := call2("POST", "/api/pairing/"+id+"/token", map[string]any{"secret": secret, "claim": claim}, "")
	if code != 200 || tk["role"] != role {
		t.Fatalf("token: %d %v", code, tk)
	}
	if code, _ := call2("POST", "/api/pairing/"+id+"/token", map[string]any{"secret": secret, "claim": claim}, ""); code == 200 {
		t.Fatal("the token must be handed out only once")
	}
	_, list := call2("GET", "/api/sessions", nil, tok)
	_ = list
	return tk["token"].(string), id
}

type tsURL struct{ base string }

func (u tsURL) URLFor(p string) string { return u.base + p }

func TestDeviceSessionsRolesAndRevoke(t *testing.T) {
	s, ts := newTestServer(t)
	call2 := func(method, path string, body any, token string) (int, map[string]any) {
		code, b := call(t, ts, method, path, body, token)
		out := map[string]any{}
		_ = json.Unmarshal(b, &out)
		return code, out
	}
	viewer, _ := pairDevice(t, tsURL{ts.URL}, call2, "viewer")
	pin := map[string]string{"X-Huzro-Pin": "246810"}
	approver, _ := pairDevice(t, tsURL{ts.URL}, call2, "approver", map[string]any{"pin": "246810"})

	// viewer reads, cannot write
	if code, _ := call(t, ts, "GET", "/api/approvals", nil, viewer); code != 200 {
		t.Fatalf("viewer read: %d", code)
	}
	if code, _ := call(t, ts, "POST", "/api/tasks", map[string]any{"device": "Phone", "goal": "x"}, viewer); code != 403 {
		t.Fatalf("viewer write should be 403, got %d", code)
	}
	if code, _ := call(t, ts, "POST", "/api/approvals/a1", map[string]any{"ok": true, "hash": "x"}, viewer); code != 403 {
		t.Fatalf("viewer approve should be 403, got %d", code)
	}
	// approver may answer but not create work or manage devices
	if code, _ := call(t, ts, "POST", "/api/tasks", map[string]any{"device": "Phone", "goal": "x"}, approver); code != 403 {
		t.Fatalf("approver create task should be 403, got %d", code)
	}
	if code, _ := call(t, ts, "POST", "/api/pairing", map[string]any{}, approver); code != 403 {
		t.Fatalf("device must not start pairing, got %d", code)
	}
	if code, _ := call(t, ts, "GET", "/api/sessions", nil, approver); code != 403 {
		t.Fatalf("device must not list sessions, got %d", code)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/none", map[string]any{"hash": "x"}, approver, pin); code != 400 {
		t.Fatalf("answer without ok should be 400, got %d", code)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/none", map[string]any{"ok": true, "hash": "x"}, approver, pin); code != 404 {
		t.Fatalf("unknown approval should be 404, got %d", code)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/none", map[string]any{"ok": true}, approver, pin); code != 400 {
		t.Fatalf("device answer without hash should be 400, got %d", code)
	}

	// a phone asks for approval; the approver must send back the hash it saw
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	ws, _, err := websocket.Dial(ctx, "ws"+ts.URL[4:]+"/ws/device?name=Phone", authDial(tok))
	if err != nil {
		t.Fatal(err)
	}
	defer ws.Close(websocket.StatusNormalClosure, "")
	req, _ := json.Marshal(map[string]any{"type": "approval_request", "id": "a1", "title": "Send reply to Budi", "reason": "ask first", "timeout_ms": 60000})
	_ = ws.Write(ctx, websocket.MessageText, req)
	var item map[string]any
	for i := 0; i < 50 && item == nil; i++ {
		time.Sleep(20 * time.Millisecond)
		for _, a := range s.hub.Approvals(ownerID) {
			if a["id"] == "a1" {
				item = a
			}
		}
	}
	if item == nil || item["hash"] == "" {
		t.Fatalf("approval with hash expected: %v", item)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/a1", map[string]any{"ok": true, "hash": item["hash"]}, approver, map[string]string{"X-Huzro-Pin": "111111"}); code != 401 {
		t.Fatalf("wrong PIN should be 401, got %d", code)
	}
	if code, b := callH(t, ts, "POST", "/api/approvals/a1", map[string]any{"ok": true, "hash": "0000"}, approver, pin); code != 409 {
		t.Fatalf("wrong hash should be 409, got %d %s", code, b)
	}
	if code, b := callH(t, ts, "POST", "/api/approvals/a1", map[string]any{"ok": true, "hash": item["hash"]}, approver, pin); code != 200 {
		t.Fatalf("right hash should pass, got %d %s", code, b)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/a1", map[string]any{"ok": true, "hash": item["hash"]}, approver, pin); code != 404 {
		t.Fatalf("an approval can be answered only once, got %d", code)
	}
	// an edited yes: only for a drafted reply; the device gets the owner's words
	wait := func(id string) map[string]any {
		for i := 0; i < 50; i++ {
			time.Sleep(20 * time.Millisecond)
			for _, a := range s.hub.Approvals(ownerID) {
				if a["id"] == id {
					return a
				}
			}
		}
		return nil
	}
	req2, _ := json.Marshal(map[string]any{"type": "approval_request", "id": "a2", "title": "t", "reason": "r", "kind": "reply", "draft": "Bisa kak", "timeout_ms": 60000})
	_ = ws.Write(ctx, websocket.MessageText, req2)
	it2 := wait("a2")
	req3, _ := json.Marshal(map[string]any{"type": "approval_request", "id": "a3", "title": "t", "reason": "r", "kind": "web", "timeout_ms": 60000})
	_ = ws.Write(ctx, websocket.MessageText, req3)
	it3 := wait("a3")
	if code, _ := callH(t, ts, "POST", "/api/approvals/a3", map[string]any{"ok": true, "hash": it3["hash"], "text": "x"}, approver, pin); code != 400 {
		t.Fatalf("editing a Chrome step should be 400, got %d", code)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/a2", map[string]any{"ok": false, "hash": it2["hash"], "text": "x"}, approver, pin); code != 400 {
		t.Fatalf("an edited no should be 400, got %d", code)
	}
	if code, b := callH(t, ts, "POST", "/api/approvals/a2", map[string]any{"ok": true, "hash": it2["hash"], "text": "Bisa kak, dikirim hari ini"}, approver, pin); code != 200 {
		t.Fatalf("an edited yes should pass, got %d %s", code, b)
	}
	for {
		rctx, cancel := context.WithTimeout(ctx, 2*time.Second)
		_, data, err := ws.Read(rctx)
		cancel()
		if err != nil {
			t.Fatal("no approval_answer reached the computer")
		}
		var m map[string]any
		_ = json.Unmarshal(data, &m)
		if m["type"] == "approval_answer" && m["id"] == "a2" {
			if m["text"] != "Bisa kak, dikirim hari ini" || m["ok"] != true {
				t.Fatalf("edited answer: %v", m)
			}
			break
		}
	}
	// what happened after the yes: the computer reports it, and a phone that was away reads it back for a day
	closed, _ := json.Marshal(map[string]any{"type": "approval_closed", "id": "a2", "result": "sent"})
	_ = ws.Write(ctx, websocket.MessageText, closed)
	odd, _ := json.Marshal(map[string]any{"type": "approval_closed", "id": "a3", "result": "<b>hi</b>", "decided_by": "computer"})
	_ = ws.Write(ctx, websocket.MessageText, odd)
	var recent []map[string]any
	for i := 0; i < 50 && (len(recent) < 2 || recent[0]["id"] != "a3"); i++ {
		time.Sleep(20 * time.Millisecond)
		recent = s.hub.Recent(ownerID)
	}
	if len(recent) != 3 || recent[0]["id"] != "a3" || recent[0]["result"] != "done" || recent[0]["decided_by"] != "computer" {
		t.Fatalf("recent, newest first, unknown result as done: %v", recent)
	}
	if r := recent[1]; r["id"] != "a2" || r["result"] != "sent" || r["decided_by"] != "phone" || r["kind"] != "reply" || r["device_key"] != nil {
		t.Fatalf("recent a2: %v", r)
	}
	if code, b := callH(t, ts, "GET", "/api/approvals/recent", nil, approver, pin); code != 200 || !strings.Contains(string(b), "\"sent\"") {
		t.Fatalf("a phone reads recent decisions: %d %s", code, b)
	}
	// approver cannot use routes outside its list, even ones that share a prefix
	if code, _ := call(t, ts, "POST", "/api/schedules", map[string]any{"device": "Phone", "goal": "x", "cron": "0 9 * * *"}, approver); code != 403 {
		t.Fatalf("approver settings should be 403, got %d", code)
	}
	// viewer and approver cannot register as a working phone
	if _, _, err := websocket.Dial(ctx, "ws"+ts.URL[4:]+"/ws/device?name=Evil", authDial(viewer)); err == nil {
		time.Sleep(50 * time.Millisecond)
		if s.hub.Online(ownerID) != nil {
			for _, n := range s.hub.Online(ownerID) {
				if n == "Evil" {
					t.Fatal("viewer must not connect as a device")
				}
			}
		}
	}

	// revoke works at once
	_, list := call(t, ts, "GET", "/api/sessions", nil, tok)
	var rows []map[string]any
	_ = json.Unmarshal(list, &rows)
	if len(rows) != 2 {
		t.Fatalf("two sessions expected, got %d", len(rows))
	}
	for _, r := range rows {
		call(t, ts, "DELETE", "/api/sessions/"+r["id"].(string), nil, tok)
	}
	if code, _ := call(t, ts, "GET", "/api/approvals", nil, viewer); code != 401 {
		t.Fatalf("revoked token should be 401, got %d", code)
	}
}

func TestPairingWrongMatchEnds(t *testing.T) {
	_, ts := newTestServer(t)
	call2 := func(method, path string, body any, token string) (int, map[string]any) {
		code, b := call(t, ts, method, path, body, token)
		out := map[string]any{}
		_ = json.Unmarshal(b, &out)
		return code, out
	}
	_, p := call2("POST", "/api/pairing", map[string]any{}, tok)
	id, secret := p["id"].(string), p["secret"].(string)
	_, c := call2("POST", "/api/pairing/"+id+"/claim", map[string]any{"secret": secret}, "")
	wrong := "000000"
	if c["match"] == wrong {
		wrong = "111111"
	}
	if code, _ := call2("POST", "/api/pairing/"+id+"/confirm", map[string]any{"role": "admin", "match": wrong}, tok); code != 409 {
		t.Fatalf("wrong match should fail, got %d", code)
	}
	if code, _ := call2("POST", "/api/pairing/"+id+"/confirm", map[string]any{"role": "admin", "match": c["match"]}, tok); code == 200 {
		t.Fatal("after a wrong match the pairing must be over")
	}
	if code, _ := call2("POST", "/api/pairing/"+id+"/claim", map[string]any{"secret": secret}, ""); code == 200 {
		t.Fatal("a claimed pairing cannot be claimed again")
	}
}

func TestApprovalParts(t *testing.T) {
	item := map[string]any{"id": "a1", "title": "t", "reason": "r"}
	msg := map[string]any{"customer": "Barang saya sobek", "draft": "Maaf ya kak", "channel": "WhatsApp", "contact": "Budi", "by": "Ayu", "kind": "reply", "held": "refund", "other": "x"}
	for k, max := range approvalParts {
		if v := clip(str(msg[k]), max); v != "" {
			item[k] = v
		}
	}
	if item["customer"] != "Barang saya sobek" || item["other"] != nil {
		t.Fatalf("parts: %v", item)
	}
	a := approvalHash(item)
	item["draft"] = "Maaf ya kak, kami ganti"
	if approvalHash(item) == a {
		t.Fatal("hash must cover the draft")
	}
}
