package main

import (
	"errors"
	"os"
	"strings"
)

// Config holds every setting. All values come from environment variables
// (see .env.example); nothing secret is written in the code.
type Config struct {
	Token         string
	DataDir       string
	Addr          string
	TZ            string
	TelegramToken string
	TelegramChat  string
	DefaultDevice string
	BrainMode     string // off | ollama | upstream
	OllamaURL     string
	DefaultModel  string
	VisionModel   string
	EmbedModel    string
	UpstreamURL   string
	UpstreamKey   string
	UpstreamModel string
	WorldTickMin  float64 // minutes between world ticks (0 = world off)
	WorldAI       bool    // let the AI brain add dialogue to some meetings
	OwnerName     string
	PublicWorld   bool // read-only public view of the Digital World (residents only, never the owner)
	MemberAI      bool // let buyers use the server's AI brain (spends the owner's AI quota)
}

func env(keys []string, def string) string {
	for _, k := range keys {
		if v := strings.TrimSpace(os.Getenv(k)); v != "" {
			return v
		}
	}
	return def
}

// LoadConfig reads the environment. HUZRO_* names are preferred; the old
// NUCK_* names still work so existing phones keep connecting.
func LoadConfig() Config {
	c := Config{
		Token:         env([]string{"HUZRO_TOKEN", "NUCK_TOKEN"}, ""),
		DataDir:       env([]string{"HUZRO_DATA", "NUCK_DATA"}, "./data"),
		Addr:          env([]string{"HUZRO_ADDR"}, "127.0.0.1:8787"),
		TZ:            env([]string{"TZ"}, "Asia/Jakarta"),
		TelegramToken: env([]string{"TELEGRAM_TOKEN"}, ""),
		TelegramChat:  env([]string{"TELEGRAM_CHAT_ID"}, ""),
		DefaultDevice: env([]string{"DEFAULT_DEVICE"}, ""),
		OllamaURL:     env([]string{"OLLAMA_URL"}, "http://127.0.0.1:11434"),
		DefaultModel:  env([]string{"DEFAULT_MODEL"}, "qwen2.5:3b"),
		VisionModel:   env([]string{"VISION_MODEL"}, "qwen2.5vl:3b"),
		EmbedModel:    env([]string{"EMBED_MODEL"}, ""),
		UpstreamURL:   strings.TrimRight(env([]string{"UPSTREAM_URL"}, ""), "/"),
		UpstreamKey:   env([]string{"UPSTREAM_KEY"}, ""),
		UpstreamModel: env([]string{"UPSTREAM_MODEL"}, ""),
		OwnerName:     env([]string{"OWNER_NAME"}, ""),
	}
	c.WorldTickMin, _ = num(env([]string{"WORLD_TICK_MIN"}, "10"))
	c.WorldAI = strings.EqualFold(env([]string{"WORLD_AI"}, "off"), "on")
	c.PublicWorld = !strings.EqualFold(env([]string{"PUBLIC_WORLD"}, "on"), "off")
	c.MemberAI = strings.EqualFold(env([]string{"MEMBER_AI"}, "off"), "on")
	def := "off"
	if c.UpstreamURL != "" {
		def = "upstream"
	}
	c.BrainMode = strings.ToLower(env([]string{"BRAIN_MODE"}, def))
	return c
}

// Validate refuses to start with a weak token, so the server is never open to everyone.
func (c Config) Validate() error {
	if len(c.Token) < 16 {
		return errors.New("HUZRO_TOKEN must be set and at least 16 characters (see .env.example)")
	}
	switch c.BrainMode {
	case "off", "ollama", "upstream":
	default:
		return errors.New("BRAIN_MODE must be off, ollama or upstream")
	}
	return nil
}
