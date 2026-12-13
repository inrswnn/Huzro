package main

import (
	"net/http"
	"strings"
	"time"
)

// accountRoutes: who am I, invite redemption, and the owner's buyer list.
func (s *Server) accountRoutes(m *http.ServeMux, a, o func(http.HandlerFunc) http.HandlerFunc) {
	m.HandleFunc("GET /api/me", a(func(w http.ResponseWriter, r *http.Request) {
		ac := acctOf(r)
		name := ac.Name
		if row := s.db.One(`SELECT name FROM accounts WHERE id=?`, ac.ID); row != nil && str(row["name"]) != "" {
			name = str(row["name"])
		}
		out := map[string]any{"id": ac.ID, "name": name, "role": ac.Role, "owner": ac.Owner(), "telegram_bot": s.tg != nil}
		s.addAccountFields(ac.ID, out)
		writeJSON(w, 200, out)
	}))

	// A buyer turns an invite code into their own token. The token is shown once.
	m.HandleFunc("POST /api/join", func(w http.ResponseWriter, r *http.Request) {
		if !guard.allow("join:"+s.clientIP(r), 10, time.Hour) {
			fail(w, 429, "too many attempts, try again later")
			return
		}
		var b struct{ Code string }
		if readJSON(r, 1<<12, &b) != nil || strings.TrimSpace(b.Code) == "" {
			fail(w, 400, "invite code is empty")
			return
		}
		ac, tok, err := s.RedeemInvite(b.Code)
		if err != nil {
			time.Sleep(300 * time.Millisecond)
			fail(w, 400, err.Error())
			return
		}
		writeJSON(w, 200, map[string]any{"token": tok, "name": ac.Name, "account": ac.ID,
			"note": "Save this token now. It is shown only once. Put it in the Huzro app: Settings → Huzro Digital Home."})
	})

	// Owner: buyers (no tokens, no private data), invites, suspend or reactivate.
	m.HandleFunc("GET /api/admin/accounts", o(func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, s.AccountList())
	}))
	m.HandleFunc("POST /api/admin/invites", o(func(w http.ResponseWriter, r *http.Request) {
		var b struct {
			Name string `json:"name"`
			Days int    `json:"days"`
		}
		if readJSON(r, 1<<12, &b) != nil {
			fail(w, 400, "bad body")
			return
		}
		id, code, err := s.CreateInvite(b.Name)
		if err != nil {
			fail(w, 400, err.Error())
			return
		}
		if onInvite != nil {
			onInvite(s, id, b.Days)
		}
		writeJSON(w, 200, map[string]any{"account": id, "code": code, "valid_days": 7})
	}))
	m.HandleFunc("POST /api/admin/accounts/{id}/status", o(func(w http.ResponseWriter, r *http.Request) {
		id, _ := pathID(r, "id")
		var b struct{ Status string }
		_ = readJSON(r, 1<<12, &b)
		if b.Status != "active" && b.Status != "suspended" {
			fail(w, 400, "status must be active or suspended")
			return
		}
		if !s.setStatus(id, b.Status) {
			fail(w, 404, "no such buyer")
			return
		}
		writeJSON(w, 200, map[string]any{"id": id, "status": b.Status})
	}))
}
