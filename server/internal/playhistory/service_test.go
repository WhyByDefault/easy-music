package playhistory_test

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"net/http"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playhistory"
)

const (
	trackA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	trackB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
	trackX = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"
	userA  = "userA_0123456789abcdef"
	userB  = "userB_0123456789abcdef"
)

func openTestService(t *testing.T, nowFn func() time.Time) (*platform.Store, *playhistory.Service) {
	t.Helper()
	ctx := context.Background()
	store, err := platform.OpenStore(ctx, platform.StoreOptions{
		Path:       filepath.Join(t.TempDir(), "easymusic.db"),
		Migrations: v7Migrations(),
	})
	if err != nil {
		t.Fatalf("打开测试库失败: %v", err)
	}
	t.Cleanup(func() { _ = store.Close(ctx) })

	err = store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `
INSERT INTO users(id, username, display_name, role, status, password_hash, auth_version, created_at, updated_at) VALUES
    (?1, 'alice', 'Alice', 'member', 'active', 'hash-a', 1, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z'),
    (?2, 'bob',   'Bob',   'member', 'active', 'hash-b', 1, '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z');
INSERT INTO catalog_tracks(id) VALUES(?3), (?4);`,
			userA, userB, trackA, trackB)
		return err
	})
	if err != nil {
		t.Fatalf("写入测试用户与曲目失败: %v", err)
	}

	svc := playhistory.NewService(playhistory.ServiceOptions{
		Store: store,
		Now:   nowFn,
	})
	return store, svc
}

func assertServiceErr(t *testing.T, err error, wantStatus int, wantCode string) *playhistory.Error {
	t.Helper()
	if err == nil {
		t.Fatalf("预期错误 (%d %s)，实际为 nil", wantStatus, wantCode)
	}
	var he *playhistory.Error
	if !errors.As(err, &he) {
		t.Fatalf("错误类型非 *playhistory.Error: %T (%v)", err, err)
	}
	if he.HTTPStatus != wantStatus || he.Code != wantCode {
		t.Fatalf("错误 = (%d %s)，预期 (%d %s): %+v", he.HTTPStatus, he.Code, wantStatus, wantCode, he)
	}
	return he
}

func TestRecordBatchIdempotencyConflictRollbackAndIsolation(t *testing.T) {
	ctx := context.Background()
	fixedNow := time.Date(2026, 5, 1, 12, 0, 0, 0, time.UTC)
	_, svc := openTestService(t, func() time.Time { return fixedNow })

	// 1. 首次提交 2 条 + 同批内重复（含 .000Z 等价 UTC 时刻）
	res, err := svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-1", TrackID: trackA, PlayedAt: "2026-01-01T10:00:00Z"},
		{EventID: "evt-2", TrackID: trackB, PlayedAt: "2026-01-01T10:05:00.500Z"},
		{EventID: "evt-1", TrackID: trackA, PlayedAt: "2026-01-01T10:00:00.000Z"},
	})
	if err != nil {
		t.Fatalf("首次提交失败: %v", err)
	}
	if res.Accepted != 2 || res.Deduplicated != 1 {
		t.Fatalf("首次提交计数 = %+v，预期 Accepted=2 Deduplicated=1", res)
	}

	// 2. 重放相同事件（.5Z 与 .500Z 等价，+00:00 与 Z 等价归一化）
	res, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-1", TrackID: trackA, PlayedAt: "2026-01-01T10:00:00+00:00"},
		{EventID: "evt-2", TrackID: trackB, PlayedAt: "2026-01-01T10:05:00.5Z"},
	})
	if err != nil {
		t.Fatalf("重放失败: %v", err)
	}
	if res.Accepted != 0 || res.Deduplicated != 2 {
		t.Fatalf("重放计数 = %+v，预期 Accepted=0 Deduplicated=2", res)
	}

	// 2b. 直接使用 +00:00 提交新事件，应成功入账并归一化为 UTC Z 存储
	res, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-utc-offset", TrackID: trackA, PlayedAt: "2026-01-01T10:06:00.250+00:00"},
	})
	if err != nil {
		t.Fatalf("+00:00 新事件提交失败: %v", err)
	}
	if res.Accepted != 1 || res.Deduplicated != 0 {
		t.Fatalf("+00:00 提交计数 = %+v，预期 Accepted=1 Deduplicated=0", res)
	}
	res, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-utc-offset", TrackID: trackA, PlayedAt: "2026-01-01T10:06:00.25Z"},
	})
	if err != nil || res.Accepted != 0 || res.Deduplicated != 1 {
		t.Fatalf("+00:00 与 Z 幂等重放失败: res=%+v err=%v", res, err)
	}

	// 3. 另一成员用完全相同的 eventId 但不同曲目/时刻提交：独立入账，不冲突！
	res, err = svc.RecordBatch(ctx, userB, []playhistory.EventInput{
		{EventID: "evt-1", TrackID: trackB, PlayedAt: "2026-02-02T08:00:00Z"},
	})
	if err != nil {
		t.Fatalf("第二成员同 eventId 提交失败: %v", err)
	}
	if res.Accepted != 1 || res.Deduplicated != 0 {
		t.Fatalf("第二成员提交计数 = %+v，预期 Accepted=1 Deduplicated=0", res)
	}

	// 4. 与已提交事件载荷冲突（不同 trackId 或仅差 1 纳秒）：返回 409 event_conflict 且整批回滚（evt-3 不可落库）
	_, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-3", TrackID: trackA, PlayedAt: "2026-01-01T10:10:00Z"},
		{EventID: "evt-1", TrackID: trackB, PlayedAt: "2026-01-01T10:00:00Z"},
	})
	assertServiceErr(t, err, http.StatusConflict, playhistory.CodeEventConflict)

	_, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-3", TrackID: trackA, PlayedAt: "2026-01-01T10:10:00Z"},
		{EventID: "evt-2", TrackID: trackB, PlayedAt: "2026-01-01T10:05:00.500000001Z"},
	})
	assertServiceErr(t, err, http.StatusConflict, playhistory.CodeEventConflict)

	// 5. 同批内冲突：返回 409 event_conflict 且整批回滚
	_, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-3", TrackID: trackA, PlayedAt: "2026-01-01T10:10:00Z"},
		{EventID: "evt-4", TrackID: trackA, PlayedAt: "2026-01-01T10:11:00Z"},
		{EventID: "evt-4", TrackID: trackB, PlayedAt: "2026-01-01T10:11:00Z"},
	})
	assertServiceErr(t, err, http.StatusConflict, playhistory.CodeEventConflict)

	// 6. 含未知曲目：返回 400 unknown_track 且整批回滚
	_, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "evt-3", TrackID: trackA, PlayedAt: "2026-01-01T10:10:00Z"},
		{EventID: "evt-unknown", TrackID: trackX, PlayedAt: "2026-01-01T10:12:00Z"},
	})
	assertServiceErr(t, err, http.StatusBadRequest, playhistory.CodeUnknownTrack)

	// 7. 字段非法（空批次、>100 条、非法 eventId、非法 trackId、非 UTC Z 时间）：返回 400 validation_error 且整批回滚
	_, err = svc.RecordBatch(ctx, userA, nil)
	assertServiceErr(t, err, http.StatusBadRequest, playhistory.CodeValidationError)

	over := make([]playhistory.EventInput, 101)
	for i := range over {
		over[i] = playhistory.EventInput{EventID: fmt.Sprintf("over-%d", i), TrackID: trackA, PlayedAt: "2026-01-01T10:00:00Z"}
	}
	_, err = svc.RecordBatch(ctx, userA, over)
	assertServiceErr(t, err, http.StatusBadRequest, playhistory.CodeValidationError)

	badCases := []playhistory.EventInput{
		{EventID: "bad id with space", TrackID: trackA, PlayedAt: "2026-01-01T10:10:00Z"},
		{EventID: "evt-bad-track", TrackID: "NOT_HEX", PlayedAt: "2026-01-01T10:10:00Z"},
		{EventID: "evt-bad-tz", TrackID: trackA, PlayedAt: "2026-01-01T18:10:00+08:00"},
		{EventID: "evt-bad-date", TrackID: trackA, PlayedAt: "2026-02-30T10:10:00Z"},
		{EventID: "evt-bad-lower-z", TrackID: trackA, PlayedAt: "2026-01-01T10:10:00z"},
	}
	for _, bad := range badCases {
		_, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
			{EventID: "evt-3", TrackID: trackA, PlayedAt: "2026-01-01T10:10:00Z"},
			bad,
		})
		he := assertServiceErr(t, err, http.StatusBadRequest, playhistory.CodeValidationError)
		if len(he.Fields) == 0 {
			t.Fatalf("非法输入应附带字段级错误: %+v", bad)
		}
	}

	// 验证上述全部失败均完整回滚：userA 仍只有 3 条（含 evt-utc-offset），userB 只有 1 条
	pageA, err := svc.ListEvents(ctx, userA, 20, "")
	if err != nil {
		t.Fatalf("读取 userA 列表失败: %v", err)
	}
	if pageA.Total != 3 || len(pageA.Items) != 3 {
		t.Fatalf("userA 事件数 = (%d, %d)，预期 (3, 3)", pageA.Total, len(pageA.Items))
	}
	if pageA.Items[0].EventID != "evt-utc-offset" || pageA.Items[1].EventID != "evt-2" || pageA.Items[2].EventID != "evt-1" {
		t.Fatalf("userA 排序异常: %+v", pageA.Items)
	}

	pageB, err := svc.ListEvents(ctx, userB, 20, "")
	if err != nil {
		t.Fatalf("读取 userB 列表失败: %v", err)
	}
	if pageB.Total != 1 || len(pageB.Items) != 1 || pageB.Items[0].EventID != "evt-1" || pageB.Items[0].TrackID != trackB {
		t.Fatalf("userB 隔离回读异常: %+v", pageB)
	}
}

func TestDelistWindowPrecisionAndMultiCycleEnforcement(t *testing.T) {
	ctx := context.Background()
	store, svc := openTestService(t, func() time.Time { return time.Date(2026, 6, 1, 0, 0, 0, 0, time.UTC) })

	// 预先提交一条在后续才会被下架的正常事件，验证下架后仍允许幂等重放
	if _, err := svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "pre-committed", TrackID: trackA, PlayedAt: "2026-01-01T09:00:00Z"},
	}); err != nil {
		t.Fatalf("预提交失败: %v", err)
	}

	// 第 1 轮下架：10:00:00.5Z -> 恢复：12:00:00.25Z
	// 第 2 轮下架：14:00:00Z（未恢复）
	// 下架窗口由 catalogscan 在写事务中显式维护，此处通过测试夹具写入历史窗口供 playhistory 只读核验。
	err := store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := tx.ExecContext(ctx,
			`INSERT INTO catalog_track_delist_windows(track_id, delisted_at, restored_at) VALUES
			 (?, '2026-01-01T10:00:00.5Z', '2026-01-01T12:00:00.25Z'),
			 (?, '2026-01-01T14:00:00Z', NULL)`,
			trackA, trackA); err != nil {
			return err
		}
		return nil
	})
	if err != nil {
		t.Fatalf("写入多轮下架状态失败: %v", err)
	}

	// 允许补报：下架前、第 1 轮下架精确时刻、恢复精确时刻、恢复后至二次下架前、二次下架精确时刻
	allowed := []playhistory.EventInput{
		{EventID: "w-before-1", TrackID: trackA, PlayedAt: "2026-01-01T10:00:00.499999999Z"},
		{EventID: "w-exact-delist-1", TrackID: trackA, PlayedAt: "2026-01-01T10:00:00.500Z"},
		{EventID: "w-exact-restore-1", TrackID: trackA, PlayedAt: "2026-01-01T12:00:00.250000000Z"},
		{EventID: "w-between-1-2", TrackID: trackA, PlayedAt: "2026-01-01T13:00:00Z"},
		{EventID: "w-exact-delist-2", TrackID: trackA, PlayedAt: "2026-01-01T14:00:00.000Z"},
	}
	res, err := svc.RecordBatch(ctx, userA, allowed)
	if err != nil {
		t.Fatalf("允许窗口内补报失败: %v", err)
	}
	if res.Accepted != len(allowed) || res.Deduplicated != 0 {
		t.Fatalf("允许窗口计数 = %+v", res)
	}

	// 拒绝新事件：落在第 1 轮下架窗内（即使后来恢复）或第 2 轮下架窗内（含仅晚 1 纳秒），且整批回滚
	rejectedTimes := []string{
		"2026-01-01T10:00:00.500000001Z",
		"2026-01-01T11:00:00Z",
		"2026-01-01T12:00:00.249999999Z",
		"2026-01-01T14:00:00.000000001Z",
		"2026-01-01T15:00:00Z",
	}
	for i, ts := range rejectedTimes {
		_, err := svc.RecordBatch(ctx, userA, []playhistory.EventInput{
			{EventID: fmt.Sprintf("rollback-ok-%d", i), TrackID: trackB, PlayedAt: "2026-01-01T15:00:00Z"},
			{EventID: fmt.Sprintf("blocked-%d", i), TrackID: trackA, PlayedAt: ts},
		})
		assertServiceErr(t, err, http.StatusConflict, playhistory.CodeTrackDelisted)
	}

	// 已提交事件在下架后重放必须幂等放行
	res, err = svc.RecordBatch(ctx, userA, []playhistory.EventInput{
		{EventID: "pre-committed", TrackID: trackA, PlayedAt: "2026-01-01T09:00:00Z"},
		{EventID: "w-between-1-2", TrackID: trackA, PlayedAt: "2026-01-01T13:00:00Z"},
	})
	if err != nil || res.Accepted != 0 || res.Deduplicated != 2 {
		t.Fatalf("下架后重放已提交事件失败: res=%+v err=%v", res, err)
	}

	// 验证所有被拒批次均整批回滚（trackB 的 rollback-ok-* 均未入账）
	page, err := svc.ListEvents(ctx, userA, 50, "")
	if err != nil {
		t.Fatalf("读取列表失败: %v", err)
	}
	if page.Total != int64(1+len(allowed)) {
		t.Fatalf("最终事件总数 = %d，预期 %d", page.Total, 1+len(allowed))
	}
}

func TestListEventsCursorPaginationAndConcurrentRace(t *testing.T) {
	ctx := context.Background()
	_, svc := openTestService(t, nil)

	// 并发提交与重放同一批事件 + 并发读取，验证 -race 零竞态、零重复
	base := time.Date(2026, 3, 1, 0, 0, 0, 0, time.UTC)
	var batch []playhistory.EventInput
	for i := 0; i < 25; i++ {
		// 故意制造相同 playedAt 验证 seq tie-breaker 稳定性
		ts := base.Add(time.Duration(i/3) * time.Second).Format(time.RFC3339Nano)
		batch = append(batch, playhistory.EventInput{
			EventID:  fmt.Sprintf("race-evt-%02d", i),
			TrackID:  trackA,
			PlayedAt: ts,
		})
	}

	var wg sync.WaitGroup
	errCh := make(chan error, 32)
	for g := 0; g < 6; g++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			res, err := svc.RecordBatch(ctx, userA, batch)
			if err != nil {
				errCh <- err
				return
			}
			if res.Accepted+res.Deduplicated != len(batch) {
				errCh <- fmt.Errorf("计数之和异常: %+v", res)
			}
		}()
	}
	for g := 0; g < 4; g++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 5; i++ {
				if _, err := svc.ListEvents(ctx, userA, 5, ""); err != nil {
					errCh <- err
					return
				}
			}
		}()
	}
	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatalf("并发读写出错: %v", err)
	}

	// 键集分页完整遍历（limit=7），核对无漏无重且严格按 (playedAt DESC, seq DESC)
	seen := map[string]bool{}
	var collected []playhistory.EventRecord
	cursor := ""
	for pages := 0; pages < 10; pages++ {
		page, err := svc.ListEvents(ctx, userA, 7, cursor)
		if err != nil {
			t.Fatalf("分页读取失败: %v", err)
		}
		if page.Total != 25 {
			t.Fatalf("total = %d，预期 25", page.Total)
		}
		for _, item := range page.Items {
			if seen[item.EventID] {
				t.Fatalf("分页出现重复事件 %s", item.EventID)
			}
			seen[item.EventID] = true
			collected = append(collected, item)
		}
		if page.NextCursor == "" {
			break
		}
		cursor = page.NextCursor
	}
	if len(collected) != 25 {
		t.Fatalf("分页收集总数 = %d，预期 25", len(collected))
	}
	for i := 1; i < len(collected); i++ {
		if collected[i].PlayedAt.After(collected[i-1].PlayedAt) {
			t.Fatalf("分页顺序错误: %v 排在 %v 之后", collected[i].PlayedAt, collected[i-1].PlayedAt)
		}
	}

	// 非法游标与非法 limit 返回 400 validation_error
	_, err := svc.ListEvents(ctx, userA, 20, "not-a-valid-cursor")
	assertServiceErr(t, err, http.StatusBadRequest, playhistory.CodeValidationError)
	_, err = svc.ListEvents(ctx, userA, 101, "")
	assertServiceErr(t, err, http.StatusBadRequest, playhistory.CodeValidationError)
}
