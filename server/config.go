package main

import (
	"encoding/hex"
	"errors"
	"os"
	"strconv"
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
	// Artificial embodiment (embodiment_api.go)
	EmbodimentOpenChannels bool     // development only: accept the source channel a request declares, without a channel key
	EmbodimentRetention    float64  // days of audit log kept; 0 = keep everything
	WaitlistOrigins        []string // extra browser origins allowed to post the waitlist (huzro.com and *.huzro.com always are)
	ChatURL                string   // OpenAI-compatible endpoint for chatting with residents (CHAT_URL)
	ChatKey                string   // its API key (CHAT_KEY); resident chat is off without it
	ChatModel              string   // model for resident chat (CHAT_MODEL)
	ChatDaily              int      // messages per visitor per day (CHAT_DAILY)
	ChatGlobalDaily        int      // messages per day for the whole site (CHAT_GLOBAL_DAILY)
	WorldDialogue          bool     // write residents' conversations with the chat model (WORLD_DIALOGUE)
	DialoguePerHour        int      // conversations written per hour (DIALOGUE_PER_HOUR)
	OllamaURL              string
	DefaultModel           string
	VisionModel            string
	EmbedModel             string
	UpstreamURL            string
	UpstreamKey            string
	UpstreamModel          string
	WorldTickMin           float64 // minutes between world ticks (0 = world off)
	WorldAI                bool    // let the AI brain add dialogue to some meetings
	OwnerName              string
	PublicWorld            bool // read-only public view of the Digital World (residents only, never the owner)
	MemberAI               bool // let buyers use the server's AI brain (spends the owner's AI quota)
	// TrustProxyHeader names a header carrying the client address set by a trusted reverse proxy
	// (e.g. CF-Connecting-IP behind Cloudflare). Empty: use the connection address. Never trust it otherwise,
	// because any client can send the header.
	TrustProxyHeader string
	DataKey          []byte // 32-byte key for encrypting memory exports at rest (DATA_KEY, 64 hex characters)
	AccountQuotaMB   int    // storage per buyer account (memory exports + knowledge base)
	MemberAIDaily    int    // AI gateway requests per buyer per day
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
	c.EmbodimentOpenChannels = strings.EqualFold(env([]string{"EMBODIMENT_OPEN_CHANNELS"}, "off"), "on")
	c.EmbodimentRetention, _ = num(env([]string{"EMBODIMENT_RETENTION_DAYS"}, "365"))
	for _, o := range strings.Split(env([]string{"WAITLIST_ORIGINS"}, ""), ",") {
		if o = strings.TrimSpace(o); o != "" {
			c.WaitlistOrigins = append(c.WaitlistOrigins, o)
		}
	}
	def := "off"
	if c.UpstreamURL != "" {
		def = "upstream"
	}
	c.BrainMode = strings.ToLower(env([]string{"BRAIN_MODE"}, def))
	c.TrustProxyHeader = env([]string{"TRUST_PROXY_HEADER"}, "")
	if k, err := hex.DecodeString(env([]string{"DATA_KEY"}, "")); err == nil && len(k) == 32 {
		c.DataKey = k
	}
	c.AccountQuotaMB = envInt("ACCOUNT_QUOTA_MB", 512)
	c.ChatURL = strings.TrimRight(env([]string{"CHAT_URL"}, "https://router.classai.id/v1"), "/")
	c.ChatKey = env([]string{"CHAT_KEY"}, "")
	c.ChatModel = env([]string{"CHAT_MODEL"}, "minimax-m2.7")
	c.ChatDaily = envInt("CHAT_DAILY", 5)
	c.ChatGlobalDaily = envInt("CHAT_GLOBAL_DAILY", 2000)
	c.WorldDialogue = !strings.EqualFold(env([]string{"WORLD_DIALOGUE"}, "on"), "off")
	c.DialoguePerHour = envInt("DIALOGUE_PER_HOUR", 12)
	c.MemberAIDaily = envInt("MEMBER_AI_DAILY", 200)
	return c
}

// Validate refuses to start with a weak token, so the server is never open to everyone.
func (c Config) Validate() error {
	if err := checkToken(c.Token); err != nil {
		return err
	}
	switch c.BrainMode {
	case "off", "ollama", "upstream":
	default:
		return errors.New("BRAIN_MODE must be off, ollama or upstream")
	}
	return nil
}

// checkToken refuses owner tokens that are short, guessable or unusable in a WebSocket subprotocol.
func checkToken(t string) error {
	if len(t) < 32 {
		return errors.New("HUZRO_TOKEN must be at least 32 characters (generate one with: openssl rand -hex 24)")
	}
	distinct := map[rune]bool{}
	for _, r := range t {
		ok := r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || strings.ContainsRune("-._~", r)
		if !ok {
			return errors.New("HUZRO_TOKEN may contain only letters, digits and - . _ ~")
		}
		distinct[r] = true
	}
	if len(distinct) < 10 {
		return errors.New("HUZRO_TOKEN is too repetitive; generate one with: openssl rand -hex 24")
	}
	return nil
}

func envInt(name string, def int) int {
	if v, err := strconv.Atoi(strings.TrimSpace(os.Getenv(name))); err == nil && v >= 0 {
		return v
	}
	return def
}
