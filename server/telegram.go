package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"mime/multipart"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const tgHelp = `Huzro (via server)
Send a task as a normal message.
/status · /screenshot · /stop · /pause · /resume
/record on|off · /learn · /autopilot on|off
/schedules · /logs · /world · /unlink`

const tgAdminHelp = `
Owner: /users · /invite Name [licence days] · /suspend ID · /activate ID · /waitlist · /sent ID`

const tgWelcome = `Welcome to Huzro.

This bot connects to your own Huzro account. To link this Telegram:
1. Open your Huzro dashboard (or the app) and tap "Connect Telegram".
2. Send the code here like this: /link HZ-XXXXXX

The code works once and expires in 10 minutes. You only ever control your own phone, and money or sensitive actions are always approved on the phone itself.`

// Telegram is the server-side bot. One bot serves every account: each chat is linked to one account
// and only reaches that account's phones. It forwards commands to the phones through the hub.
type Telegram struct {
	cfg      Config
	srv      *Server
	hub      *Hub
	db       *Store
	httpc    *http.Client
	offset   int64
	mu       sync.Mutex
	apprMsgs map[string][2]string // approval id -> chat, message id
	world    *World
	sendHook func(method string, form url.Values) map[string]any // tests replace the Telegram API
}

// NewTelegram creates the bot and subscribes it to phone messages.
func NewTelegram(srv *Server) *Telegram {
	t := &Telegram{cfg: srv.cfg, srv: srv, hub: srv.hub, db: srv.db, httpc: &http.Client{Timeout: 70 * time.Second}, apprMsgs: map[string][2]string{}}
	srv.hub.AddListener(t.onDevice)
	return t
}

func (t *Telegram) api(method string) string {
	return "https://api.telegram.org/bot" + t.cfg.TelegramToken + "/" + method
}

func (t *Telegram) call(method string, form url.Values) map[string]any {
	if t.sendHook != nil {
		return t.sendHook(method, form)
	}
	resp, err := t.httpc.PostForm(t.api(method), form)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	var out map[string]any
	_ = json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&out)
	return out
}

// Send messages the owner and returns the last message id.
func (t *Telegram) Send(text string, markup map[string]any) int64 {
	return t.SendTo(t.srv.ownerChat(), text, markup)
}

// SendTo messages one chat and returns the last message id.
func (t *Telegram) SendTo(chat, text string, markup map[string]any) int64 {
	if chat == "" {
		return 0
	}
	var last int64
	rs := []rune(text)
	for i := 0; i < len(rs) || i == 0; i += 4000 {
		end := i + 4000
		if end > len(rs) {
			end = len(rs)
		}
		f := url.Values{"chat_id": {chat}, "text": {string(rs[i:end])}, "disable_web_page_preview": {"true"}}
		if markup != nil {
			b, _ := json.Marshal(markup)
			f.Set("reply_markup", string(b))
		}
		if r := t.call("sendMessage", f); r != nil && r["ok"] == true {
			if res, _ := r["result"].(map[string]any); res != nil {
				id, _ := num(res["message_id"])
				last = int64(id)
			}
		}
		if len(rs) == 0 {
			break
		}
	}
	return last
}

type botCmd struct {
	Command     string `json:"command"`
	Description string `json:"description"`
}

var buyerCmds = []botCmd{
	{"start", "Help and command list"},
	{"link", "Connect this Telegram: /link HZ-XXXXXX"},
	{"status", "Your phone's status"},
	{"screenshot", "Screenshot from your phone"},
	{"stop", "Stop the current task"},
	{"pause", "Pause the agent"},
	{"resume", "Resume the agent"},
	{"record", "Activity recording on or off"},
	{"learn", "Learn from recent activity"},
	{"autopilot", "Autopilot on or off"},
	{"schedules", "Your scheduled tasks"},
	{"logs", "Your recent reports"},
	{"world", "The Digital World today"},
	{"unlink", "Disconnect this Telegram"},
}

var ownerCmds = append(append([]botCmd{}, buyerCmds...),
	botCmd{"users", "Owner: list buyers"},
	botCmd{"invite", "Owner: /invite Name [licence days]"},
	botCmd{"suspend", "Owner: /suspend ID"},
	botCmd{"activate", "Owner: /activate ID"},
	botCmd{"waitlist", "Owner: people waiting for the app"},
	botCmd{"sent", "Owner: /sent ID after sending the app"},
)

// SetCommands publishes the menu: buyer commands for everyone, plus admin commands in the owner's chat.
func (t *Telegram) SetCommands() {
	b, _ := json.Marshal(buyerCmds)
	t.call("setMyCommands", url.Values{"commands": {string(b)}})
	if chat := t.srv.ownerChat(); chat != "" {
		o, _ := json.Marshal(ownerCmds)
		var id any = chat
		if n, err := strconv.ParseInt(chat, 10, 64); err == nil {
			id = n // Telegram wants the numeric chat id here
		}
		sc, _ := json.Marshal(map[string]any{"type": "chat", "chat_id": id})
		t.call("setMyCommands", url.Values{"commands": {string(o)}, "scope": {string(sc)}})
	}
}

// Run long-polls Telegram until stop is closed.
func (t *Telegram) Run(stop <-chan struct{}) {
	go t.SetCommands()
	backoff := 2 * time.Second
	for {
		select {
		case <-stop:
			return
		default:
		}
		ctx, cancel := context.WithTimeout(context.Background(), 65*time.Second)
		req, _ := http.NewRequestWithContext(ctx, "GET", fmt.Sprintf("%s?timeout=50&offset=%d", t.api("getUpdates"), t.offset), nil)
		resp, err := t.httpc.Do(req)
		if err != nil {
			cancel()
			time.Sleep(backoff)
			backoff = min(backoff*2, 60*time.Second)
			continue
		}
		if resp.StatusCode == 409 { // another bot instance is polling
			resp.Body.Close()
			cancel()
			time.Sleep(60 * time.Second)
			continue
		}
		var out struct {
			Result []map[string]any `json:"result"`
		}
		_ = json.NewDecoder(io.LimitReader(resp.Body, 8<<20)).Decode(&out)
		resp.Body.Close()
		cancel()
		backoff = 2 * time.Second
		for _, u := range out.Result {
			id, _ := num(u["update_id"])
			t.offset = int64(id) + 1
			func() {
				defer func() {
					if r := recover(); r != nil {
						log.Printf("telegram: %v", r)
					}
				}()
				t.handle(u)
			}()
		}
	}
}

func (t *Telegram) handle(u map[string]any) {
	if cb, _ := u["callback_query"].(map[string]any); cb != nil {
		from, _ := cb["from"].(map[string]any)
		ac, ok := t.srv.accountForChat(str(from["id"]))
		if !ok {
			return
		}
		parts := strings.Split(str(cb["data"]), ":")
		note := "No longer valid"
		// only the owner's bot can answer approvals; buyers approve on their own phone
		if ac.Owner() && len(parts) == 3 && parts[0] == "ap" && t.hub.AnswerApproval(ac.ID, parts[1], parts[2] == "1") {
			note = "Approved"
			if parts[2] != "1" {
				note = "Declined"
			}
		}
		t.call("answerCallbackQuery", url.Values{"callback_query_id": {str(cb["id"])}, "text": {note}})
		return
	}
	m, _ := u["message"].(map[string]any)
	text := strings.TrimSpace(str(m["text"]))
	ch, _ := m["chat"].(map[string]any)
	chat := str(ch["id"])
	if text == "" || chat == "" {
		return
	}
	// private chats only: a bot added to a group must not act for a whole group
	if typ := str(ch["type"]); typ != "" && typ != "private" {
		return
	}
	cmd, arg := splitCmd(text)
	// A server without an owner chat is claimed with "/start <claim code>". The one-time code is printed in the
	// server log at start-up and shown to the owner at GET /api/admin/telegram. A bare /start never makes anyone
	// the owner (before 1.3.0 it did, so the first stranger to message the bot could claim it).
	if t.srv.ownerChat() == "" && (cmd == "/start" || cmd == "/claim") && arg != "" {
		if !guard.allow("claim:"+chat, 5, 10*time.Minute) {
			t.SendTo(chat, "Too many attempts. Try again in 10 minutes.", nil)
			return
		}
		if t.srv.claimOwnerChat(chat, arg) {
			t.SendTo(chat, "You are now the owner of this bot.", nil)
			go t.SetCommands()
			return
		}
		t.SendTo(chat, "That claim code is not valid.", nil)
		return
	}
	if cmd == "/link" {
		t.link(chat, arg)
		return
	}
	ac, ok := t.srv.accountForChat(chat)
	if !ok {
		t.SendTo(chat, tgWelcome, nil)
		return
	}
	t.command(ac, chat, text)
}

func splitCmd(text string) (string, string) {
	cmd, arg := text, ""
	if i := strings.IndexByte(text, ' '); i >= 0 {
		cmd, arg = text[:i], strings.TrimSpace(text[i+1:])
	}
	return strings.ToLower(strings.SplitN(cmd, "@", 2)[0]), arg
}

// link binds this chat to the account that made the pairing code.
func (t *Telegram) link(chat, code string) {
	if code == "" {
		t.SendTo(chat, "Send the code from your Huzro dashboard like this: /link HZ-XXXXXX", nil)
		return
	}
	if !guard.allow("link:"+chat, 5, 10*time.Minute) {
		t.SendTo(chat, "Too many tries. Wait 10 minutes and make a new code.", nil)
		return
	}
	ac, err := t.srv.LinkTelegram(code, chat)
	if err != nil {
		t.SendTo(chat, "That code did not work ("+err.Error()+"). Make a new one in your Huzro dashboard.", nil)
		return
	}
	t.SendTo(chat, fmt.Sprintf("Connected to the Huzro account \"%s\". You can now control your own phone from here.\n\n%s", ac.Name, tgHelp), nil)
	t.hub.Broadcast(ac.ID, map[string]any{"type": "telegram_linked", "at": now()})
	if !ac.Owner() {
		t.Send(fmt.Sprintf("Buyer #%d (%s) connected Telegram.", ac.ID, ac.Name), nil)
	}
}

func (t *Telegram) command(ac Account, chat, text string) {
	cmd, arg := splitCmd(text)
	pref := ""
	if ac.Owner() {
		pref = t.cfg.DefaultDevice
	}
	dev := t.hub.Pick(ac.ID, pref) // device key inside this account only
	say := func(s string) { t.SendTo(chat, s, nil) }
	switch cmd {
	case "/start", "/help":
		on := strings.Join(t.hub.Online(ac.ID), ", ")
		if on == "" {
			on = "none"
		}
		h := tgHelp
		if ac.Owner() {
			h += tgAdminHelp
		}
		say(h + "\n\nPhones online: " + on)
	case "/unlink":
		t.srv.UnlinkTelegram(ac.ID)
		say("This Telegram is no longer connected to your Huzro account.")
	case "/world", "/dunia":
		switch {
		case t.world == nil:
			say("The Digital World is off on this server.")
		case ac.Owner():
			say(t.world.SummaryText())
		default:
			say(t.world.PublicSummaryText())
		}
	case "/waitlist", "/sent":
		if !ac.Owner() {
			say("Unknown command. /help")
			return
		}
		if cmd == "/waitlist" {
			say(t.srv.waitlistText())
			return
		}
		id, err := strconv.ParseInt(strings.TrimPrefix(strings.TrimSpace(arg), "#"), 10, 64)
		if err != nil || !t.srv.waitlistMarkSent(id) {
			say("Usage: /sent <number from /waitlist>")
			return
		}
		say(fmt.Sprintf("Marked #%d as sent.", id))
	case "/users", "/invite", "/suspend", "/activate":
		if !ac.Owner() {
			say("Unknown command. /help")
			return
		}
		t.admin(chat, cmd, arg)
	case "/status":
		state := "OFFLINE"
		if t.hub.IsOnline(dev) {
			state = "online"
		}
		lines := []string{fmt.Sprintf("%s (%s)", orDash(devName(dev)), state)}
		for k, v := range t.hub.Status(dev) {
			if k != "log" {
				lines = append(lines, fmt.Sprintf("%s: %v", k, v))
			}
		}
		say(strings.Join(lines, "\n"))
	case "/task":
		t.task(ac, chat, arg, dev)
	case "/stop", "/pause", "/resume":
		say(sentOr(t.hub.Send(dev, map[string]any{"type": cmd[1:]})))
	case "/screenshot", "/screen":
		b64 := t.hub.RequestScreenshot(dev, 15*time.Second)
		img, err := base64.StdEncoding.DecodeString(b64)
		if b64 == "" || err != nil {
			say("Screenshot failed / phone offline")
			return
		}
		t.photo(chat, img)
	case "/record", "/rekam", "/autopilot":
		isRec := cmd != "/autopilot"
		key := "autopilot"
		if isRec {
			key = "recording"
		}
		cur := t.hub.Status(dev)[key] == true
		var on bool
		switch strings.ToLower(arg) {
		case "on", "nyala":
			on = true
		case "off", "mati":
			on = false
		default:
			if !isRec {
				say(fmt.Sprintf("Autopilot: %s. Change with /autopilot on or /autopilot off", onOff(cur)))
				return
			}
			on = !cur
		}
		typ, label := "autopilot", "Autopilot"
		if isRec {
			typ, label = "record", "Activity recording"
		}
		if t.hub.Send(dev, map[string]any{"type": typ, "on": on}) {
			say(label + " → " + onOff(on))
		} else {
			say("Phone offline")
		}
	case "/learn", "/pelajari", "/belajar":
		if t.hub.Send(dev, map[string]any{"type": "learn"}) {
			say("Learn command sent to the phone")
		} else {
			say("Phone offline")
		}
	case "/schedules", "/jadwal":
		rows, _ := t.db.Query(`SELECT * FROM schedules WHERE account_id=? ORDER BY id`, ac.ID)
		lines := []string{}
		for _, r := range rows {
			g := []rune(str(r["goal"]))
			if len(g) > 60 {
				g = g[:60]
			}
			off := ""
			if en, _ := num(r["enabled"]); en == 0 {
				off = " (off)"
			}
			lines = append(lines, fmt.Sprintf("#%s %s %s %s%s", str(r["id"]), str(r["kind"]), str(r["time"]), string(g), off))
		}
		if len(lines) == 0 {
			lines = []string{"No schedules yet"}
		}
		say(strings.Join(lines, "\n"))
	case "/logs":
		rows, _ := t.db.Query(`SELECT text FROM reports WHERE account_id=? ORDER BY id DESC LIMIT 15`, ac.ID)
		lines := []string{}
		for i := len(rows) - 1; i >= 0; i-- {
			s := []rune(str(rows[i]["text"]))
			if len(s) > 200 {
				s = s[:200]
			}
			lines = append(lines, string(s))
		}
		if len(lines) == 0 {
			lines = []string{"No reports yet"}
		}
		say(strings.Join(lines, "\n"))
	default:
		switch {
		case strings.HasPrefix(text, "/"):
			say("Unknown command. /help")
		case t.hub.HasQuestion(dev):
			t.hub.AnswerQuestion(dev, text)
			say("Answer forwarded")
		default:
			t.task(ac, chat, text, dev)
		}
	}
}

// admin handles the owner's buyer commands. Invite codes are shown to the owner only.
func (t *Telegram) admin(chat, cmd, arg string) {
	say := func(s string) { t.SendTo(chat, s, nil) }
	switch cmd {
	case "/users":
		rows := t.srv.AccountList()
		if len(rows) == 0 {
			say("No buyers yet. Create one with /invite Name 365")
			return
		}
		lines := []string{"Buyers:"}
		for _, r := range rows {
			lic := "no end date"
			if until, _ := num(r["licence_until"]); until > 0 {
				lic = "licence until " + time.Unix(int64(until), 0).In(t.srv.loc).Format("2 Jan 2006")
			}
			joined := "not joined yet"
			if toInt(r["joined"]) == 1 {
				joined = "joined"
			}
			tg := ""
			if toInt(r["telegram"]) == 1 {
				tg = " · Telegram"
			}
			lines = append(lines, fmt.Sprintf("#%s %s · %s · %s · %s · phones online %v%s", str(r["id"]), str(r["name"]), str(r["status"]), joined, lic, r["phones_online"], tg))
		}
		say(strings.Join(lines, "\n"))
	case "/invite":
		name, days := arg, 0
		if f := strings.Fields(arg); len(f) > 1 {
			if n, err := strconv.Atoi(f[len(f)-1]); err == nil {
				days, name = n, strings.Join(f[:len(f)-1], " ")
			}
		}
		if strings.TrimSpace(name) == "" {
			say("Write the buyer's name: /invite Name [licence days]")
			return
		}
		id, code, err := t.srv.CreateInvite(name, days)
		if err != nil {
			say("Could not create the invite: " + err.Error())
			return
		}
		say(fmt.Sprintf("Buyer #%d (%s) created.\n\nInvite code (valid 7 days, works once):\n%s\n\nSend it to the buyer with the app. They open https://api.huzro.com, choose \"I have an invite code\", and get their own token. You never see their token.", id, name, code))
	case "/suspend", "/activate":
		id, err := strconv.ParseInt(strings.TrimPrefix(strings.TrimSpace(arg), "#"), 10, 64)
		if err != nil || id <= ownerID {
			say("Use: " + cmd + " ID (see /users)")
			return
		}
		st := "active"
		if cmd == "/suspend" {
			st = "suspended"
		}
		if !t.srv.setStatus(id, st) {
			say("No such buyer")
			return
		}
		say(fmt.Sprintf("Buyer #%d is now %s.", id, st))
	}
}

func orDash(s string) string {
	if s == "" {
		return "-"
	}
	return s
}

func onOff(b bool) string {
	if b {
		return "ON"
	}
	return "OFF"
}

func sentOr(ok bool) string {
	if ok {
		return "Sent"
	}
	return "Phone offline"
}

func (t *Telegram) task(ac Account, chat, goal, dev string) {
	if goal == "" {
		t.SendTo(chat, "Write the task.", nil)
		return
	}
	id := t.hub.CreateTask(ac.ID, goal, devName(dev), "telegram")
	state := "queued (phone offline)"
	if t.hub.IsOnline(dev) {
		state = "sent to the phone"
	}
	t.SendTo(chat, fmt.Sprintf("Task #%d %s", id, state), nil)
}

func (t *Telegram) photo(chat string, img []byte) {
	if t.sendHook != nil {
		t.sendHook("sendPhoto", url.Values{"chat_id": {chat}})
		return
	}
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	_ = mw.WriteField("chat_id", chat)
	fw, _ := mw.CreateFormFile("photo", "screen.jpg")
	_, _ = fw.Write(img)
	_ = mw.Close()
	resp, err := t.httpc.Post(t.api("sendPhoto"), mw.FormDataContentType(), &buf)
	if err == nil {
		resp.Body.Close()
	}
}

// onDevice forwards reports, approval requests and questions from a phone to its own account's chat.
func (t *Telegram) onDevice(key string, msg map[string]any) {
	chat := t.srv.chatFor(devAcct(key))
	if chat == "" {
		return
	}
	device := devName(key)
	switch str(msg["type"]) {
	case "report":
		go t.SendTo(chat, str(msg["text"]), nil)
	case "question":
		go t.SendTo(chat, "Question: "+str(msg["text"])+"\n\n(reply to this message with your answer)", nil)
	case "approval_request":
		id := str(msg["id"])
		if devAcct(key) != ownerID {
			// buyers: Telegram only informs; the approval itself happens on the phone
			go t.SendTo(chat, fmt.Sprintf("%s is waiting for your approval:\n%s\n(%s)\n\nOpen Huzro on the phone to approve or decline.", device, str(msg["title"]), str(msg["reason"])), nil)
			return
		}
		kb := map[string]any{"inline_keyboard": [][]map[string]any{{
			{"text": "Approve", "callback_data": "ap:" + id + ":1"},
			{"text": "Decline", "callback_data": "ap:" + id + ":0"},
		}}}
		auto := ""
		if a := str(msg["auto"]); a != "" {
			auto = "\nNo answer in 2 minutes → " + a
		}
		text := fmt.Sprintf("%s asks for permission:\n%s\n(%s)%s", device, str(msg["title"]), str(msg["reason"]), auto)
		go func() {
			if mid := t.SendTo(chat, text, kb); mid != 0 {
				t.mu.Lock()
				t.apprMsgs[id] = [2]string{chat, fmt.Sprint(mid)}
				t.mu.Unlock()
			}
		}()
	case "approval_closed":
		id := str(msg["id"])
		t.mu.Lock()
		ref, ok := t.apprMsgs[id]
		delete(t.apprMsgs, id)
		t.mu.Unlock()
		if ok {
			go t.call("editMessageText", url.Values{"chat_id": {ref[0]}, "message_id": {ref[1]},
				"text": {"Permission: " + str(msg["title"]) + "\n→ " + str(msg["result"])}})
		}
	}
}
