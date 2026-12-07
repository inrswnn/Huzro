package adapter

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"
)

// When the server becomes unreachable during a movement, the adapter halts the body on its own.
func TestLocalWatchdog(t *testing.T) {
	var down atomic.Bool
	served := false
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if down.Load() {
			w.WriteHeader(503)
			return
		}
		if r.URL.Path == "/api/embodiment/next" && !served {
			served = true
			tgt := [3]float64{10, 0, 0} // far away: the movement is still running when the server goes down
			_ = json.NewEncoder(w).Encode(Command{ID: 1, Action: "move_base", Target: &tgt, Speed: 0.25, WatchdogMs: 250})
			return
		}
		if r.URL.Path == "/api/embodiment/next" {
			w.WriteHeader(204)
			return
		}
		w.WriteHeader(200)
	}))
	defer ts.Close()
	body := &SimBody{MaxSpeed: 0.25}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go Run(ctx, Client{Base: ts.URL, Token: "t", Key: "k"}, body, 50*time.Millisecond, func() float64 { return 0.9 }, nil)
	time.Sleep(300 * time.Millisecond)
	down.Store(true)
	time.Sleep(500 * time.Millisecond)
	body.mu.Lock()
	halts, x := body.Halts, body.Pos[0]
	body.mu.Unlock()
	if halts == 0 {
		t.Fatal("body not halted after losing the server")
	}
	time.Sleep(300 * time.Millisecond)
	body.mu.Lock()
	moved := body.Pos[0] - x
	body.mu.Unlock()
	if moved > 1e-9 {
		t.Fatalf("body kept moving after the halt: %.3f m", moved)
	}
	// travel after the server went down is bounded by speed x (watchdog + one period)
	if x > 0.25*(0.3+0.25+0.05)+0.01 {
		t.Fatalf("travelled %.3f m, more than the watchdog allows", x)
	}
}
