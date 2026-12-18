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

	"github.com/yongchangsong/easy-music/server/internal/platform"
)

//go:embed sql/005_member_catalog.up.sql
var memberCatalogUp string

//go:embed sql/005_member_catalog.down.sql
var memberCatalogDown string

func MemberCatalogMigration() platform.Migration {
	return platform.Migration{Version: 5, Module: "catalogscan", Name: "005_member_catalog", UpSQL: memberCatalogUp, DownSQL: memberCatalogDown}
}

type MemberCatalog struct {
	store      *platform.Store
	cursorKey  [32]byte
	rebuilding chan struct{}
}

func NewMemberCatalog(store *platform.Store) *MemberCatalog {
	c := &MemberCatalog{store: store, rebuilding: make(chan struct{}, 1)}
	rand.Read(c.cursorKey[:])
	return c
}

const catalogBatchSize = 128

var errUnprojectedCatalog = errors.New("曲库投影尚未同步")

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
			return err
		}
		if err := c.store.WriteTx(syncCtx, func(ctx context.Context, tx *sql.Tx) error {
			_, err := projectCatalogBatch(ctx, tx)
			return err
		}); err != nil {
			return err
		}
	}
}

type memberCopy struct {
	source, relative, metadata string
}

func projectCatalogBatch(ctx context.Context, tx *sql.Tx) (int64, error) {
	rows, err := tx.QueryContext(ctx, `WITH picked AS (
		SELECT track_id FROM member_catalog_pending ORDER BY track_id LIMIT ?
	)
	SELECT p.track_id,c.source_id,c.path,c.metadata FROM picked p
	LEFT JOIN catalog_copies c ON c.track_id=p.track_id AND NOT EXISTS(
		SELECT 1 FROM catalog_track_overrides WHERE track_id=p.track_id AND delisted=1
	)
	ORDER BY p.track_id,c.source_id,c.path`, catalogBatchSize)
	if err != nil {
		return 0, err
	}
	var ids []string
	batch := make(map[string][]memberCopy)
	for rows.Next() {
		var id string
		var source, relative, metadata sql.NullString
		if err := rows.Scan(&id, &source, &relative, &metadata); err != nil {
			rows.Close()
			return 0, err
		}
		if len(ids) == 0 || id != ids[len(ids)-1] {
			ids = append(ids, id)
		}
		if source.Valid {
			batch[id] = append(batch[id], memberCopy{source.String, relative.String, metadata.String})
		}
	}
	if err := errors.Join(rows.Err(), rows.Close()); err != nil {
		return 0, err
	}
	if len(ids) == 0 {
		return 0, nil
	}
	encoded, err := json.Marshal(ids)
	if err != nil {
		return 0, err
	}
	picked := string(encoded)
	for _, statement := range []string{
		"DELETE FROM member_catalog_fts WHERE rowid IN (SELECT seq FROM member_catalog_tracks WHERE id IN (SELECT value FROM json_each(?)))",
		"DELETE FROM member_catalog_tracks WHERE id IN (SELECT value FROM json_each(?))",
		"DELETE FROM member_catalog_pending WHERE track_id IN (SELECT value FROM json_each(?))",
	} {
		if _, err := tx.ExecContext(ctx, statement, picked); err != nil {
			return 0, err
		}
	}
	for _, id := range ids {
		if copies := batch[id]; len(copies) > 0 {
			if err := projectMemberTrack(ctx, tx, id, copies); err != nil {
				return 0, err
			}
		}
	}
	_, err = tx.ExecContext(ctx, "UPDATE member_catalog_revision SET revision=revision+1")
	return int64(len(ids)), err
}

// 各字段仍按扫描契约的来源优先级选择。副本按来源和相对名打破平局。
func projectMemberTrack(ctx context.Context, tx *sql.Tx, id string, copies []memberCopy) error {
	type field struct {
		raw      json.RawMessage
		priority int
	}
	fields := make(map[string]field)
	groups := make(map[string]memberGroup)
	for _, copy := range copies {
		addFolderGroups(groups, copy.source, copy.relative)
		values := make(map[string]json.RawMessage)
		if err := json.Unmarshal([]byte(copy.metadata), &values); err != nil {
			return err
		}
		for name, value := range values {
			var origin struct{ Source string }
			if err := json.Unmarshal(value, &origin); err != nil {
				return err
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
		return err
	}
	var meta trackMetadata
	if err := json.Unmarshal(raw, &meta); err != nil {
		return err
	}
	addMetadataGroups(groups, meta)
	return writeMemberTrack(ctx, tx, id, string(raw), len(copies), meta, groups)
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

func writeMemberTrack(ctx context.Context, tx *sql.Tx, id, raw string, copies int, m trackMetadata, groups map[string]memberGroup) error {
	// 正常序号在正整数范围内。缺失序号排在范围之外。
	const unknownSequence = 1 << 31
	disc, track := int64(unknownSequence), int64(unknownSequence)
	if m.Disc != nil && m.Disc.Value > 0 {
		disc = m.Disc.Value
	}
	if m.Track != nil && m.Track.Value > 0 {
		track = m.Track.Value
	}
	var cover string
	if m.Cover != nil {
		cover = m.Cover.Value
	}
	tokens, rankFields, titleSearch := searchDocument(m)
	result, err := tx.ExecContext(ctx, `INSERT INTO member_catalog_tracks(id,sort_name,disc,track_no,copies,metadata,cover_id,rank_fields,title_search)
		VALUES(?,?,?,?,?,?,?,?,?)`, id, strings.ToLower(m.Title.Value), disc, track, copies, raw, cover, rankFields, titleSearch)
	if err != nil {
		return err
	}
	seq, err := result.LastInsertId()
	if err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO member_catalog_fts(rowid,tokens) VALUES(?,?)", seq, tokens); err != nil {
		return err
	}
	for group, item := range groups {
		metadata, err := json.Marshal(item)
		if err != nil {
			return err
		}
		var parent string
		if item.ParentID != nil {
			parent = *item.ParentID
		}
		if _, err := tx.ExecContext(ctx, `INSERT OR IGNORE INTO member_catalog_groups(id,kind,sort_name,parent_id,metadata)
			VALUES(?,?,?,?,?)`, group, item.kind, strings.ToLower(item.Name), parent, string(metadata)); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "INSERT INTO member_catalog_membership(track_id,group_id) VALUES(?,?)", id, group); err != nil {
			return err
		}
	}
	return nil
}
