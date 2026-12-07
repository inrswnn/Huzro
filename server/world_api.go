package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"time"
)

// worldRoutes exposes the Digital World. Managing it needs the owner token; support is recorded only
// when the owner confirms it here, so the server never moves money by itself. Buyers get the public view.
func (s *Server) worldRoutes(m *http.ServeMux, a, o func(http.HandlerFunc) http.HandlerFunc) {
	need := func(h http.HandlerFunc) http.HandlerFunc {
		return o(func(w http.ResponseWriter, r *http.Request) {
			if s.world == nil {
				fail(w, 503, "the Digital World is off (WORLD_TICK_MIN=0)")
				return
			}
			h(w, r)
		})
	}
	m.HandleFunc("GET /api/public/world", func(w http.ResponseWriter, r *http.Request) {
		if s.world == nil || !s.cfg.PublicWorld {
			fail(w, 404, "not available")
			return
		}
		w.Header().Set("access-control-allow-origin", "*")
		w.Header().Set("cache-control", "public, max-age=30")
		writeJSON(w, 200, s.world.PublicView())
	})
	m.HandleFunc("GET /api/public/world/live", func(w http.ResponseWriter, r *http.Request) {
		if s.world == nil || !s.cfg.PublicWorld {
			fail(w, 404, "not available")
			return
		}
		w.Header().Set("access-control-allow-origin", "*")
		w.Header().Set("cache-control", "public, max-age=15")
		writeJSON(w, 200, s.world.PublicLive(int64(intParam(r, "after", 0, 1<<62))))
	})
	m.HandleFunc("GET /api/world", a(func(w http.ResponseWriter, r *http.Request) {
		if s.world == nil {
			fail(w, 503, "the Digital World is off (WORLD_TICK_MIN=0)")
			return
		}
		if !acctOf(r).Owner() {
			writeJSON(w, 200, s.world.PublicView()) // buyers see the same view as the public page
			return
		}
		writeJSON(w, 200, s.world.Summary(intParam(r, "events", 50, 500)))
	}))
	m.HandleFunc("GET /api/world/entities/{id}", need(func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(r, "id")
		if e := s.world.Entity(id); ok && e != nil {
			writeJSON(w, 200, e)
			return
		}
		fail(w, 404, "no such representation")
	}))
	m.HandleFunc("GET /api/world/events", need(func(w http.ResponseWriter, r *http.Request) {
		after := intParam(r, "after", 0, 1<<62)
		rows, _ := s.db.Query(`SELECT id,at,tick,kind,entity_id,other_id,location_id,text FROM w_events WHERE id>? ORDER BY id DESC LIMIT ?`, after, intParam(r, "limit", 100, 1000))
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("GET /api/world/ledger", need(func(w http.ResponseWriter, r *http.Request) {
		q := `SELECT l.*, e.name FROM w_ledger l LEFT JOIN w_entities e ON e.id=l.entity_id`
		args := []any{}
		if id := r.URL.Query().Get("entity"); id != "" {
			q += ` WHERE l.entity_id=?`
			args = append(args, id)
		}
		q += ` ORDER BY l.id DESC LIMIT ?`
		args = append(args, intParam(r, "limit", 100, 1000))
		rows, _ := s.db.Query(q, args...)
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("POST /api/world/tick", need(func(w http.ResponseWriter, r *http.Request) {
		n := intParam(r, "n", 1, 1000)
		msg := ""
		for i := 0; i < n; i++ {
			msg = s.world.Tick()
		}
		writeJSON(w, 200, map[string]any{"ok": true, "result": msg})
	}))
	m.HandleFunc("POST /api/world/entities", need(func(w http.ResponseWriter, r *http.Request) {
		var b struct {
			Name, Bio, Profession, Location string
			Grant                           float64
		}
		if err := readJSONStrict(r, &b); err != nil {
			fail(w, 400, "bad JSON")
			return
		}
		id, err := s.world.AddResident(b.Name, b.Bio, b.Profession, b.Location, b.Grant)
		if err != nil {
			fail(w, 400, err.Error())
			return
		}
		writeJSON(w, 200, map[string]any{"ok": true, "id": id})
	}))
	m.HandleFunc("POST /api/world/entities/{id}/support", need(func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(r, "id")
		var in SupportInput
		if err := readJSONStrict(r, &in); !ok || err != nil {
			fail(w, 400, "bad request")
			return
		}
		v, err := s.world.Support(id, in)
		if err != nil {
			fail(w, 400, err.Error())
			return
		}
		writeJSON(w, 200, map[string]any{"ok": true, "stable_value": round2(v), "support_does_not_mean_ownership": true})
	}))
	m.HandleFunc("GET /api/world/partners", need(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT id,name,role,status,url,notes,created_at FROM w_partners ORDER BY id`)
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("POST /api/world/partners", need(func(w http.ResponseWriter, r *http.Request) {
		var b struct{ Name, Role, Status, URL, Notes string }
		if err := readJSONStrict(r, &b); err != nil {
			fail(w, 400, "bad JSON")
			return
		}
		if err := s.world.AddPartner(b.Name, b.Role, strings.ToLower(b.Status), b.URL, b.Notes); err != nil {
			fail(w, 400, err.Error())
			return
		}
		writeJSON(w, 200, map[string]any{"ok": true})
	}))
}

// readJSONStrict decodes a small JSON body into a typed struct.
func readJSONStrict(r *http.Request, v any) error {
	return readJSON(r, 1<<20, v)
}

// complete asks the AI brain for one short reply (used for optional world narration).
func (s *Server) complete(prompt string) string {
	var url, key, model string
	switch {
	case s.cfg.BrainMode == "ollama":
		url, model = strings.TrimRight(s.cfg.OllamaURL, "/")+"/v1/chat/completions", s.cfg.DefaultModel
	case s.cfg.BrainMode == "upstream" && s.cfg.UpstreamURL != "":
		url, key, model = s.cfg.UpstreamURL+"/chat/completions", s.cfg.UpstreamKey, s.cfg.UpstreamModel
	default:
		return ""
	}
	out := postJSON(s.httpc, url, key, map[string]any{"model": model, "max_tokens": 80, "temperature": 0.9,
		"messages": []any{map[string]any{"role": "user", "content": prompt}}}, 60*time.Second)
	ch, _ := out["choices"].([]any)
	if len(ch) == 0 {
		return ""
	}
	c, _ := ch[0].(map[string]any)
	msg, _ := c["message"].(map[string]any)
	return str(msg["content"])
}

func postJSON(c *http.Client, url, key string, body any, timeout time.Duration) map[string]any {
	b, _ := json.Marshal(body)
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, "POST", url, bytes.NewReader(b))
	if err != nil {
		return nil
	}
	req.Header.Set("content-type", "application/json")
	if key != "" {
		req.Header.Set("authorization", "Bearer "+key)
	}
	resp, err := c.Do(req)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	var out map[string]any
	_ = json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&out)
	return out
}
