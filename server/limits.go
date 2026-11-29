package main

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"errors"
	"strconv"
	"strings"
	"time"
)

const maxKBDocs = 200 // knowledge-base documents per buyer account

// quotaBytes is the storage a buyer may use (memory exports + knowledge base). The owner is not limited.
func (s *Server) quotaBytes() int64 {
	mb := s.cfg.AccountQuotaMB
	if mb <= 0 {
		mb = 512
	}
	return int64(mb) << 20
}

// usedBytes is the storage an account uses now.
func (s *Server) usedBytes(acct int64) int64 {
	var total int64
	if r := s.db.One(`SELECT COALESCE(SUM(bytes),0) n FROM memory_snapshots WHERE account_id=?`, acct); r != nil {
		n, _ := num(r["n"])
		total += int64(n)
	}
	if r := s.db.One(`SELECT COALESCE(SUM(chars),0) n FROM kb_docs WHERE account_id=?`, acct); r != nil {
		n, _ := num(r["n"])
		total += int64(n)
	}
	return total
}

// overQuota reports whether adding n bytes would exceed a buyer's storage quota.
func (s *Server) overQuota(acct int64, n int) bool {
	return acct != ownerID && s.usedBytes(acct)+int64(n) > s.quotaBytes()
}

// memberAIAllowed counts a buyer's AI gateway requests and refuses them beyond the daily limit.
func (s *Server) memberAIAllowed(acct int64) bool {
	if acct == ownerID {
		return true
	}
	n := s.cfg.MemberAIDaily
	if n <= 0 {
		n = 200
	}
	return guard.allow("ai:"+strconv.FormatInt(acct, 10), n, 24*time.Hour)
}

// Memory exports are encrypted at rest with AES-256-GCM when DATA_KEY is set. Stored form: "enc1:" + base64(nonce|ciphertext).
const encPrefix = "enc1:"

func (s *Server) sealMemory(plain []byte) ([]byte, error) {
	if len(s.cfg.DataKey) != 32 {
		return plain, nil
	}
	block, err := aes.NewCipher(s.cfg.DataKey)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	nonce := make([]byte, gcm.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	out := gcm.Seal(nonce, nonce, plain, []byte("huzro-memory"))
	return []byte(encPrefix + base64.StdEncoding.EncodeToString(out)), nil
}

func (s *Server) openMemory(stored string) (string, error) {
	if !strings.HasPrefix(stored, encPrefix) {
		return stored, nil // stored before encryption was enabled
	}
	if len(s.cfg.DataKey) != 32 {
		return "", errors.New("memory is encrypted but DATA_KEY is not set")
	}
	raw, err := base64.StdEncoding.DecodeString(strings.TrimPrefix(stored, encPrefix))
	if err != nil {
		return "", err
	}
	block, err := aes.NewCipher(s.cfg.DataKey)
	if err != nil {
		return "", err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return "", err
	}
	if len(raw) < gcm.NonceSize() {
		return "", errors.New("memory record is damaged")
	}
	plain, err := gcm.Open(nil, raw[:gcm.NonceSize()], raw[gcm.NonceSize():], []byte("huzro-memory"))
	return string(plain), err
}
