package main

// Proof from a paired phone, on top of its token (roadmap Stage 6). An approver phone registers, when it claims a
// pairing, either a public key from its hardware keystore or a PIN. Every approver write except pausing must then
// carry a signature by that key, or the PIN, so a copied token alone cannot approve or reply:
//
//	X-Huzro-Ts:  unix seconds (within 2 minutes of the server's clock)
//	X-Huzro-Sig: base64 ASN.1 ECDSA P-256 signature (SHA-256) over
//	             "huzro-v1\n" + METHOD + "\n" + PATH + "\n" + TS + "\n" + hex(sha256(body))
//	X-Huzro-Pin: the PIN, for a phone without a hardware key (5 wrong PINs lock the phone for 15 minutes,
//	             15 in a row remove it)
//
// A signature is accepted once (replays within its 2 minutes are refused).

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"io"
	"log"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	proofSkew      = 2 * time.Minute
	pinLockAfter   = 5
	pinRevokeAfter = 15
	pinLockFor     = 15 * time.Minute
)

// proofFree are approver writes that need no proof: stopping work must always be one tap away.
var proofFree = map[string]bool{
	"POST /api/pause-all":                 true,
	"POST /api/whatsapp/pause":            true,
	"POST /api/channels/{line}/pause":     true,
	"POST /api/broadcasts/{id}/stop":      true,
	"POST /api/browser-tasks/{id}/cancel": true,
}

var pinRe = regexp.MustCompile(`^[0-9]{4,8}$`)

// parseDeviceKey reads a base64 SubjectPublicKeyInfo (what Android Keystore exports) holding an ECDSA P-256 key.
func parseDeviceKey(b64 string) (*ecdsa.PublicKey, bool) {
	der, err := base64.StdEncoding.DecodeString(strings.TrimSpace(b64))
	if err != nil || len(der) > 512 {
		return nil, false
	}
	k, err := x509.ParsePKIXPublicKey(der)
	if err != nil {
		return nil, false
	}
	ek, ok := k.(*ecdsa.PublicKey)
	if !ok || ek.Curve != elliptic.P256() {
		return nil, false
	}
	return ek, true
}

func pinHash(salt, pin string) string {
	h := sha256.New()
	// many rounds make guessing from a stolen database slow; the online limit is the lock below
	sum := []byte(salt + ":" + pin)
	for i := 0; i < 100000; i++ {
		h.Reset()
		h.Write(sum)
		h.Write([]byte(pin))
		sum = h.Sum(nil)
	}
	return hex.EncodeToString(sum)
}

func proofMessage(method, path, ts string, body []byte) []byte {
	sum := sha256.Sum256(body)
	return []byte("huzro-v1\n" + method + "\n" + path + "\n" + ts + "\n" + hex.EncodeToString(sum[:]))
}

type sigCache struct {
	mu sync.Mutex
	m  map[string]time.Time
}

var usedSigs = &sigCache{m: map[string]time.Time{}}

// first reports whether this signature is seen for the first time (and remembers it).
func (c *sigCache) first(key string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	now := time.Now()
	for k, t := range c.m {
		if now.Sub(t) > 2*proofSkew {
			delete(c.m, k)
		}
	}
	if _, seen := c.m[key]; seen {
		return false
	}
	c.m[key] = now
	return true
}

// deviceProof checks the proof on an approver write. It writes the refusal itself and returns false when the
// request may not go on; on success the body is put back for the handler.
func (s *Server) deviceProof(w http.ResponseWriter, r *http.Request, acct Account) bool {
	if acct.Scope != ScopeApprover || r.Method == http.MethodGet || r.Method == http.MethodHead || proofFree[r.Pattern] {
		return true
	}
	row := s.db.One(`SELECT key_pub,pin_hash,pin_salt,pin_fail,pin_lock FROM sessions WHERE id=?`, acct.Session)
	if row == nil {
		fail(w, 401, "device not found")
		return false
	}
	body, err := io.ReadAll(io.LimitReader(r.Body, 8<<20))
	if err != nil {
		fail(w, 400, "bad body")
		return false
	}
	r.Body = io.NopCloser(bytes.NewReader(body))
	if key := str(row["key_pub"]); key != "" {
		pub, ok := parseDeviceKey(key)
		ts := r.Header.Get("X-Huzro-Ts")
		sec, err := strconv.ParseInt(ts, 10, 64)
		if !ok || err != nil {
			fail(w, 401, "signature required")
			return false
		}
		if d := time.Since(time.Unix(sec, 0)); d > proofSkew || d < -proofSkew {
			fail(w, 401, "the phone's clock is off; set it to automatic time")
			return false
		}
		sig, err := base64.StdEncoding.DecodeString(r.Header.Get("X-Huzro-Sig"))
		if err != nil || len(sig) == 0 {
			fail(w, 401, "signature required")
			return false
		}
		h := sha256.Sum256(proofMessage(r.Method, r.URL.Path, ts, body))
		if !ecdsa.VerifyASN1(pub, h[:], sig) {
			fail(w, 401, "the signature does not match this phone")
			return false
		}
		if !usedSigs.first(acct.Session + ":" + base64.StdEncoding.EncodeToString(sig)) {
			fail(w, 409, "this request was already sent")
			return false
		}
		return true
	}
	if salt := str(row["pin_salt"]); salt != "" {
		if lock, _ := num(row["pin_lock"]); lock > now() {
			fail(w, 429, "too many wrong PINs; wait 15 minutes")
			return false
		}
		pin := r.Header.Get("X-Huzro-Pin")
		if pinRe.MatchString(pin) && subtle.ConstantTimeCompare([]byte(pinHash(salt, pin)), []byte(str(row["pin_hash"]))) == 1 {
			_, _ = s.db.Exec(`UPDATE sessions SET pin_fail=0 WHERE id=?`, acct.Session)
			return true
		}
		fails, _ := num(row["pin_fail"])
		fails++
		switch {
		case int(fails) >= pinRevokeAfter:
			_, _ = s.db.Exec(`UPDATE sessions SET pin_fail=?, revoked_at=? WHERE id=?`, fails, now(), acct.Session)
			s.hub.DropSession(acct.Session)
			log.Printf("devices: session %s removed after %d wrong PINs", acct.Session, int(fails))
			fail(w, 401, "too many wrong PINs; this phone was removed, pair it again")
		case int(fails)%pinLockAfter == 0:
			_, _ = s.db.Exec(`UPDATE sessions SET pin_fail=?, pin_lock=? WHERE id=?`, fails, now()+pinLockFor.Seconds(), acct.Session)
			fail(w, 429, "too many wrong PINs; wait 15 minutes")
		default:
			_, _ = s.db.Exec(`UPDATE sessions SET pin_fail=? WHERE id=?`, fails, acct.Session)
			fail(w, 401, "wrong PIN")
		}
		return false
	}
	fail(w, 403, "this phone has no PIN or device key; pair it again")
	return false
}
