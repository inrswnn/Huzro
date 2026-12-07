// Huzro server: phone hub, Telegram bot, schedules and task queue, CS knowledge base,
// memory storage, dashboard and an OpenAI-compatible AI gateway. One small binary, SQLite storage.
package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"
	_ "time/tzdata" // time zones work even on minimal systems
)

func main() {
	showVersion := flag.Bool("version", false, "print version and exit")
	flag.Parse()
	if *showVersion {
		fmt.Println("huzro-server", Version)
		return
	}
	cfg := LoadConfig()
	if err := cfg.Validate(); err != nil {
		log.Fatal(err)
	}
	loc, err := time.LoadLocation(cfg.TZ)
	if err != nil {
		log.Fatalf("bad TZ %q: %v", cfg.TZ, err)
	}
	db, err := OpenStore(cfg.DataDir)
	if err != nil {
		log.Fatalf("database: %v", err)
	}
	defer db.Close()

	hub := NewHub(db)
	httpc := &http.Client{Timeout: 16 * time.Minute}
	srv := &Server{cfg: cfg, db: db, hub: hub, loc: loc, httpc: httpc, kb: &KB{db: db, cfg: cfg, httpc: httpc}}
	stop := make(chan struct{})
	srv.syncOwnerChat()
	if cfg.TelegramToken != "" {
		srv.tg = NewTelegram(srv)
	}
	go runScheduler(db, hub, cfg, loc, stop)
	go srv.bodies().Run(stop)
	if cfg.WorldTickMin > 0 {
		srv.world = NewWorld(db, time.Duration(cfg.WorldTickMin*float64(time.Minute)), uint64(time.Now().UnixNano()))
		if cfg.WorldAI && cfg.BrainMode != "off" {
			srv.world.Narrate = srv.complete
		}
		if err := srv.world.Seed(cfg.OwnerName); err != nil {
			log.Fatalf("world: %v", err)
		}
		go srv.world.Run(stop)
		go srv.runDialogues(stop)
	}
	if srv.tg != nil {
		srv.tg.world = srv.world
		go srv.tg.Run(stop)
		if code := srv.ownerClaimCode(); code != "" {
			log.Printf("telegram: no owner chat yet; send \"/start %s\" to the bot to become its owner", code)
		}
	}

	hs := &http.Server{Addr: cfg.Addr, Handler: srv.Routes(), ReadHeaderTimeout: 15 * time.Second}
	go func() {
		log.Printf("huzro-server %s listening on %s (brain: %s, telegram: %v)", Version, cfg.Addr, cfg.BrainMode, srv.tg != nil)
		if err := hs.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatal(err)
		}
	}()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	close(stop)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = hs.Shutdown(ctx)
	log.Print("stopped")
}
