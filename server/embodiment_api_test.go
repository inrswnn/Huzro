package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"huzro.com/server/embodiment/adapter"
)

// callKey is call() with a channel key header.
func callKey(t *testing.T, ts *httptest.Server, method, path string, body any, key string) (int, map[string]any) {
	t.Helper()
	var rd io.Reader
	if body != nil {
		j, _ := json.Marshal(body)
		rd = bytes.NewReader(j)
	}
	req, _ := http.NewRequest(method, ts.URL+path, rd)
	req.Header.Set("authorization", "Bearer "+tok)
	if key != "" {
		req.Header.Set("X-Huzro-Channel-Key", key)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	out, _ := io.ReadAll(resp.Body)
	var m map[string]any
	_ = json.Unmarshal(out, &m)
	return resp.StatusCode, m
}

func TestEmbodimentAPIFlow(t *testing.T) {
	s, ts := newTestServer(t)
	if code, _ := call(t, ts, "GET", "/api/embodiment", nil, ""); code != 401 {
		t.Fatalf("no token: %d", code)
	}
	keys := map[string]string{}
	for _, ch := range []string{"neural", "gaze", "switch", "caregiver", "body"} {
		code, m := callKey(t, ts, "POST", "/api/embodiment/channels", map[string]any{"channel": ch, "label": "test " + ch}, keys["gaze"])
		if code != 200 || !strings.HasPrefix(m["key"].(string), "hc_") {
			t.Fatalf("register %s: %d %v", ch, code, m)
		}
		keys[ch] = m["key"].(string)
	}
	// once a confirmation-capable key exists, the account token alone cannot add a device, nor can a decoder key
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/channels", map[string]any{"channel": "switch"}, ""); code != 403 {
		t.Fatalf("new key without the user's device: %d", code)
	}
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/channels", map[string]any{"channel": "switch"}, keys["neural"]); code != 403 {
		t.Fatalf("new key approved by the decoder's key: %d", code)
	}
	_, st := callKey(t, ts, "GET", "/api/embodiment", nil, "")
	if st["status"].(map[string]any)["state"] != "safe_stop" {
		t.Fatalf("should start in safe stop: %v", st)
	}
	// without a key, a declared user channel is refused
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/intent", map[string]any{"action": "speak", "confidence": 0.99, "source": "neural"}, ""); code != 403 {
		t.Fatalf("declared channel without key: %d", code)
	}
	// telemetry needs the body key
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/telemetry", map[string]any{"signal_quality": 0.9, "sensors_ok": true, "battery": 0.9}, keys["gaze"]); code != 403 {
		t.Fatalf("telemetry with a gaze key: %d", code)
	}
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/telemetry", map[string]any{"signal_quality": 0.9, "sensors_ok": true, "battery": 0.9}, keys["body"]); code != 200 {
		t.Fatalf("telemetry: %d", code)
	}
	// the caregiver key cannot pose as gaze, and cannot resume
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/resume", map[string]any{"source": "gaze"}, keys["caregiver"]); code != 403 {
		t.Fatalf("caregiver key posing as gaze: %d", code)
	}
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/resume", map[string]any{}, keys["caregiver"]); code != 409 {
		t.Fatalf("caregiver resumed: %d", code)
	}
	if code, m := callKey(t, ts, "POST", "/api/embodiment/resume", map[string]any{}, keys["gaze"]); code != 200 {
		t.Fatalf("resume: %d %v", code, m)
	}
	_, d := callKey(t, ts, "POST", "/api/embodiment/intent", map[string]any{"action": "grasp", "confidence": 0.97,
		"target": []float64{0.3, 0.1, 0.8}, "force": 300}, keys["neural"])
	if d["outcome"] != "confirm" {
		t.Fatalf("grasp not held for confirmation: %v", d)
	}
	id := itoa(int(d["pending"].(float64)))
	if _, d2 := callKey(t, ts, "POST", "/api/embodiment/confirm/"+id, map[string]any{"yes": true}, keys["neural"]); d2["outcome"] != "rejected" {
		t.Fatalf("decoder channel confirmed: %v", d2)
	}
	if _, d = callKey(t, ts, "POST", "/api/v1/embodiment/confirm/"+id, map[string]any{"yes": true}, keys["switch"]); d["outcome"] != "execute" {
		t.Fatalf("confirm: %v", d)
	}
	if code, _ := callKey(t, ts, "GET", "/api/embodiment/next", nil, keys["neural"]); code != 403 {
		t.Fatalf("next with a neural key: %d", code)
	}
	code, cmd := callKey(t, ts, "GET", "/api/embodiment/next", nil, keys["body"])
	if code != 200 || cmd["action"] != "grasp" || cmd["force"].(float64) != 20 || cmd["watchdog_ms"].(float64) != 250 {
		t.Fatalf("next: %d %v", code, cmd)
	}
	callKey(t, ts, "POST", "/api/embodiment/done/"+itoa(int(cmd["id"].(float64))), map[string]any{"ok": true}, keys["body"])
	// standby and stop work without any key
	callKey(t, ts, "POST", "/api/embodiment/standby", map[string]any{"source": "caregiver", "reason": "night"}, "")
	if _, d := callKey(t, ts, "POST", "/api/embodiment/intent", map[string]any{"action": "speak", "confidence": 0.99}, keys["neural"]); d["outcome"] != "ignored" {
		t.Fatalf("intent in standby: %v", d)
	}
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/arm", map[string]any{}, keys["neural"]); code != 403 {
		t.Fatalf("decoder armed itself: %d", code)
	}
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/arm", map[string]any{}, keys["gaze"]); code != 202 {
		t.Fatalf("first arm click: %d", code)
	}
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/arm", map[string]any{}, keys["gaze"]); code != 200 {
		t.Fatalf("arm: %d", code)
	}
	callKey(t, ts, "POST", "/api/embodiment/stop", map[string]any{"source": "caregiver", "reason": "dinner time"}, "")
	_, st = callKey(t, ts, "GET", "/api/embodiment", nil, "")
	if st["status"].(map[string]any)["state"] != "safe_stop" {
		t.Fatalf("stop: %v", st)
	}
	// a revoked key stops working
	callKey(t, ts, "DELETE", "/api/embodiment/channels/switch", nil, "")
	if code, _ := callKey(t, ts, "POST", "/api/embodiment/resume", map[string]any{}, keys["switch"]); code != 403 {
		t.Fatalf("revoked key accepted: %d", code)
	}

	_, au := callKey(t, ts, "GET", "/api/embodiment/audit", nil, "")
	if au["verified"] != true {
		t.Fatalf("audit not verified: %v", au["detail"])
	}
	kinds := []string{}
	for _, e := range au["entries"].([]any) {
		kinds = append(kinds, e.(map[string]any)["kind"].(string))
	}
	got := strings.Join(kinds, ",")
	for _, want := range []string{"await,refused,confirmed,execute,done,standby", "arm,safe_stop"} {
		if !strings.Contains(got, want) {
			t.Fatalf("audit kinds %s do not contain %s", got, want)
		}
	}
	// at rest the log is sealed: no action name or detail in the database
	raw := s.db.One(`SELECT group_concat(body, '|') AS b FROM embodiment_audit`)
	if strings.Contains(str(raw["b"]), "grasp") || strings.Contains(str(raw["b"]), "dinner") || !strings.HasPrefix(str(raw["b"]), encPrefix) {
		t.Fatal("audit entries are not sealed at rest")
	}

	// a server restart: the controller is rebuilt in safe stop and the stored chain continues
	n := len(kinds)
	s.emb = nil
	s.embOnce = sync.Once{}
	_, st = callKey(t, ts, "GET", "/api/embodiment", nil, "")
	if st["status"].(map[string]any)["state"] != "safe_stop" {
		t.Fatalf("after restart: %v", st)
	}
	_, au = callKey(t, ts, "GET", "/api/embodiment/audit", nil, "")
	if au["verified"] != true || len(au["entries"].([]any)) != n+1 {
		t.Fatalf("chain after restart: verified=%v n=%d detail=%v", au["verified"], len(au["entries"].([]any)), au["detail"])
	}
	// retention: old entries go, the anchor keeps the rest verifiable, and new entries chain on
	s.db.Exec(`UPDATE embodiment_audit SET at='2020-01-01T00:00:00Z' WHERE seq<=5`)
	s.bodies().ret = 30
	s.bodies().prune(time.Now())
	_, au = callKey(t, ts, "GET", "/api/embodiment/audit", nil, "")
	es := au["entries"].([]any)
	if au["verified"] != true || es[0].(map[string]any)["seq"].(float64) != 6 {
		t.Fatalf("after retention: verified=%v first=%v detail=%v", au["verified"], es[0], au["detail"])
	}
	// the user's own retention choice wins over the server default
	_, st = callKey(t, ts, "GET", "/api/embodiment", nil, "")
	prof := st["profile"].(map[string]any)
	prof["retention_days"] = 3650
	if code, m := callKey(t, ts, "PUT", "/api/embodiment/profile", map[string]any{"profile": prof}, keys["gaze"]); code != 200 {
		t.Fatalf("set retention: %d %v", code, m)
	}
	s.db.Exec(`UPDATE embodiment_audit SET at='2025-06-01T00:00:00Z' WHERE seq<=8`)
	s.bodies().prune(time.Now())
	if r := s.db.One(`SELECT MIN(seq) AS m FROM embodiment_audit`); r == nil || itoa(int(r["m"].(int64))) != "6" {
		t.Fatalf("user's longer retention ignored: %v", r)
	}
	// tampering with a stored entry is detected
	s.db.Exec(`UPDATE embodiment_audit SET prev='x' WHERE seq=7`)
	if _, au = callKey(t, ts, "GET", "/api/embodiment/audit", nil, ""); au["verified"] != false {
		t.Fatal("tampering not detected")
	}
}

func itoa(n int) string { b, _ := json.Marshal(n); return string(b) }

// End to end: the reference body adapter takes a confirmed command from the server and runs it on a simulated body.
func TestEmbodimentBodyAdapter(t *testing.T) {
	_, ts := newTestServer(t)
	keys := map[string]string{}
	for _, ch := range []string{"gaze", "neural", "body"} {
		_, m := callKey(t, ts, "POST", "/api/embodiment/channels", map[string]any{"channel": ch}, keys["gaze"])
		keys[ch] = m["key"].(string)
	}
	body := &adapter.SimBody{MaxSpeed: 0.25}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go adapter.Run(ctx, adapter.Client{Base: ts.URL, Token: tok, Key: keys["body"]}, body, 50*time.Millisecond, func() float64 { return 0.9 }, nil)
	time.Sleep(150 * time.Millisecond)
	if code, m := callKey(t, ts, "POST", "/api/embodiment/resume", map[string]any{}, keys["gaze"]); code != 200 {
		t.Fatalf("resume: %d %v", code, m)
	}
	_, d := callKey(t, ts, "POST", "/api/embodiment/intent", map[string]any{"action": "point", "confidence": 0.95, "target": []float64{0.05, 0, 0}}, keys["neural"])
	if d["outcome"] != "execute" {
		t.Fatalf("point: %v", d)
	}
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) && len(body.Done()) == 0 {
		time.Sleep(50 * time.Millisecond)
	}
	if got := body.Done(); len(got) != 1 || got[0] != "point" || body.Pos[0] < 0.049 {
		t.Fatalf("body did not run the command: %v pos=%v", got, body.Pos)
	}
}
