package main

import (
	"bytes"
	"context"
	"encoding/json"
	"math"
	"net/http"
	"regexp"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/ledongthuc/pdf"
)

var wordRe = regexp.MustCompile(`[a-zA-Z0-9\x{00C0}-\x{024F}]+`)
var paraRe = regexp.MustCompile(`\n\s*\n`)

var stopWords = func() map[string]bool {
	m := map[string]bool{}
	for _, w := range strings.Fields("yang dan di ke dari untuk dengan ini itu ada atau pada juga dalam tidak akan bisa saya kamu kak the a an of to is in on for") {
		m[w] = true
	}
	return m
}()

// tokens splits text into lowercase words without common filler words.
func tokens(text string) []string {
	out := []string{}
	for _, w := range wordRe.FindAllString(text, -1) {
		w = strings.ToLower(w)
		if utf8.RuneCountInString(w) > 1 && !stopWords[w] {
			out = append(out, w)
		}
	}
	return out
}

// extractText reads an uploaded document (pdf, or any text file).
func extractText(name string, data []byte) string {
	if strings.HasSuffix(strings.ToLower(name), ".pdf") {
		r, err := pdf.NewReader(bytes.NewReader(data), int64(len(data)))
		if err != nil {
			return ""
		}
		var buf bytes.Buffer
		for i := 1; i <= r.NumPage(); i++ {
			p := r.Page(i)
			if p.V.IsNull() {
				continue
			}
			if t, err := p.GetPlainText(nil); err == nil {
				buf.WriteString(t)
				buf.WriteString("\n")
			}
		}
		return buf.String()
	}
	if utf8.Valid(data) {
		return string(data)
	}
	rs := make([]rune, len(data)) // latin-1 fallback
	for i, b := range data {
		rs[i] = rune(b)
	}
	return string(rs)
}

// chunk cuts text by paragraph into pieces of about size characters.
func chunk(text string, size, overlap int) []string {
	out := []string{}
	cur := ""
	for _, p := range paraRe.Split(text, -1) {
		p = strings.TrimSpace(p)
		if p == "" {
			continue
		}
		if len(cur)+len(p)+1 <= size {
			cur = strings.TrimSpace(cur + "\n" + p)
			continue
		}
		if cur != "" {
			out = append(out, cur)
		}
		for len(p) > size {
			cut := size
			for cut > 0 && !utf8.RuneStart(p[cut]) {
				cut--
			}
			out = append(out, p[:cut])
			back := cut - overlap
			for back > 0 && !utf8.RuneStart(p[back]) {
				back--
			}
			p = p[back:]
		}
		cur = p
	}
	if cur != "" {
		out = append(out, cur)
	}
	return out
}

// KB is the customer-service knowledge base: BM25 always, plus embeddings when an embedding model is set.
type KB struct {
	db    *Store
	cfg   Config
	httpc *http.Client
}

func (k *KB) embed(text string) []float64 {
	if k.cfg.EmbedModel == "" || k.cfg.BrainMode != "ollama" {
		return nil
	}
	if len(text) > 4000 {
		text = text[:4000]
	}
	post := func(path string, body map[string]any) map[string]any {
		b, _ := json.Marshal(body)
		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		defer cancel()
		req, _ := http.NewRequestWithContext(ctx, "POST", strings.TrimRight(k.cfg.OllamaURL, "/")+path, bytes.NewReader(b))
		req.Header.Set("content-type", "application/json")
		r, err := k.httpc.Do(req)
		if err != nil {
			return nil
		}
		defer r.Body.Close()
		if r.StatusCode != 200 {
			return nil
		}
		var out map[string]any
		_ = json.NewDecoder(r.Body).Decode(&out)
		return out
	}
	toF := func(v any) []float64 {
		arr, _ := v.([]any)
		f := make([]float64, 0, len(arr))
		for _, x := range arr {
			n, _ := num(x)
			f = append(f, n)
		}
		return f
	}
	if o := post("/api/embed", map[string]any{"model": k.cfg.EmbedModel, "input": text}); o != nil {
		if e, _ := o["embeddings"].([]any); len(e) > 0 {
			return toF(e[0])
		}
	}
	if o := post("/api/embeddings", map[string]any{"model": k.cfg.EmbedModel, "prompt": text}); o != nil {
		if f := toF(o["embedding"]); len(f) > 0 {
			return f
		}
	}
	return nil
}

// Add stores a new document and its pieces.
func (k *KB) Add(acct int64, name string, data []byte) map[string]any {
	text := extractText(name, data)
	parts := chunk(text, 800, 120)
	id, _ := k.db.Exec(`INSERT INTO kb_docs(name,created_at,chars,account_id) VALUES(?,?,?,?)`, name, now(), utf8.RuneCountInString(text), acct)
	for i, p := range parts {
		var emb any
		if e := k.embed(p); e != nil {
			b, _ := json.Marshal(e)
			emb = string(b)
		}
		_, _ = k.db.Exec(`INSERT INTO kb_chunks(doc_id,idx,text,embedding) VALUES(?,?,?,?)`, id, i, p, emb)
	}
	return map[string]any{"id": id, "name": name, "chunks": len(parts), "chars": utf8.RuneCountInString(text)}
}

// Docs lists documents.
func (k *KB) Docs(acct int64) []Row {
	r, _ := k.db.Query(`SELECT d.id, d.name, d.created_at, d.chars, COUNT(c.id) AS chunks FROM kb_docs d
LEFT JOIN kb_chunks c ON c.doc_id=d.id WHERE d.account_id=? GROUP BY d.id ORDER BY d.id DESC`, acct)
	return r
}

// Delete removes a document and its pieces.
func (k *KB) Delete(acct, id int64) {
	if k.db.One(`SELECT id FROM kb_docs WHERE id=? AND account_id=?`, id, acct) == nil {
		return
	}
	_, _ = k.db.Exec(`DELETE FROM kb_chunks WHERE doc_id=?`, id)
	_, _ = k.db.Exec(`DELETE FROM kb_docs WHERE id=?`, id)
}

// Search returns the most relevant pieces.
func (k *KB) Search(acct int64, q string, top int) []map[string]any {
	rows, _ := k.db.Query(`SELECT c.id, c.text, c.embedding, d.name FROM kb_chunks c JOIN kb_docs d ON d.id=c.doc_id WHERE d.account_id=?`, acct)
	if len(rows) == 0 {
		return []map[string]any{}
	}
	qt := tokens(q)
	docs := make([][]string, len(rows))
	df := map[string]int{}
	total := 0
	for i, r := range rows {
		docs[i] = tokens(str(r["text"]))
		total += len(docs[i])
		seen := map[string]bool{}
		for _, w := range docs[i] {
			if !seen[w] {
				df[w]++
				seen[w] = true
			}
		}
	}
	n := float64(len(rows))
	avg := math.Max(float64(total)/n, 1)
	scores := make([]float64, len(rows))
	hasEmb := false
	for i, t := range docs {
		tf := map[string]int{}
		for _, w := range t {
			tf[w]++
		}
		s := 0.0
		for _, w := range qt {
			f := float64(tf[w])
			if f == 0 {
				continue
			}
			d := float64(df[w])
			idf := math.Log(1 + (n-d+0.5)/(d+0.5))
			s += idf * f * 2.2 / (f + 1.2*(0.25+0.75*float64(len(t))/avg))
		}
		scores[i] = s
		if str(rows[i]["embedding"]) != "" {
			hasEmb = true
		}
	}
	if hasEmb {
		if qe := k.embed(q); qe != nil {
			mx := 0.0
			for _, s := range scores {
				mx = math.Max(mx, s)
			}
			if mx == 0 {
				mx = 1
			}
			for i, r := range rows {
				var e []float64
				if json.Unmarshal([]byte(str(r["embedding"])), &e) != nil || len(e) == 0 {
					continue
				}
				dot, na, nb := 0.0, 0.0, 0.0
				for j := 0; j < len(e) && j < len(qe); j++ {
					dot += qe[j] * e[j]
					na += qe[j] * qe[j]
					nb += e[j] * e[j]
				}
				norm := math.Sqrt(na) * math.Sqrt(nb)
				if norm == 0 {
					norm = 1
				}
				scores[i] = 0.5*scores[i]/mx + 0.5*dot/norm
			}
		}
	}
	idx := make([]int, len(rows))
	for i := range idx {
		idx[i] = i
	}
	sort.SliceStable(idx, func(a, b int) bool { return scores[idx[a]] > scores[idx[b]] })
	out := []map[string]any{}
	for _, i := range idx {
		if len(out) >= top || scores[i] <= 0 {
			break
		}
		out = append(out, map[string]any{"text": rows[i]["text"], "doc": rows[i]["name"], "score": math.Round(scores[i]*1e4) / 1e4})
	}
	return out
}
