package catalogscan

import (
	"context"
	"crypto/rand"
	"database/sql"
	_ "embed"
	"encoding/json"
	"errors"
	"io/fs"
	"path"
	"sort"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/catalogscan/queries"
	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/006_member_catalog.up.sql
var memberCatalogUp string

//go:embed sql/006_member_catalog.down.sql
var memberCatalogDown string

func MemberCatalogMigration() platform.Migration {
	return platform.Migration{Version: 6, Module: "catalogscan", Name: "006_member_catalog", UpSQL: memberCatalogUp, DownSQL: memberCatalogDown}
}

type MemberCatalog struct {
	store      *platform.Store
	cursorKey  [32]byte
	rebuilding chan struct{}
	projecting chan struct{}
}

func NewMemberCatalog(store *platform.Store) *MemberCatalog {
	c := &MemberCatalog{store: store, rebuilding: make(chan struct{}, 1), projecting: make(chan struct{}, 1)}
	rand.Read(c.cursorKey[:])
	return c
}

const catalogBatchSize = 128

var errUnprojectedCatalog = errors.New("曲库投影尚未同步")

//go:embed sql/member_projection_pending.sql
var readPendingProjectionSQL string

// json_each 和 FTS5 虚拟列由 SQLite 解析，sqlc 暂不能静态推断这些语句。
const (
	currentProjectionTokensSQL = `SELECT p.track_id FROM member_catalog_pending p
		JOIN json_each(?) j ON p.track_id=j.key AND p.token=j.value ORDER BY p.track_id`
	deleteProjectionFTSSQL     = `DELETE FROM member_catalog_fts WHERE rowid IN (SELECT seq FROM member_catalog_tracks WHERE id IN (SELECT value FROM json_each(?)))`
	deleteProjectionTracksSQL  = `DELETE FROM member_catalog_tracks WHERE id IN (SELECT value FROM json_each(?))`
	deleteProjectionPendingSQL = `DELETE FROM member_catalog_pending WHERE track_id IN (SELECT value FROM json_each(?))`
)

// 每次同步以有界事务读取待处理集。读请求在同一快照检查队列与查询，
// 确保扫描发布和手工下架不会在读旧投影时生效。
func (c *MemberCatalog) read(ctx context.Context, read func(context.Context, *sql.Tx, int64) error) error {
	syncCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	for {
		err := c.store.ReadTx(syncCtx, func(ctx context.Context, tx *sql.Tx) error {
			var revision int64
			var pending bool
			err := tx.QueryRowContext(ctx, `SELECT revision,
				EXISTS(SELECT 1 FROM member_catalog_pending) FROM member_catalog_revision`).Scan(&revision, &pending)
			if err != nil {
				return err
			}
			if pending {
				return errUnprojectedCatalog
			}
			return read(ctx, tx, revision)
		})
		if !errors.Is(err, errUnprojectedCatalog) {
			if syncCtx.Err() != nil {
				return syncCtx.Err()
			}
			return err
		}
		if _, _, err := c.projectBatch(syncCtx); err != nil {
			if syncCtx.Err() != nil {
				return syncCtx.Err()
			}
			return err
		}
	}
}

type memberCopy struct {
	source, relative, metadata string
}

// 先在只读快照中获取待投影副本，再在写事务之外解析标签和构建注音。
// 短写事务只发布标记仍一致的曲目，避免并发更新被旧快照覆盖。
func (c *MemberCatalog) projectBatch(ctx context.Context) (int64, bool, error) {
	select {
	case c.projecting <- struct{}{}:
		defer func() { <-c.projecting }()
	case <-ctx.Done():
		return 0, false, ctx.Err()
	}

	var ids []string
	tokens := make(map[string]string)
	copies := make(map[string][]memberCopy)
	if err := c.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		rows, err := tx.QueryContext(ctx, readPendingProjectionSQL, catalogBatchSize)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var id, token string
			var source, relative, metadata sql.NullString
			if err := rows.Scan(&id, &token, &source, &relative, &metadata); err != nil {
				return err
			}
			if _, exists := tokens[id]; !exists {
				ids = append(ids, id)
				tokens[id] = token
			}
			if source.Valid {
				copies[id] = append(copies[id], memberCopy{source.String, relative.String, metadata.String})
			}
		}
		return rows.Err()
	}); err != nil || len(ids) == 0 {
		return 0, false, err
	}
	batch := make(map[string]*memberTrackProjection, len(ids))
	for _, id := range ids {
		if err := ctx.Err(); err != nil {
			return 0, false, err
		}
		var projection *memberTrackProjection
		if len(copies[id]) > 0 {
			item, err := projectMemberTrack(ctx, copies[id])
			if err != nil {
				return 0, false, err
			}
			projection = &item
		}
		batch[id] = projection
	}
	encoded, err := json.Marshal(tokens)
	if err != nil {
		return 0, false, err
	}
	var published int64
	err = c.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var err error
		published, err = publishMemberBatch(ctx, tx, string(encoded), batch)
		return err
	})
	// 即使整批在核对时失效，仍向调用方表明队列有工作，继续从新快照处理。
	return published, true, err
}

func publishMemberBatch(ctx context.Context, tx *sql.Tx, tokens string, batch map[string]*memberTrackProjection) (int64, error) {
	q := queries.New(tx)
	// 先取得写锁，再读取标记，避免在外部写入持锁时从只读快照升级。
	if err := q.LockMemberCatalogRevision(ctx); err != nil {
		return 0, err
	}
	rows, err := tx.QueryContext(ctx, currentProjectionTokensSQL, tokens)
	if err != nil {
		return 0, err
	}
	defer rows.Close()
	var current []string
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return 0, err
		}
		current = append(current, id)
	}
	if err := errors.Join(rows.Err(), rows.Close()); err != nil || len(current) == 0 {
		return 0, err
	}
	encoded, err := json.Marshal(current)
	if err != nil {
		return 0, err
	}
	for _, statement := range []string{deleteProjectionFTSSQL, deleteProjectionTracksSQL, deleteProjectionPendingSQL} {
		if _, err := tx.ExecContext(ctx, statement, string(encoded)); err != nil {
			return 0, err
		}
	}
	for _, id := range current {
		if p := batch[id]; p != nil {
			if err := p.write(ctx, tx, id); err != nil {
				return 0, err
			}
		}
	}
	return int64(len(current)), q.AdvanceMemberCatalogRevision(ctx)
}

// 各字段仍按扫描契约的来源优先级选择。副本按来源和相对名打破平局。
func projectMemberTrack(ctx context.Context, copies []memberCopy) (memberTrackProjection, error) {
	type field struct {
		raw      json.RawMessage
		priority int
	}
	fields := make(map[string]field)
	groups := make(map[string]memberGroup)
	for _, copy := range copies {
		if err := ctx.Err(); err != nil {
			return memberTrackProjection{}, err
		}
		addFolderGroups(groups, copy.source, copy.relative)
		values := make(map[string]json.RawMessage)
		if err := json.Unmarshal([]byte(copy.metadata), &values); err != nil {
			return memberTrackProjection{}, err
		}
		for name, value := range values {
			var origin struct{ Source string }
			if err := json.Unmarshal(value, &origin); err != nil {
				return memberTrackProjection{}, err
			}
			priority := 3
			switch origin.Source {
			case "sidecar":
				priority = 1
			case "embedded":
				priority = 2
			}
			if old, ok := fields[name]; !ok || priority < old.priority {
				fields[name] = field{value, priority}
			}
		}
	}
	values := make(map[string]json.RawMessage, len(fields))
	for name, field := range fields {
		values[name] = field.raw
	}
	raw, err := json.Marshal(values)
	if err != nil {
		return memberTrackProjection{}, err
	}
	var meta trackMetadata
	if err := json.Unmarshal(raw, &meta); err != nil {
		return memberTrackProjection{}, err
	}
	addMetadataGroups(groups, meta)
	return prepareMemberTrack(string(raw), len(copies), meta, groups)
}

type memberGroup struct {
	kind         string
	Name         string   `json:"name"`
	ArtistNames  []string `json:"albumArtists,omitempty"`
	SourceAlias  *string  `json:"sourceAlias,omitempty"`
	RelativePath *string  `json:"relativePath,omitempty"`
	ParentID     *string  `json:"parentId,omitempty"`
}

func groupID(kind string, parts ...string) string {
	payload, _ := json.Marshal(parts)
	return digestBytes(append([]byte(kind+":"), payload...))
}

func addMetadataGroups(groups map[string]memberGroup, m trackMetadata) {
	if m.Artists != nil {
		for _, name := range m.Artists.Value {
			groups[groupID("artist", name)] = memberGroup{kind: "artist", Name: name}
		}
	}
	if m.Genre != nil {
		name := m.Genre.Value
		groups[groupID("genre", name)] = memberGroup{kind: "genre", Name: name}
	}
	if m.Album != nil {
		name := m.Album.Value
		var artists []string
		if m.AlbumArtists != nil {
			artists = append(artists, m.AlbumArtists.Value...)
			sort.Strings(artists)
		}
		groups[groupID("album", append([]string{name}, artists...)...)] = memberGroup{kind: "album", Name: name, ArtistNames: artists}
	}
}

func addFolderGroups(groups map[string]memberGroup, source, relative string) {
	if !fs.ValidPath(relative) || strings.ContainsAny(relative, "\\\x00") {
		return
	}
	alias := "source-" + source
	if source == "managed-uploads" {
		alias = "uploads"
	}
	dir := path.Dir(relative)
	var dirs []string
	for ; dir != "."; dir = path.Dir(dir) {
		dirs = append(dirs, dir)
	}
	dirs = append(dirs, "")
	var parent *string
	for i := len(dirs) - 1; i >= 0; i-- {
		dir := dirs[i]
		id := groupID("folder", source, dir)
		name := alias
		if dir != "" {
			name = path.Base(dir)
		}
		groups[id] = memberGroup{kind: "folder", Name: name, SourceAlias: &alias, RelativePath: &dir, ParentID: parent}
		parent = &id
	}
}

type memberTrackProjection struct {
	track  queries.InsertMemberTrackParams
	tokens string
	groups []queries.InsertMemberGroupParams
}

func prepareMemberTrack(raw string, copies int, m trackMetadata, groups map[string]memberGroup) (memberTrackProjection, error) {
	// 正常序号在正整数范围内。缺失序号排在范围之外。
	const unknownSequence = 1 << 31
	p := memberTrackProjection{
		track: queries.InsertMemberTrackParams{
			SortName: strings.ToLower(m.Title.Value), Disc: unknownSequence, TrackNo: unknownSequence,
			Copies: int64(copies), Metadata: raw,
		},
	}
	if m.Disc != nil && m.Disc.Value > 0 {
		p.track.Disc = m.Disc.Value
	}
	if m.Track != nil && m.Track.Value > 0 {
		p.track.TrackNo = m.Track.Value
	}
	if m.Cover != nil {
		p.track.CoverID = m.Cover.Value
	}
	p.tokens, p.track.RankFields, p.track.PinyinFields, p.track.TitleSearch = searchDocument(m)
	for group, item := range groups {
		metadata, err := json.Marshal(item)
		if err != nil {
			return memberTrackProjection{}, err
		}
		var parent string
		if item.ParentID != nil {
			parent = *item.ParentID
		}
		p.groups = append(p.groups, queries.InsertMemberGroupParams{
			ID: group, Kind: item.kind, SortName: strings.ToLower(item.Name), ParentID: parent, Metadata: string(metadata),
		})
	}
	return p, nil
}

func (p *memberTrackProjection) write(ctx context.Context, tx *sql.Tx, id string) error {
	q := queries.New(tx)
	p.track.ID = id
	seq, err := q.InsertMemberTrack(ctx, p.track)
	if err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO member_catalog_fts(rowid,tokens) VALUES(?,?)", seq, p.tokens); err != nil {
		return err
	}
	for _, group := range p.groups {
		if err := q.InsertMemberGroup(ctx, group); err != nil {
			return err
		}
		if err := q.InsertMemberMembership(ctx, queries.InsertMemberMembershipParams{TrackID: id, GroupID: group.ID}); err != nil {
			return err
		}
	}
	return nil
}
