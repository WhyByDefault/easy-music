package favorites_test

import (
	"context"
	"database/sql"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/yongchangsong/easy-music/server/internal/auth"
	"github.com/yongchangsong/easy-music/server/internal/catalogscan"
	"github.com/yongchangsong/easy-music/server/internal/contract"
	"github.com/yongchangsong/easy-music/server/internal/favorites"
	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playhistory"
)

func v7() []platform.Migration {
	return append(auth.Migrations(), catalogscan.ScanMigration(), catalogscan.AvailabilityMigration(),
		catalogscan.UploadMigration(), catalogscan.MemberCatalogMigration(), playhistory.Migration())
}

func openStore(t *testing.T, path string, migrations []platform.Migration) *platform.Store {
	t.Helper()
	store, err := platform.OpenStore(context.Background(), platform.StoreOptions{Path: path, Migrations: migrations})
	if err != nil {
		t.Fatalf("打开隔离库: %v", err)
	}
	return store
}

func closeStore(t *testing.T, store *platform.Store) {
	t.Helper()
	if err := store.Close(context.Background()); err != nil {
		t.Errorf("关闭隔离库: %v", err)
	}
}

func writeFixture(t *testing.T, store *platform.Store, query string, args ...any) {
	t.Helper()
	err := store.WriteTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, query, args...)
		return err
	})
	if err != nil {
		t.Fatalf("写入合成夹具: %v", err)
	}
}

func TestFavoriteMigrationUpgradeAndRollback(t *testing.T) {
	path := filepath.Join(t.TempDir(), "easymusic.db")
	previous := openStore(t, path, v7())
	existing := strings.Repeat("a", 64)
	writeFixture(t, previous, "INSERT INTO catalog_tracks(id) VALUES(?)", existing)
	closeStore(t, previous)

	current := openStore(t, path, append(v7(), favorites.Migration()))
	if current.SchemaVersion() != 8 {
		t.Fatalf("升级后版本 = %d，预期 8", current.SchemaVersion())
	}
	snapshotPath := current.LastPreUpgradeSnapshot()
	snapshot, err := os.Stat(snapshotPath)
	if err != nil || snapshot.Mode().Perm() != 0o600 {
		t.Fatalf("升级前备份不可读或权限异常: %v", err)
	}
	oldBinary, err := platform.OpenStore(context.Background(), platform.StoreOptions{Path: path, Migrations: v7()})
	if err == nil {
		closeStore(t, oldBinary)
		t.Fatal("v7 程序不得接受 v8 数据库")
	}
	backup := openStore(t, snapshotPath, v7())
	defer closeStore(t, backup)

	checkTrack := func(store *platform.Store) {
		t.Helper()
		var id, integrity string
		err := store.ReadTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
			if err := tx.QueryRowContext(ctx, "SELECT id FROM catalog_tracks").Scan(&id); err != nil {
				return err
			}
			return tx.QueryRowContext(ctx, "PRAGMA integrity_check").Scan(&integrity)
		})
		if err != nil || id != existing || integrity != "ok" {
			t.Fatalf("曲库回读或完整性异常: %q %q %v", id, integrity, err)
		}
	}
	checkTrack(current)
	checkTrack(backup)
	// 仅对隔离测试库演练下行脚本。实际部署回退配对备份与旧程序。
	writeFixture(t, current, favorites.Migration().DownSQL+"\nDELETE FROM schema_migrations WHERE version=8;\nPRAGMA user_version=7;")
	closeStore(t, current)
	rolledBack := openStore(t, path, v7())
	defer closeStore(t, rolledBack)
	checkTrack(rolledBack)
	err = rolledBack.ReadTx(context.Background(), func(ctx context.Context, tx *sql.Tx) error {
		var count int
		err := tx.QueryRowContext(ctx, "SELECT count(*) FROM sqlite_schema WHERE name='member_favorites'").Scan(&count)
		if count != 0 {
			t.Errorf("下行后仍有收藏表")
		}
		return err
	})
	if err != nil {
		t.Fatal(err)
	}
}

const endpoint = "/v1/library/favorites"

func TestFavoriteHTTPAcrossDevicesAndMembers(t *testing.T) {
	dir := t.TempDir()
	ctx := context.Background()
	store := openStore(t, filepath.Join(dir, "easymusic.db"), append(v7(), favorites.Migration()))
	defer closeStore(t, store)
	authSvc, err := auth.NewService(ctx, auth.ServiceOptions{
		Store: store, DataDir: dir, BootstrapToken: "synthetic-test-setup-123456",
	})
	if err != nil {
		t.Fatal(err)
	}
	admin, err := authSvc.BootstrapAdmin(ctx, auth.BootstrapInput{
		SetupToken: "synthetic-test-setup-123456", Username: "admin",
		Password: "SyntheticAdmin-12345!", Transport: auth.TransportBearer,
	})
	if err != nil {
		t.Fatal(err)
	}
	authHTTP := auth.NewHTTPHandlers(auth.HTTPOptions{Service: authSvc, CookieSecure: "never"})
	handler := platform.NewHTTPHandler(platform.HTTPOptions{
		DataDir: dir, DBDir: dir, Store: store,
		Register: func(mux *http.ServeMux) {
			authHTTP.Register(mux)
			favorites.NewService(store).Register(mux, authHTTP.RequireAuth)
		},
	})
	call := func(method, path, token, body string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(method, path, strings.NewReader(body))
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		if body != "" {
			req.Header.Set("Content-Type", "application/json")
		}
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec
	}
	must := func(method, path, token, body string, status int) *httptest.ResponseRecorder {
		t.Helper()
		rec := call(method, path, token, body)
		if rec.Code != status {
			t.Fatalf("%s %s = %d, 预期 %d: %s", method, path, rec.Code, status, rec.Body)
		}
		if rec.Header().Get("Cache-Control") != "no-store" || rec.Header().Get("X-Request-Id") == "" {
			t.Fatal("缺少保存策略或追踪标识")
		}
		return rec
	}

	must(http.MethodPost, "/v1/admin/members", admin.AccessToken,
		`{"username":"alice","password":"SyntheticMember-12345!","displayName":"Alice","role":"member"}`, http.StatusCreated)
	login := func(transport, device string) *auth.IssuedSession {
		t.Helper()
		result, err := authSvc.Login(ctx, auth.LoginInput{
			Username: "alice", Password: "SyntheticMember-12345!", Transport: transport, DeviceName: device,
		})
		if err != nil {
			t.Fatal(err)
		}
		return result
	}
	first := login(auth.TransportBearer, "device 1")
	second := login(auth.TransportBearer, "device 2")
	browser := login(auth.TransportCookie, "browser")
	firstTrack, secondTrack, unknown := strings.Repeat("1", 64), strings.Repeat("2", 64), strings.Repeat("3", 64)
	writeFixture(t, store, `
INSERT INTO catalog_sources(id,path,identity,probe,probe_digest) VALUES('fixture','/fixture','fixture','{}','fixture');
INSERT INTO catalog_tracks(id) VALUES(?1),(?2);
INSERT INTO catalog_copies(source_id,path,file_key,digest,track_id,embedded,metadata) VALUES
    ('fixture','one','one','one',?1,'{}', '{"title":{"value":"Spring","source":"embedded"},"artists":{"value":["Fixture"],"source":"embedded"}}'),
    ('fixture','two','two','two',?2,'{}', '{"title":{"value":"Summer","source":"embedded"}}');`, firstTrack, secondTrack)

	must(http.MethodGet, endpoint, "", "", http.StatusUnauthorized)
	must(http.MethodPut, endpoint+"/"+firstTrack, "", "", http.StatusUnauthorized)
	must(http.MethodGet, endpoint+"?userId=alice", admin.AccessToken, "", http.StatusBadRequest)
	must(http.MethodPut, endpoint+"/"+firstTrack+"?userId=alice", admin.AccessToken, "", http.StatusBadRequest)
	must(http.MethodPut, endpoint+"/"+firstTrack, first.AccessToken, `{"userId":"admin"}`, http.StatusBadRequest)
	must(http.MethodPut, endpoint+"/"+unknown, first.AccessToken, "", http.StatusNotFound)
	cookieReq := func(csrf string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPut, "http://127.0.0.1"+endpoint+"/"+firstTrack, nil)
		req.AddCookie(&http.Cookie{Name: "em_session", Value: browser.AccessToken})
		req.Header.Set("Origin", "http://127.0.0.1")
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("X-CSRF-Token", csrf)
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec
	}
	if rejected, accepted := cookieReq(""), cookieReq(browser.CSRFToken); rejected.Code != http.StatusForbidden || accepted.Code != http.StatusNoContent {
		t.Fatalf("Cookie 写入必须经过同源 CSRF 校验，收到 %d 和 %d", rejected.Code, accepted.Code)
	}

	var writers sync.WaitGroup
	for range 6 {
		writers.Go(func() {
			if got := call(http.MethodPut, endpoint+"/"+firstTrack, first.AccessToken, "").Code; got != http.StatusNoContent {
				t.Errorf("并发幂等写入状态 = %d", got)
			}
		})
	}
	writers.Wait()
	must(http.MethodPut, endpoint+"/"+secondTrack, first.AccessToken, "", http.StatusNoContent)

	list := func(token, query string) contract.FavoritePage {
		t.Helper()
		rec := must(http.MethodGet, endpoint+query, token, "", http.StatusOK)
		var result contract.FavoritePage
		if err := json.Unmarshal(rec.Body.Bytes(), &result); err != nil {
			t.Fatal(err)
		}
		if result.Items == nil {
			t.Fatal("空页应返回空数组")
		}
		return result
	}
	page1 := list(second.AccessToken, "?limit=1")
	if len(page1.Items) != 1 || page1.Items[0].TrackID != firstTrack || page1.Items[0].Title != "Spring" || page1.NextCursor == nil {
		t.Fatalf("第二设备第一页错误: %+v", page1)
	}
	page2 := list(second.AccessToken, "?limit=1&cursor="+*page1.NextCursor)
	if len(page2.Items) != 1 || page2.Items[0].TrackID != secondTrack || page2.NextCursor != nil {
		t.Fatalf("第二设备末页错误: %+v", page2)
	}
	if len(list(admin.AccessToken, "").Items) != 0 || len(list(admin.AccessToken, "?cursor="+*page1.NextCursor).Items) != 0 {
		t.Fatal("管理员和其他账号不得读取个人收藏")
	}

	writeFixture(t, store, `
INSERT INTO catalog_track_overrides(track_id,delisted,delisted_at) VALUES(?1,1,'2026-01-01T10:00:00Z');
DELETE FROM catalog_copies WHERE track_id=?1;`, firstTrack)
	marked := list(second.AccessToken, "").Items[0]
	if marked.Status != "delisted" || marked.Title != "Spring" || marked.Artist != "Fixture" {
		t.Fatalf("明确下架后应保留收藏标记和名称: %+v", marked)
	}
	must(http.MethodPut, endpoint+"/"+firstTrack, second.AccessToken, "", http.StatusNoContent)
	must(http.MethodPut, endpoint+"/"+firstTrack, admin.AccessToken, "", http.StatusConflict)
	must(http.MethodDelete, endpoint+"/"+firstTrack, admin.AccessToken, "", http.StatusNoContent)
	if len(list(second.AccessToken, "").Items) != 2 {
		t.Fatal("其他账号移除不得影响收藏所有人")
	}
	for range 2 {
		rec := must(http.MethodDelete, endpoint+"/"+firstTrack, first.AccessToken, "", http.StatusNoContent)
		if rec.Body.Len() != 0 {
			t.Fatal("204 应为空体")
		}
	}
	if len(list(second.AccessToken, "").Items) != 1 {
		t.Fatal("第二设备应能读取移除结果")
	}
}
