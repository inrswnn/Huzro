package main

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"
)

// callH is call with extra headers.
func callH(t *testing.T, ts *httptest.Server, method, path string, body any, token string, h map[string]string) (int, []byte) {
	t.Helper()
	var rd io.Reader
	var raw []byte
	if body != nil {
		raw, _ = json.Marshal(body)
		rd = bytes.NewReader(raw)
	}
	req, _ := http.NewRequest(method, ts.URL+path, rd)
	if token != "" {
		req.Header.Set("authorization", "Bearer "+token)
	}
	for k, v := range h {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	out, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, out
}

func signed(t *testing.T, key *ecdsa.PrivateKey, method, path string, body any, at time.Time) map[string]string {
	raw, _ := json.Marshal(body)
	ts := strconv.FormatInt(at.Unix(), 10)
	h := sha256.Sum256(proofMessage(method, path, ts, raw))
	sig, err := ecdsa.SignASN1(rand.Reader, key, h[:])
	if err != nil {
		t.Fatal(err)
	}
	return map[string]string{"X-Huzro-Ts": ts, "X-Huzro-Sig": base64.StdEncoding.EncodeToString(sig)}
}

func TestDeviceKeyPinPauseAndPolicy(t *testing.T) {
	_, ts := newTestServer(t)
	call2 := func(method, path string, body any, token string) (int, map[string]any) {
		code, b := call(t, ts, method, path, body, token)
		out := map[string]any{}
		_ = json.Unmarshal(b, &out)
		return code, out
	}
	// an approver without a PIN or key is refused at confirm
	_, p := call2("POST", "/api/pairing", map[string]any{}, tok)
	_, c := call2("POST", "/api/pairing/"+p["id"].(string)+"/claim", map[string]any{"secret": p["secret"]}, "")
	if code, _ := call2("POST", "/api/pairing/"+p["id"].(string)+"/confirm", map[string]any{"role": "approver", "match": c["match"]}, tok); code != 409 {
		t.Fatalf("approver without proof should be 409, got %d", code)
	}
	if code, _ := call2("POST", "/api/pairing", map[string]any{}, tok); code != 200 {
		t.Fatal("pairing again")
	}
	// a bad key or PIN is refused at claim
	_, p = call2("POST", "/api/pairing", map[string]any{}, tok)
	if code, _ := call2("POST", "/api/pairing/"+p["id"].(string)+"/claim", map[string]any{"secret": p["secret"], "pin": "12"}, ""); code != 400 {
		t.Fatalf("short PIN should be 400, got %d", code)
	}

	// pair with a hardware key
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	der, _ := x509.MarshalPKIXPublicKey(&key.PublicKey)
	phone, _ := pairDevice(t, tsURL{ts.URL}, call2, "approver", map[string]any{"pubkey": base64.StdEncoding.EncodeToString(der)})
	body := map[string]any{"ok": true, "hash": "x"}
	if code, _ := call(t, ts, "POST", "/api/approvals/z", body, phone); code != 401 {
		t.Fatalf("no signature should be 401, got %d", code)
	}
	h := signed(t, key, "POST", "/api/approvals/z", body, time.Now())
	if code, b := callH(t, ts, "POST", "/api/approvals/z", body, phone, h); code != 404 {
		t.Fatalf("signed answer should reach the handler (404 unknown approval), got %d %s", code, b)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/z", body, phone, h); code != 409 {
		t.Fatalf("replayed signature should be 409, got %d", code)
	}
	other := map[string]any{"ok": false, "hash": "x"}
	if code, _ := callH(t, ts, "POST", "/api/approvals/z", other, phone, h); code != 401 {
		t.Fatalf("signature over another body should be 401, got %d", code)
	}
	old := signed(t, key, "POST", "/api/approvals/z", body, time.Now().Add(-5*time.Minute))
	if code, _ := callH(t, ts, "POST", "/api/approvals/z", body, phone, old); code != 401 {
		t.Fatalf("old signature should be 401, got %d", code)
	}
	// pause-all needs no proof and reaches the working devices
	if code, b := call(t, ts, "POST", "/api/pause-all", map[string]any{"paused": true}, phone); code != 200 {
		t.Fatalf("approver pause-all: %d %s", code, b)
	}

	// PIN phone: 5 wrong PINs lock it
	pinPhone, _ := pairDevice(t, tsURL{ts.URL}, call2, "approver", map[string]any{"pin": "4321"})
	for i := 0; i < 4; i++ {
		if code, _ := callH(t, ts, "POST", "/api/approvals/z", body, pinPhone, map[string]string{"X-Huzro-Pin": "0000"}); code != 401 {
			t.Fatalf("wrong PIN %d should be 401, got %d", i, code)
		}
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/z", body, pinPhone, map[string]string{"X-Huzro-Pin": "0000"}); code != 429 {
		t.Fatalf("fifth wrong PIN should lock (429), got %d", code)
	}
	if code, _ := callH(t, ts, "POST", "/api/approvals/z", body, pinPhone, map[string]string{"X-Huzro-Pin": "4321"}); code != 429 {
		t.Fatalf("locked phone should stay locked even with the right PIN, got %d", code)
	}

	// policy: money always asks; caps are counted
	if code, _ := call(t, ts, "PUT", "/api/policy", map[string]any{"rules": []map[string]any{{"intent": "refund", "auto": true, "daily_cap": 5}}}, tok); code != 400 {
		t.Fatalf("auto refund should be refused, got %d", code)
	}
	if code, b := call(t, ts, "PUT", "/api/policy", map[string]any{"rules": []map[string]any{{"intent": "info_resi", "label": "Info resi", "auto": true, "daily_cap": 2}}}, tok); code != 200 {
		t.Fatalf("put policy: %d %s", code, b)
	}
	if code, _ := call(t, ts, "PUT", "/api/policy", map[string]any{"rules": []map[string]any{}}, phone); code != 403 {
		t.Fatalf("approver must not change the policy, got %d", code)
	}
	use := func() map[string]any {
		_, m := call2("POST", "/api/policy/use", map[string]any{"intent": "info_resi"}, tok)
		return m
	}
	if m := use(); m["auto"] != true || m["left"] != float64(1) {
		t.Fatalf("first use: %v", m)
	}
	if m := use(); m["auto"] != true {
		t.Fatalf("second use: %v", m)
	}
	if m := use(); m["auto"] != false {
		t.Fatalf("cap reached should ask: %v", m)
	}
	if _, m := call2("POST", "/api/policy/use", map[string]any{"intent": "refund"}, tok); m["auto"] != false {
		t.Fatalf("money should ask: %v", m)
	}
	if code, _ := call(t, ts, "GET", "/api/policy", nil, phone); code != 200 {
		t.Fatal("a device may read the policy")
	}
}
