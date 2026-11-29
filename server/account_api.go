package main

import (
	"net/http"
	"strings"
	"time"
)

// accountRoutes: who am I, Telegram pairing, invite redemption, and the owner's buyer list.
func (s *Server) accountRoutes(m *http.ServeMux, a, o func(http.HandlerFunc) http.HandlerFunc) {
	m.HandleFunc("GET /api/me", a(func(w http.ResponseWriter, r *http.Request) {
		ac := acctOf(r)
		row := s.db.One(`SELECT name, licence_until, tg_chat FROM accounts WHERE id=?`, ac.ID)
		name, lic, linked := ac.Name, any(0), false
		if row != nil {
			if n := str(row["name"]); n != "" {
				name = n
			}
			lic = row["licence_until"]
			linked = str(row["tg_chat"]) != ""
		}
		if ac.Owner() {
			linked = s.ownerChat() != ""
		}
		writeJSON(w, 200, map[string]any{"id": ac.ID, "name": name, "role": ac.Role, "owner": ac.Owner(),
			"licence_until": lic, "telegram_linked": linked, "telegram_bot": s.tg != nil})
	}))

	// A one-time code the account sends to the Huzro bot as /link CODE (valid 10 minutes).
	m.HandleFunc("POST /api/telegram/pair", a(func(w http.ResponseWriter, r *http.Request) {
		if s.tg == nil {
			fail(w, 503, "the Telegram bot is not set up on this server")
			return
		}
		code, exp := s.NewPairCode(acctOf(r).ID)
		writeJSON(w, 200, map[string]any{"code": code, "expires": exp, "send": "/link " + code})
	}))
	m.HandleFunc("DELETE /api/telegram/link", a(func(w http.ResponseWriter, r *http.Request) {
		ac := acctOf(r)
		chat := s.chatFor(ac.ID)
		s.UnlinkTelegram(ac.ID)
		if s.tg != nil && chat != "" {
			go s.tg.SendTo(chat, "This Telegram is no longer connected to your Huzro account.", nil)
		}
		writeJSON(w, 200, map[string]any{"ok": true})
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
	// Owner: Telegram ownership. claim_code is shown only while no owner chat is set.
	m.HandleFunc("GET /api/admin/telegram", o(func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, map[string]any{"enabled": s.tg != nil, "owner_linked": s.ownerChat() != "", "claim_code": s.ownerClaimCode()})
	}))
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
		id, code, err := s.CreateInvite(b.Name, b.Days)
		if err != nil {
			fail(w, 400, err.Error())
			return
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
