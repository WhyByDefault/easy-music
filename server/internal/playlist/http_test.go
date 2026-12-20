package playlist_test

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playhistory"
	"github.com/yongchangsong/easy-music/server/internal/playlist"
)

const playlistsPath = "/v1/library/playlists"

var (
	trackA = strings.Repeat("a", 64)
	trackB = strings.Repeat("b", 64)
	trackC = strings.Repeat("c", 64)
)

func baseline() []platform.Migration {
	return append(auth.Migrations(), catalogscan.ScanMigration(), catalogscan.AvailabilityMigration(),
		catalogscan.UploadMigration(), catalogscan.MemberCatalogMigration(), playhistory.Migration(),
		platform.Migration{
			Version: 8, Module: "playlist_test", Name: "008_playlist_test_baseline",
			UpSQL:   "CREATE TABLE playlist_test_baseline (n INTEGER NOT NULL) STRICT;",
			DownSQL: "DROP TABLE playlist_test_baseline;",
		},
	)
}

func openStore(t *testing.T, path string, migrations []platform.Migration) *platform.Store {
	t.Helper()
	store, err := platform.OpenStore(context.Background(), platform.StoreOptions{Path: path, Migrations: migrations})
	if err != nil {
		t.Fatalf("打开隔离数据库: %v", err)
	}
	t.Cleanup(func() { _ = store.Close(context.Background()) })
	return store
}

type fixture struct {
	handler                  http.Handler
	store                    *platform.Store
	auth                     *auth.Service
	owner, subscriber, admin string
}

func setup(t *testing.T) fixture {
	t.Helper()
	ctx := context.Background()
	dir := t.TempDir()
	store := openStore(t, filepath.Join(dir, "easymusic.db"), append(baseline(), playlist.Migrations()...))
	const setupToken = "isolate-playlist-setup-token"
	service, err := auth.NewService(ctx, auth.ServiceOptions{Store: store, DataDir: dir, BootstrapToken: setupToken})
	if err != nil {
		t.Fatal(err)
	}
	issued, err := service.BootstrapAdmin(ctx, auth.BootstrapInput{
		SetupToken: setupToken, Username: "playlist-admin", Password: "IsolatePlaylistTest!456", Transport: auth.TransportBearer,
	})
	if err != nil {
		t.Fatal(err)
	}
	middleware := auth.NewHTTPHandlers(auth.HTTPOptions{Service: service, CookieSecure: "never"})
	handler := platform.NewHTTPHandler(platform.HTTPOptions{
		Store: store, DataDir: dir, DBDir: dir,
		Register: func(mux *http.ServeMux) {
			middleware.Register(mux)
			playlist.NewService(store).Register(mux, middleware.RequireAuth, middleware.RequireMemberUpload)
		},
	})
	createMember := func(name string) string {
		t.Helper()
		body, err := json.Marshal(map[string]string{"username": name, "password": "IsolatePlaylistTest!456", "role": "member"})
		if err != nil {
			t.Fatal(err)
		}
		expect(t, request(handler, "POST", "/v1/admin/members", issued.AccessToken, body, "application/json"), 201)
		login, err := service.Login(ctx, auth.LoginInput{
			Username: name, Password: "IsolatePlaylistTest!456", Transport: auth.TransportBearer,
		})
		if err != nil {
			t.Fatal(err)
		}
		return login.AccessToken
	}
	owner := createMember("playlist-owner")
	subscriber := createMember("playlist-reader")
	if err := store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `
INSERT INTO catalog_sources(id,path,identity,probe,probe_digest) VALUES ('asset-source','/isolated','source-id','{}','fixture');
INSERT INTO catalog_tracks(id) VALUES(?1),(?2),(?3);
INSERT INTO catalog_copies(source_id,path,file_key,digest,track_id,embedded,metadata) VALUES
('asset-source','first.wav','first','fixture',?1,'{}','{"title":{"value":"第一首"},"artists":{"value":["作者"]}}'),
('asset-source','second.wav','second','fixture',?2,'{}','{"title":{"value":"第二首"}}'),
('asset-source','third.wav','third','fixture',?3,'{}','{"title":{"value":"第三首"}}');`, trackA, trackB, trackC)
		return err
	}); err != nil {
		t.Fatal(err)
	}
	return fixture{handler, store, service, owner, subscriber, issued.AccessToken}
}

func request(h http.Handler, method, path, token string, body []byte, mediaType string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, "http://127.0.0.1"+path, bytes.NewReader(body))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	if mediaType != "" {
		req.Header.Set("Content-Type", mediaType)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func expect(t *testing.T, response *httptest.ResponseRecorder, status int) *httptest.ResponseRecorder {
	t.Helper()
	if response.Code != status {
		t.Fatalf("HTTP %d，预期 %d：%s", response.Code, status, response.Body.String())
	}
	if response.Header().Get("X-Request-Id") == "" || response.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("缺少标准响应头")
	}
	return response
}

func decode[T any](t *testing.T, response *httptest.ResponseRecorder) T {
	t.Helper()
	var out T
	if err := json.Unmarshal(response.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	return out
}

func editJSON(t *testing.T, version int64, title string, public bool, tracks ...string) []byte {
	t.Helper()
	if tracks == nil {
		tracks = []string{}
	}
	out, err := json.Marshal(contract.PlaylistUpdate{
		Version: version, Title: title, Description: "合成测试歌单", Public: public, TrackIds: tracks,
	})
	if err != nil {
		t.Fatal(err)
	}
	return out
}

func create(t *testing.T, f fixture, title string) contract.PlaylistDetail {
	t.Helper()
	body, err := json.Marshal(contract.PlaylistCreate{Title: title, Description: "开发测试"})
	if err != nil {
		t.Fatal(err)
	}
	return decode[contract.PlaylistDetail](t, expect(t, request(f.handler, "POST", playlistsPath, f.owner, body, "application/json"), 201))
}

func TestPrivateVersionBatchAndDelisted(t *testing.T) {
	f := setup(t)
	p := create(t, f, "原始")
	path := playlistsPath + "/" + p.Playlist.ID
	if p.Playlist.Public || !p.Playlist.Owned || p.Playlist.Version != 1 || p.Tracks == nil {
		t.Fatalf("新建默认状态错误: %+v", p)
	}
	expect(t, request(f.handler, "GET", path, "", nil, ""), 401)
	for _, token := range []string{f.subscriber, f.admin} {
		expect(t, request(f.handler, "GET", path, token, nil, ""), 404)
		expect(t, request(f.handler, "PUT", path, token, editJSON(t, 1, "越权", true), "application/json"), 404)
		expect(t, request(f.handler, "DELETE", path+"?version=1", token, nil, ""), 404)
	}
	expect(t, request(f.handler, "POST", playlistsPath, f.owner, []byte(`{"title":"缺少说明"}`), "application/json"), 400)
	updated := decode[contract.PlaylistDetail](t, expect(t,
		request(f.handler, "PUT", path, f.owner, editJSON(t, 1, "新版", false, trackB, trackA), "application/json"), 200))
	if updated.Playlist.Version != 2 || len(updated.Tracks) != 2 || updated.Tracks[0].TrackID != trackB ||
		updated.Tracks[1].Title != "第一首" || updated.Tracks[1].Artist != "作者" {
		t.Fatalf("批量顺序和元数据错误: %+v", updated)
	}
	conflict := decode[contract.Problem](t, expect(t, request(f.handler, "PUT", path, f.owner,
		editJSON(t, 1, "过期编辑", true, trackC), "application/json"), 409))
	if conflict.Code != "playlist_version_conflict" {
		t.Fatalf("过期编辑返回错误: %+v", conflict)
	}
	if err := f.store.WriteTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `INSERT INTO catalog_track_overrides(track_id, delisted, delisted_at)
VALUES(?1,1,'2026-01-01T00:00:00Z'),(?2,1,'2026-01-01T00:00:00Z')`, trackA, trackC)
		return err
	}); err != nil {
		t.Fatal(err)
	}
	expect(t, request(f.handler, "PUT", path, f.owner, editJSON(t, 2, "无效写入", true, trackC, trackB), "application/json"), 409)
	current := decode[contract.PlaylistDetail](t, expect(t, request(f.handler, "GET", path, f.owner, nil, ""), 200))
	if current.Playlist.Title != "新版" || current.Playlist.Version != 2 || current.Playlist.Public || current.Tracks[1].Status != "delisted" {
		t.Fatalf("失败事务改变歌单，或下架标记丢失: %+v", current)
	}
	reordered := decode[contract.PlaylistDetail](t, expect(t, request(f.handler, "PUT", path, f.owner,
		editJSON(t, 2, "重新排序", false, trackA, trackB), "application/json"), 200))
	if reordered.Tracks[0].TrackID != trackA || reordered.Tracks[0].Status != "delisted" {
		t.Fatalf("原下架歌曲应能排序: %+v", reordered)
	}
	expect(t, request(f.handler, "DELETE", path+"?version=2", f.owner, nil, ""), 409)
	expect(t, request(f.handler, "DELETE", path+"?version=3", f.owner, nil, ""), 204)
	expect(t, request(f.handler, "GET", path, f.owner, nil, ""), 404)
}

func pngCover(t *testing.T) []byte {
	t.Helper()
	image := image.NewNRGBA(image.Rect(0, 0, 2, 2))
	image.SetNRGBA(0, 0, color.NRGBA{B: 190, A: 255})
	var buffer bytes.Buffer
	if err := png.Encode(&buffer, image); err != nil {
		t.Fatal(err)
	}
	return buffer.Bytes()
}

func TestPublicSubscriptionCopyAndCoverWithdrawal(t *testing.T) {
	f := setup(t)
	source := create(t, f, "公开源")
	path := playlistsPath + "/" + source.Playlist.ID
	cover := pngCover(t)
	expect(t, request(f.handler, "PUT", path+"/cover?version=1", f.owner, []byte("invalid"), "image/png"), 400)
	expect(t, request(f.handler, "PUT", path+"/cover?version=1", f.subscriber, cover, "image/png"), 404)
	cookie, err := f.auth.Login(context.Background(), auth.LoginInput{
		Username: "playlist-owner", Password: "IsolatePlaylistTest!456", Transport: auth.TransportCookie,
	})
	if err != nil {
		t.Fatal(err)
	}
	for _, withCSRF := range []bool{false, true} {
		req := httptest.NewRequest("PUT", "http://127.0.0.1"+path+"/cover?version=1", bytes.NewReader(cover))
		req.Header.Set("Content-Type", "image/png")
		req.Header.Set("Origin", "http://127.0.0.1")
		req.AddCookie(&http.Cookie{Name: "em_session", Value: cookie.AccessToken})
		want := 403
		if withCSRF {
			req.Header.Set("X-CSRF-Token", cookie.CSRFToken)
			want = 200
		}
		rec := httptest.NewRecorder()
		f.handler.ServeHTTP(rec, req)
		expect(t, rec, want)
	}
	expect(t, request(f.handler, "GET", path+"/cover", f.admin, nil, ""), 404)
	expect(t, request(f.handler, "POST", path+"/copy", f.subscriber, nil, ""), 404)
	expect(t, request(f.handler, "PUT", path+"/subscription", f.subscriber, nil, ""), 404)
	expect(t, request(f.handler, "PUT", path, f.owner, editJSON(t, 2, "发布", true, trackA, trackB), "application/json"), 200)
	for range 2 {
		expect(t, request(f.handler, "PUT", path+"/subscription", f.subscriber, nil, ""), 204)
	}
	page := decode[contract.PlaylistPage](t, expect(t, request(f.handler, "GET", playlistsPath, f.subscriber, nil, ""), 200))
	if len(page.Items) != 1 || !page.Items[0].Subscribed || page.Items[0].Owned {
		t.Fatalf("订阅列表未读到唯一关系: %+v", page)
	}
	public := decode[contract.PlaylistPage](t, expect(t, request(f.handler, "GET", "/v1/library/public-playlists", f.subscriber, nil, ""), 200))
	if len(public.Items) != 1 || public.Items[0].ID != source.Playlist.ID {
		t.Fatalf("公开列表错误: %+v", public)
	}
	coverResponse := expect(t, request(f.handler, "GET", path+"/cover", f.subscriber, nil, ""), 200)
	if coverResponse.Header().Get("Content-Type") != "image/png" || !bytes.Equal(coverResponse.Body.Bytes(), cover) {
		t.Fatal("公开封面回读错误")
	}
	copied := decode[contract.PlaylistDetail](t, expect(t, request(f.handler, "POST", path+"/copy", f.subscriber, nil, ""), 201))
	if copied.Playlist.Public || !copied.Playlist.Owned || !copied.Playlist.HasCover ||
		copied.Playlist.ID == source.Playlist.ID || len(copied.Tracks) != 2 || copied.Tracks[0].TrackID != trackA {
		t.Fatalf("复制未保留独立私有快照: %+v", copied)
	}
	copyPath := playlistsPath + "/" + copied.Playlist.ID
	expect(t, request(f.handler, "GET", copyPath+"/cover", f.owner, nil, ""), 404)
	expect(t, request(f.handler, "PUT", path, f.owner, editJSON(t, 3, "公开修订", true, trackC), "application/json"), 200)
	updated := decode[contract.PlaylistDetail](t, expect(t, request(f.handler, "GET", path, f.subscriber, nil, ""), 200))
	if updated.Playlist.Title != "公开修订" || len(updated.Tracks) != 1 || !updated.Playlist.Subscribed {
		t.Fatalf("订阅未跟随公开修订: %+v", updated)
	}
	expect(t, request(f.handler, "PUT", path, f.owner, editJSON(t, 4, "重新设私密", false, trackC), "application/json"), 200)
	expect(t, request(f.handler, "GET", path, f.subscriber, nil, ""), 404)
	expect(t, request(f.handler, "GET", path+"/cover", f.subscriber, nil, ""), 404)
	expect(t, request(f.handler, "PUT", path, f.owner, editJSON(t, 5, "重新公开", true, trackC), "application/json"), 200)
	noFollow := decode[contract.PlaylistDetail](t, expect(t, request(f.handler, "GET", path, f.subscriber, nil, ""), 200))
	if noFollow.Playlist.Subscribed {
		t.Fatal("重新公开不应恢复旧订阅")
	}
	expect(t, request(f.handler, "PUT", path+"/subscription", f.subscriber, nil, ""), 204)
	expect(t, request(f.handler, "DELETE", path+"/cover?version=6", f.owner, nil, ""), 200)
	expect(t, request(f.handler, "GET", path+"/cover", f.subscriber, nil, ""), 404)
	expect(t, request(f.handler, "DELETE", path+"?version=7", f.owner, nil, ""), 204)
	copyCover := expect(t, request(f.handler, "GET", copyPath+"/cover", f.subscriber, nil, ""), 200)
	if !bytes.Equal(copyCover.Body.Bytes(), cover) {
		t.Fatal("删除原歌单或封面影响了独立副本")
	}
	page = decode[contract.PlaylistPage](t, expect(t, request(f.handler, "GET", playlistsPath, f.subscriber, nil, ""), 200))
	if len(page.Items) != 1 || page.Items[0].ID != copied.Playlist.ID || page.Items[0].Subscribed {
		t.Fatalf("删除原歌单后只有个人副本可见: %+v", page)
	}
}

func TestConcurrentVersionsAndPagination(t *testing.T) {
	f := setup(t)
	path := playlistsPath + "/" + create(t, f, "并发").Playlist.ID
	var workers sync.WaitGroup
	results := make(chan int, 2)
	body := editJSON(t, 1, "并发候选", false, trackA)
	for range 2 {
		workers.Go(func() {
			results <- request(f.handler, "PUT", path, f.owner, body, "application/json").Code
		})
	}
	workers.Wait()
	first, second := <-results, <-results
	if first+second != 609 || first == second || (first != 200 && second != 200) {
		t.Fatalf("并发同版本仅允许一次提交: %d、%d", first, second)
	}
	create(t, f, "另一张")
	page := decode[contract.PlaylistPage](t, expect(t, request(f.handler, "GET", playlistsPath+"?limit=1", f.owner, nil, ""), 200))
	if len(page.Items) != 1 || page.NextCursor == nil {
		t.Fatalf("第一页缺少游标: %+v", page)
	}
	tail := decode[contract.PlaylistPage](t, expect(t, request(f.handler, "GET", fmt.Sprintf("%s?limit=1&cursor=%s", playlistsPath, *page.NextCursor), f.owner, nil, ""), 200))
	if len(tail.Items) != 1 || tail.Items[0].ID == page.Items[0].ID || tail.NextCursor != nil {
		t.Fatalf("末页存在漏重: %+v", tail)
	}
}
