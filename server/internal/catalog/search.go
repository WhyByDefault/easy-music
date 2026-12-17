package catalog

import (
	"context"
	"database/sql"
	_ "embed"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"unicode/utf8"
)

//go:embed sql/003_search.up.sql
var searchSchema string

type hit struct {
	ID    int64  `json:"id"`
	Kind  string `json:"kind"`
	Title string `json:"title"`
}

// 缺省值为 false，显式 null 必须拒绝，避免误恢复已下架条目。
type flagValue bool

func (v *flagValue) UnmarshalJSON(data []byte) error {
	switch string(data) {
	case "true":
		*v = true
	case "false":
		*v = false
	default:
		return errors.New("需要布尔值")
	}
	return nil
}

type document struct {
	hit
	Artists  []string  `json:"artists"`
	Album    string    `json:"album"`
	Lyrics   string    `json:"lyrics"`
	Pinyin   string    `json:"pinyin"`
	Delisted flagValue `json:"delisted"`
	Owner    string    `json:"owner"`
	Public   flagValue `json:"public"`
}

type projection struct {
	hit
	Audience string
	Tokens   string
	Folded   string
}

// 每个小写字符映射为单独的 FTS 词，短语表示连续子串；字段间保留边界。
func tokens(s string) string {
	var out strings.Builder
	for _, r := range strings.ToLower(s) {
		out.WriteString(strconv.FormatInt(int64(r), 36))
		out.WriteByte(' ')
	}
	return strings.TrimSpace(out.String())
}

func (d document) project() (projection, error) {
	if d.ID < 1 || !validTitle(d.Title) || len(d.Artists) > 16 || utf8.RuneCountInString(d.Album) > 200 ||
		utf8.RuneCountInString(d.Lyrics) > 4096 || utf8.RuneCountInString(d.Pinyin) > 1000 {
		return projection{}, invalid
	}
	p := projection{hit: d.hit, Audience: "all", Folded: strings.ToLower(d.Title)}
	switch d.Kind {
	case "track":
		if d.Owner != "" || bool(d.Public) {
			return p, invalid
		}
	case "playlist":
		if d.Owner != "demo" && d.Owner != "peer" {
			return p, invalid
		}
		if !d.Public {
			p.Audience = d.Owner
		}
	default:
		return p, invalid
	}
	if d.Delisted {
		p.Audience = "none"
	}
	syllables := strings.Fields(d.Pinyin)
	var initials strings.Builder
	for _, part := range syllables {
		first, _ := utf8.DecodeRuneInString(part)
		initials.WriteRune(first)
	}
	fields := []string{d.Title, d.Album, d.Lyrics, strings.Join(syllables, ""), initials.String()}
	for _, artist := range d.Artists {
		if !validTitle(artist) {
			return p, invalid
		}
		fields = append(fields, artist)
	}
	parts := []string{}
	for _, field := range fields {
		if field != "" {
			parts = append(parts, tokens(field))
		}
	}
	p.Tokens = strings.Join(parts, " boundarytoken ")
	return p, nil
}

func (a api) index(r *http.Request) (any, error) {
	var docs []document
	if !decode(r, &docs) || len(docs) == 0 || len(docs) > 1000 {
		return nil, invalid
	}
	batch := make([]projection, len(docs))
	seen := map[int64]bool{}
	for i, d := range docs {
		p, err := d.project()
		if err != nil || seen[d.ID] {
			return nil, invalid
		}
		seen[d.ID] = true
		batch[i] = p
	}
	payload, err := json.Marshal(batch)
	if err != nil {
		return nil, err
	}
	return a.write(r.Context(), func() (any, error) {
		_, err := a.db.ExecContext(r.Context(), `INSERT OR REPLACE INTO search_docs(rowid,tokens,title,kind,audience,folded)
        SELECT json_extract(value,'$.id'), json_extract(value,'$.Tokens'),json_extract(value,'$.title'),
        json_extract(value,'$.kind'),json_extract(value,'$.Audience'),json_extract(value,'$.Folded') FROM json_each(?)`, string(payload))
		return map[string]int{"written": len(batch)}, err
	})
}

func (a api) search(r *http.Request) (any, error) {
	p, limit, offset, err := page(r)
	if err != nil {
		return nil, err
	}
	term := strings.ToLower(strings.TrimSpace(p.Get("q")))
	words := strings.Fields(term)
	length := utf8.RuneCountInString(term)
	fuzzy := p.Get("fuzzy") == "1"
	if !validTitle(term) || length > 100 || len(words) > 8 || (fuzzy && (len(words) != 1 || length < 4)) ||
		(p.Has("fuzzy") && !fuzzy && p.Get("fuzzy") != "0") {
		return nil, invalid
	}
	return a.find(r.Context(), r.Header.Get("X-P0-Member"), term, words, fuzzy, limit, offset)
}

func (a api) find(ctx context.Context, member, term string, words []string, fuzzy bool, limit, offset int64) (any, error) {
	join := " AND "
	if fuzzy {
		// 一次编辑至少保留一半连续原文，取两半候选后再核验编辑距离。
		runes := []rune(term)
		mid := len(runes) / 2
		words = []string{string(runes[:mid]), string(runes[mid:])}
		join = " OR "
	}
	phrases := make([]string, len(words))
	for i, word := range words {
		phrases[i] = quote(tokens(word))
	}
	// 将访问范围加入 FTS 查询；列限定避免文档内容和可见范围互相命中。
	match := "tokens : (" + strings.Join(phrases, join) + ") AND audience : (all OR " + quote(member) + ")"
	if !fuzzy {
		return a.pageMatches(ctx, match, term, limit, offset)
	}
	rows, err := a.db.QueryContext(ctx, sortedMatches, match, term)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []hit{}
	var total int64
	for rows.Next() {
		var h hit
		var title string
		if err = rows.Scan(&h.ID, &h.Title, &h.Kind, &title); err != nil {
			return nil, err
		}
		if !strings.Contains(title, term) && !oneEdit([]rune(title), []rune(term)) {
			continue
		}
		if total >= offset && int64(len(items)) < limit {
			items = append(items, h)
		}
		total++
	}
	if err = rows.Err(); err != nil {
		return nil, err
	}
	return map[string]any{"items": items, "total": total}, nil
}

func oneEdit(a, b []rune) bool {
	if len(a) > len(b) {
		a, b = b, a
	}
	if len(b)-len(a) > 1 {
		return false
	}
	for i := 0; i < len(a); i++ {
		if a[i] != b[i] {
			next := i
			if len(a) == len(b) {
				next++
			}
			return string(a[next:]) == string(b[i+1:])
		}
	}
	return true
}

const sortedMatches = `SELECT rowid,title,kind,folded FROM search_docs
        WHERE search_docs MATCH ?1
        ORDER BY CASE WHEN folded=?2 THEN 0 WHEN instr(folded,?2)=1 THEN 1
        WHEN instr(folded,?2)>0 THEN 2 ELSE 3 END,rowid`

// 同一读快照保证总数与分页一致，把普通查询的分页推到数据库。
func (a api) pageMatches(ctx context.Context, match, term string, limit, offset int64) (any, error) {
	tx, err := a.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	var count int64
	if err = tx.QueryRowContext(ctx, "SELECT count(*) FROM search_docs WHERE search_docs MATCH ?", match).Scan(&count); err != nil {
		return nil, err
	}
	items := []hit{}
	if offset < count {
		rows, err := tx.QueryContext(ctx, sortedMatches+" LIMIT ?3 OFFSET ?4", match, term, limit, offset)
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		for rows.Next() {
			var h hit
			var folded string
			if err = rows.Scan(&h.ID, &h.Title, &h.Kind, &folded); err != nil {
				return nil, err
			}
			items = append(items, h)
		}
		if err = rows.Err(); err != nil {
			return nil, err
		}
	}
	return map[string]any{"items": items, "total": count}, nil
}
