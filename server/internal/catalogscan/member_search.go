package catalogscan

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/yongchangsong/easy-music/server/internal/contract"
)

const (
	searchDeadline           = 250 * time.Millisecond
	searchProjectionDeadline = 4 * time.Second
	fuzzyCandidateCap        = 512
	fuzzyRank                = 5
	searchSeparator          = "\x1f"
)

func foldSearch(s string) string {
	words := strings.FieldsFunc(strings.ToLower(s), func(r rune) bool {
		return unicode.IsSpace(r) || unicode.IsControl(r)
	})
	return strings.ReplaceAll(strings.Join(words, " "), "ü", "v")
}

// 每个字符为一个互不混淆的 FTS 词元，短语用于匹配中文和拼音子串。
func searchTokens(s string) string {
	var b strings.Builder
	for _, r := range s {
		if b.Len() > 0 {
			b.WriteByte(' ')
		}
		b.WriteString(strconv.FormatInt(int64(r), 36))
	}
	return b.String()
}

func searchDocument(m trackMetadata) (tokens, rankFields, pinyinFields, titleSearch string) {
	title := foldSearch(m.Title.Value)
	values := []string{title}
	if m.Album != nil {
		values = append(values, m.Album.Value)
	}
	if m.Artists != nil {
		values = append(values, m.Artists.Value...)
	}
	if m.AlbumArtists != nil {
		values = append(values, m.AlbumArtists.Value...)
	}
	if m.Lyrics != nil {
		if len(m.Lyrics.Lines) == 0 {
			values = append(values, m.Lyrics.Value)
		} else {
			for _, line := range m.Lyrics.Lines {
				values = append(values, line.Text)
			}
		}
	}
	var fields, pinyin, encoded []string
	seen := make(map[string]bool)
	for _, value := range values {
		plain := foldSearch(value)
		full, initials := mandarinVariants(plain)
		if full != "" {
			pinyin = append(pinyin, full, initials)
		}
		for _, field := range []string{plain, full, initials} {
			if field != "" && !seen[field] {
				seen[field] = true
				fields = append(fields, field)
				encoded = append(encoded, searchTokens(field))
			}
		}
	}
	return strings.Join(encoded, " boundarytoken "), searchSeparator + strings.Join(fields, searchSeparator) + searchSeparator, strings.Join(pinyin, searchSeparator), title
}

func ftsExpression(words []string, op string) string {
	terms := make([]string, len(words))
	for i, word := range words {
		terms[i] = `"` + searchTokens(word) + `"`
	}
	return strings.Join(terms, op)
}

func (c *MemberCatalog) getMemberSearch(_ http.ResponseWriter, r *http.Request) (any, error) {
	params, err := memberQuery(r, "q", "limit", "cursor", "fuzzy")
	if err != nil {
		return nil, err
	}
	raw := params.Get("q")
	term := foldSearch(raw)
	words := strings.Fields(term)
	mode := params.Get("fuzzy")
	fuzzy := mode == "1"
	length := utf8.RuneCountInString(raw)
	if !utf8.ValidString(raw) || length > 100 || len(words) == 0 || len(words) > 8 ||
		(mode != "" && mode != "0" && !fuzzy) || (fuzzy && (len(words) != 1 || utf8.RuneCountInString(term) < 4)) {
		return nil, errMemberQuery
	}
	params.Set("q", term)
	if mode == "0" {
		params.Del("fuzzy")
	}
	limit, cursor, err := c.memberPage(r, params)
	if err != nil {
		return nil, err
	}
	page := contract.MemberSearchPage{Items: make([]contract.MemberTrack, 0, limit)}
	ctx, cancel := context.WithTimeout(r.Context(), searchProjectionDeadline)
	defer cancel()
	err = c.read(ctx, func(ctx context.Context, tx *sql.Tx, revision int64) error {
		if err := cursor.check(revision); err != nil {
			return err
		}
		ctx, cancel := context.WithTimeout(ctx, searchDeadline)
		defer cancel()
		hits, truncated, err := searchMatches(ctx, tx, term, words, cursor, limit, fuzzy)
		if errors.Is(ctx.Err(), context.DeadlineExceeded) {
			return errSearchTimeout
		}
		if err != nil {
			return err
		}
		page.Truncated = truncated
		if len(hits) > limit {
			cursor.Revision, cursor.Key, cursor.Rank = revision, hits[limit-1].item.ID, hits[limit-1].rank
			page.NextCursor = c.encodeCursor(cursor)
			hits = hits[:limit]
		}
		for _, hit := range hits {
			page.Items = append(page.Items, hit.item)
		}
		return nil
	})
	if errors.Is(err, context.DeadlineExceeded) {
		return nil, errSearchTimeout
	}
	return page, err
}

type memberSearchHit struct {
	item contract.MemberTrack
	rank int
}

func searchMatches(ctx context.Context, tx *sql.Tx, term string, words []string, cursor memberCursor, limit int, fuzzy bool) ([]memberSearchHit, bool, error) {
	match := ftsExpression(words, " AND ")
	hits := make([]memberSearchHit, 0, limit+1)
	if cursor.Rank < fuzzyRank {
		var err error
		hits, err = exactSearchMatches(ctx, tx, term, match, cursor, limit+1, hits)
		if err != nil || len(hits) > limit || !fuzzy {
			return hits, false, err
		}
	}
	return fuzzySearchMatches(ctx, tx, term, cursor, limit+1, hits)
}

func exactSearchMatches(ctx context.Context, tx *sql.Tx, term, match string, cursor memberCursor, limit int, hits []memberSearchHit) ([]memberSearchHit, error) {
	rows, err := tx.QueryContext(ctx, `WITH matches AS (
		SELECT t.seq,t.id,CASE
			WHEN t.title_search=?2 THEN 0
			WHEN instr(t.rank_fields,char(31)||?2||char(31))>0 THEN 1
			WHEN instr(t.title_search,?2)=1 THEN 2
			WHEN instr(t.rank_fields,char(31)||?2)>0 THEN 3
			ELSE 4 END AS tier
		FROM member_catalog_fts JOIN member_catalog_tracks t ON t.seq=member_catalog_fts.rowid
		WHERE member_catalog_fts MATCH ?1
	), page AS (
		SELECT seq,tier FROM matches WHERE (tier,id)>(?3,?4)
		ORDER BY tier,id LIMIT ?5
	)
	SELECT `+memberTrackFields+`,page.tier FROM page JOIN member_catalog_tracks t USING(seq)
	ORDER BY page.tier,t.id`, match, term, cursor.Rank, cursor.Key, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var hit memberSearchHit
		if err := scanMemberTrack(rows, &hit.item, &hit.rank); err != nil {
			return nil, err
		}
		hits = append(hits, hit)
	}
	return hits, rows.Err()
}

func fuzzySearchMatches(ctx context.Context, tx *sql.Tx, term string, cursor memberCursor, limit int, hits []memberSearchHit) ([]memberSearchHit, bool, error) {
	target := []rune(term)
	mid := len(target) / 2
	halves := []string{string(target[:mid]), string(target[mid:])}
	rows, err := tx.QueryContext(ctx, `SELECT t.id,t.rank_fields,t.pinyin_fields FROM member_catalog_fts
		JOIN member_catalog_tracks t ON t.seq=member_catalog_fts.rowid
		WHERE member_catalog_fts MATCH ? ORDER BY member_catalog_fts.rowid LIMIT ?`,
		ftsExpression(halves, " OR "), fuzzyCandidateCap+1)
	if err != nil {
		return nil, false, err
	}
	defer rows.Close()
	var candidates []string
	var seen int
	for rows.Next() {
		seen++
		if seen > fuzzyCandidateCap {
			break
		}
		var id, fields, pinyin string
		if err := rows.Scan(&id, &fields, &pinyin); err != nil {
			return nil, false, err
		}
		if (cursor.Rank == fuzzyRank && id <= cursor.Key) || strings.Contains(fields, term) {
			continue
		}
		latin := asciiWord(target[0]) && asciiWord(target[len(target)-1])
		if fuzzyContains(ctx, fields, halves, target, latin) || fuzzyContains(ctx, pinyin, halves, target, false) {
			candidates = append(candidates, id)
		}
	}
	if err := errors.Join(rows.Err(), rows.Close()); err != nil {
		return nil, false, err
	}
	sort.Strings(candidates)
	ids := candidates[:min(len(candidates), limit-len(hits))]
	if len(ids) == 0 {
		return hits, seen > fuzzyCandidateCap, nil
	}
	payload, err := json.Marshal(ids)
	if err != nil {
		return nil, false, err
	}
	items, err := tx.QueryContext(ctx, `SELECT `+memberTrackFields+` FROM json_each(?) j
		JOIN member_catalog_tracks t ON t.id=j.value ORDER BY j.key`, string(payload))
	if err != nil {
		return nil, false, err
	}
	defer items.Close()
	for items.Next() {
		hit := memberSearchHit{rank: fuzzyRank}
		if err := scanMemberTrack(items, &hit.item); err != nil {
			return nil, false, err
		}
		hits = append(hits, hit)
	}
	return hits, seen > fuzzyCandidateCap, items.Err()
}

// 一次插入、删除或替换至少保留连续的一半。只核验各个命中锚点
// 附近的窗口，且不跨越字段边界。
func fuzzyContains(ctx context.Context, fields string, halves []string, target []rune, latin bool) bool {
	for field := range strings.SplitSeq(fields, searchSeparator) {
		for halfIndex, half := range halves {
			for base := 0; base < len(field); {
				if ctx.Err() != nil {
					return false
				}
				offset := strings.Index(field[base:], half)
				if offset < 0 {
					break
				}
				offset += base
				_, runeSize := utf8.DecodeRuneInString(field[offset:])
				base = offset + runeSize
				start := offset
				before := 0
				if halfIndex == 1 {
					before = len(target) / 2
				}
				for i := 0; i < before && start > 0; i++ {
					_, width := utf8.DecodeLastRuneInString(field[:start])
					start -= width
				}
				_, width := utf8.DecodeLastRuneInString(field[:start])
				start -= width
				for i := 0; i < 3 && start < len(field); i++ {
					if fuzzyWindow(field, start, target, latin) {
						return true
					}
					_, width := utf8.DecodeRuneInString(field[start:])
					start += width
				}
			}
		}
	}
	return false
}

func asciiWord(r rune) bool {
	return (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9')
}

func fuzzyWindow(field string, start int, target []rune, latin bool) bool {
	prior, _ := utf8.DecodeLastRuneInString(field[:start])
	if latin && asciiWord(prior) {
		return false
	}
	window := make([]rune, 0, len(target)+1)
	offset := start
	for _, r := range field[start:] {
		window = append(window, r)
		offset += utf8.RuneLen(r)
		if len(window) >= len(target)-1 {
			next, _ := utf8.DecodeRuneInString(field[offset:])
			if (!latin || !asciiWord(next)) && singleEdit(window, target) {
				return true
			}
		}
		if len(window) == len(target)+1 {
			break
		}
	}
	return false
}

func singleEdit(a, b []rune) bool {
	if len(a) > len(b) {
		a, b = b, a
	}
	for i, r := range a {
		if r != b[i] {
			next := i
			if len(a) == len(b) {
				next++
			}
			return string(a[next:]) == string(b[i+1:])
		}
	}
	return true
}
