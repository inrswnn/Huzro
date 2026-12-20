package main

import (
	"net/http"
)

// Extension points. The open server runs without them. A build may add more files to this package
// (for example a chat bot or paid-account terms) and fill these in from an init function.

// Messenger is a chat bot that tells the owner and buyers what happens, if a build adds one.
type Messenger interface {
	Send(text string, markup map[string]any) int64
	SendTo(chat, text string, markup map[string]any) int64
	Run(stop <-chan struct{})
}

var (
	// newMessenger returns the build's messenger, or nil when none is configured. It runs after the world starts.
	newMessenger func(s *Server) Messenger
	// extraRoutes adds a build's own API routes (a wraps account auth, o wraps owner-only auth).
	extraRoutes []func(s *Server, m *http.ServeMux, a, o func(http.HandlerFunc) http.HandlerFunc)
	// accountAllowed can refuse a buyer's token (for example when their access has ended). Default: allowed.
	accountAllowed = func(s *Server, acct int64) bool { return true }
	// accountFields adds a build's fields to /api/me and to the owner's buyer list.
	accountFields []func(s *Server, acct int64, out map[string]any)
	// onInvite lets a build attach terms to a new buyer account (days is what the owner entered, 0 if none).
	onInvite func(s *Server, acct int64, days int)
	// onStart runs once at start-up, after the database is open.
	onStart []func(s *Server)
	// onPauseAll runs when an account pauses or resumes all its work (POST /api/pause-all).
	onPauseAll []func(s *Server, acct int64, paused bool)
)

func (s *Server) addAccountFields(acct int64, out map[string]any) {
	for _, f := range accountFields {
		f(s, acct, out)
	}
}

func orDash(s string) string {
	if s == "" {
		return "-"
	}
	return s
}
