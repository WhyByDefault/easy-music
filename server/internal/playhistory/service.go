package playhistory

import (
	"context"
	"database/sql"
	"encoding/base64"
	"errors"
	"fmt"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/platform"
	"github.com/yongchangsong/easy-music/server/internal/playhistory/queries"
)

const (
	CodeValidationError = "validation_error"
	CodeUnknownTrack    = "unknown_track"
	CodeEventConflict   = "event_conflict"
	CodeTrackDelisted   = "track_delisted"
	CodeHistoryStorage  = "history_storage"

	maxBatchSize    = 100
	defaultPageSize = 20
	maxPageSize     = 100
	maxCursorLength = 128
)

var (
	eventIDPattern = regexp.MustCompile(`^[A-Za-z0-9._:-]{1,64}$`)
	trackIDPattern = regexp.MustCompile(`^[0-9a-f]{64}$`)
	isoUTCPattern  = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|\+00:00)$`)
)

// EventInput 表示单条待提交播放事件的领域输入。
type EventInput struct {
	EventID  string
	TrackID  string
	PlayedAt string
}

// BatchResult 表示整批原子提交后的入账与去重汇总。
type BatchResult struct {
	Accepted     int
	Deduplicated int
}

// EventRecord 表示已持久化的本人播放事件记录。
type EventRecord struct {
	EventID    string
	TrackID    string
	PlayedAt   time.Time
	ReceivedAt time.Time
}

// EventPage 表示当前成员播放事件的键集分页视图。
type EventPage struct {
	Items      []EventRecord
	NextCursor string
	Total      int64
}

// FieldViolation 描述单个字段或批次项的校验/冲突原因。
type FieldViolation struct {
	Field  string
	Code   string
	Detail string
}

// Error 表示播放事件领域的可诊断业务错误。
type Error struct {
	HTTPStatus int
	Code       string
	Detail     string
	Fields     []FieldViolation
}

func (e *Error) Error() string {
	return e.Detail
}

// ServiceOptions 配置播放事件服务的存储与时钟依赖。
type ServiceOptions struct {
	Store *platform.Store
	Now   func() time.Time
}

// Service 管理按成员隔离的播放事件幂等写入与键集分页回读。
type Service struct {
	store *platform.Store
	now   func() time.Time
}

// NewService 创建播放事件服务实例。
func NewService(opts ServiceOptions) *Service {
	nowFn := opts.Now
	if nowFn == nil {
		nowFn = func() time.Time { return time.Now().UTC() }
	}
	return &Service{
		store: opts.Store,
		now:   nowFn,
	}
}

type parsedEvent struct {
	eventID      string
	trackID      string
	playedAt     time.Time
	playedAtText string
	playedAtSec  int64
	playedAtNsec int64
}

func (p parsedEvent) samePayload(other parsedEvent) bool {
	return p.trackID == other.trackID &&
		p.playedAtSec == other.playedAtSec &&
		p.playedAtNsec == other.playedAtNsec
}

type delistWindow struct {
	delistedAt  time.Time
	hasRestored bool
	restoredAt  time.Time
}

func (w delistWindow) blocks(playedAt time.Time) bool {
	// 下架时刻及以前允许补报；严格晚于下架时刻且在恢复前（或未恢复）的新事件拒绝。
	if !playedAt.After(w.delistedAt) {
		return false
	}
	if !w.hasRestored {
		return true
	}
	return playedAt.Before(w.restoredAt)
}

func parseStrictUTC(raw string) (time.Time, error) {
	if !isoUTCPattern.MatchString(raw) {
		return time.Time{}, errors.New("时间格式必须为严格 ISO 8601 UTC（Z 或 +00:00）格式")
	}
	t, err := time.Parse(time.RFC3339Nano, raw)
	if err != nil {
		return time.Time{}, err
	}
	return t.UTC(), nil
}

// RecordBatch 在单一平台写事务内原子处理 1-100 条成员播放事件，任何非法项或冲突均整批回滚。
func (s *Service) RecordBatch(ctx context.Context, userID string, inputs []EventInput) (BatchResult, error) {
	if strings.TrimSpace(userID) == "" {
		return BatchResult{}, &Error{
			HTTPStatus: http.StatusUnauthorized,
			Code:       "unauthorized",
			Detail:     "需要登录认证",
		}
	}
	if len(inputs) < 1 || len(inputs) > maxBatchSize {
		return BatchResult{}, &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "单批播放事件数量须在 1 到 100 条之间",
			Fields: []FieldViolation{{
				Field:  "events",
				Code:   "out_of_range",
				Detail: "events 数组长度须在 1 到 100 之间",
			}},
		}
	}

	parsed := make([]parsedEvent, len(inputs))
	var violations []FieldViolation
	for i, in := range inputs {
		prefix := fmt.Sprintf("events[%d]", i)
		if !eventIDPattern.MatchString(in.EventID) {
			violations = append(violations, FieldViolation{
				Field:  prefix + ".eventId",
				Code:   "invalid_format",
				Detail: "eventId 须为 1-64 位安全字符（字母、数字及 . _ : -）",
			})
		}
		if !trackIDPattern.MatchString(in.TrackID) {
			violations = append(violations, FieldViolation{
				Field:  prefix + ".trackId",
				Code:   "invalid_format",
				Detail: "trackId 须为 64 位小写十六进制曲目标识",
			})
		}
		t, err := parseStrictUTC(in.PlayedAt)
		if err != nil {
			violations = append(violations, FieldViolation{
				Field:  prefix + ".playedAt",
				Code:   "invalid_format",
				Detail: "playedAt 须为严格 ISO 8601 UTC（Z 或 +00:00）时间",
			})
			continue
		}
		parsed[i] = parsedEvent{
			eventID:      in.EventID,
			trackID:      in.TrackID,
			playedAt:     t,
			playedAtText: t.Format(time.RFC3339Nano),
			playedAtSec:  t.Unix(),
			playedAtNsec: int64(t.Nanosecond()),
		}
	}
	if len(violations) > 0 {
		return BatchResult{}, &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "播放事件批次包含非法字段，已整批拒绝",
			Fields:     violations,
		}
	}

	var result BatchResult
	err := s.store.WriteTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		receivedAt := s.now().UTC().Format(time.RFC3339Nano)
		seen := make(map[string]parsedEvent, len(parsed))
		trackExists := make(map[string]bool)
		windowCache := make(map[string][]delistWindow)

		for i, ev := range parsed {
			fieldPrefix := fmt.Sprintf("events[%d]", i)
			if prev, ok := seen[ev.eventID]; ok {
				if prev.samePayload(ev) {
					result.Deduplicated++
					continue
				}
				return &Error{
					HTTPStatus: http.StatusConflict,
					Code:       CodeEventConflict,
					Detail:     "同一批次内存在相同 eventId 但载荷不同的冲突事件，已整批回滚",
					Fields: []FieldViolation{{
						Field:  fieldPrefix,
						Code:   CodeEventConflict,
						Detail: "与同批次先前的 eventId 载荷不一致",
					}},
				}
			}

			existing, err := q.ReadPlayEvent(ctx, queries.ReadPlayEventParams{
				UserID:  userID,
				EventID: ev.eventID,
			})
			if err == nil {
				if existing.TrackID == ev.trackID &&
					existing.PlayedAtSec == ev.playedAtSec &&
					existing.PlayedAtNsec == ev.playedAtNsec {
					seen[ev.eventID] = ev
					result.Deduplicated++
					continue
				}
				return &Error{
					HTTPStatus: http.StatusConflict,
					Code:       CodeEventConflict,
					Detail:     "事件标识已存在且载荷不一致，已整批回滚",
					Fields: []FieldViolation{{
						Field:  fieldPrefix,
						Code:   CodeEventConflict,
						Detail: "与已记录事件的曲目或播放时间不一致",
					}},
				}
			}
			if !errors.Is(err, sql.ErrNoRows) {
				return err
			}

			// 新事件：先核验曲目是否存在，再按精确 UTC 时刻核验该曲目全部历史下架时间窗。
			exists, cached := trackExists[ev.trackID]
			if !cached {
				exists, err = q.TrackExists(ctx, ev.trackID)
				if err != nil {
					return err
				}
				trackExists[ev.trackID] = exists
			}
			if !exists {
				return &Error{
					HTTPStatus: http.StatusBadRequest,
					Code:       CodeUnknownTrack,
					Detail:     "播放事件包含未知曲目，已整批回滚",
					Fields: []FieldViolation{{
						Field:  fieldPrefix + ".trackId",
						Code:   CodeUnknownTrack,
						Detail: "曲目不存在",
					}},
				}
			}

			windows, cached := windowCache[ev.trackID]
			if !cached {
				rows, err := q.ListTrackDelistWindows(ctx, ev.trackID)
				if err != nil {
					return err
				}
				windows = make([]delistWindow, 0, len(rows))
				for _, row := range rows {
					delistedAt, err := time.Parse(time.RFC3339Nano, row.DelistedAt)
					if err != nil {
						return fmt.Errorf("解析曲目下架时间失败: %w", err)
					}
					w := delistWindow{delistedAt: delistedAt.UTC()}
					if row.RestoredAt.Valid {
						restoredAt, err := time.Parse(time.RFC3339Nano, row.RestoredAt.String)
						if err != nil {
							return fmt.Errorf("解析曲目恢复时间失败: %w", err)
						}
						w.hasRestored = true
						w.restoredAt = restoredAt.UTC()
					}
					windows = append(windows, w)
				}
				windowCache[ev.trackID] = windows
			}

			for _, w := range windows {
				if w.blocks(ev.playedAt) {
					return &Error{
						HTTPStatus: http.StatusConflict,
						Code:       CodeTrackDelisted,
						Detail:     "新播放事件落在曲目下架时间窗内，已整批回滚",
						Fields: []FieldViolation{{
							Field:  fieldPrefix + ".playedAt",
							Code:   CodeTrackDelisted,
							Detail: "该时刻曲目处于下架状态，不允许新增播放事件",
						}},
					}
				}
			}

			if err := q.InsertPlayEvent(ctx, queries.InsertPlayEventParams{
				UserID:       userID,
				EventID:      ev.eventID,
				TrackID:      ev.trackID,
				PlayedAt:     ev.playedAtText,
				PlayedAtSec:  ev.playedAtSec,
				PlayedAtNsec: ev.playedAtNsec,
				ReceivedAt:   receivedAt,
			}); err != nil {
				return err
			}
			seen[ev.eventID] = ev
			result.Accepted++
		}
		return nil
	})
	if err != nil {
		return BatchResult{}, err
	}
	return result, nil
}

type pageCursor struct {
	sec  int64
	nsec int64
	seq  int64
}

func encodeCursor(sec, nsec, seq int64) string {
	raw := fmt.Sprintf("v1:%d:%d:%d", sec, nsec, seq)
	return base64.RawURLEncoding.EncodeToString([]byte(raw))
}

func decodeCursor(token string) (pageCursor, error) {
	if token == "" || len(token) > maxCursorLength {
		return pageCursor{}, errors.New("游标长度无效")
	}
	raw, err := base64.RawURLEncoding.Strict().DecodeString(token)
	if err != nil || base64.RawURLEncoding.EncodeToString(raw) != token {
		return pageCursor{}, errors.New("游标编码无效")
	}
	parts := strings.Split(string(raw), ":")
	if len(parts) != 4 || parts[0] != "v1" {
		return pageCursor{}, errors.New("游标结构无效")
	}
	sec, err := strconv.ParseInt(parts[1], 10, 64)
	if err != nil || strconv.FormatInt(sec, 10) != parts[1] {
		return pageCursor{}, errors.New("游标秒字段无效")
	}
	nsec, err := strconv.ParseInt(parts[2], 10, 64)
	if err != nil || nsec < 0 || nsec > 999999999 || strconv.FormatInt(nsec, 10) != parts[2] {
		return pageCursor{}, errors.New("游标纳秒字段无效")
	}
	seq, err := strconv.ParseInt(parts[3], 10, 64)
	if err != nil || seq < 1 || strconv.FormatInt(seq, 10) != parts[3] {
		return pageCursor{}, errors.New("游标序号字段无效")
	}
	return pageCursor{sec: sec, nsec: nsec, seq: seq}, nil
}

// ListEvents 按播放时间倒序键集分页回读当前成员本人的播放事件与总计数。
func (s *Service) ListEvents(ctx context.Context, userID string, limit int, rawCursor string) (EventPage, error) {
	if strings.TrimSpace(userID) == "" {
		return EventPage{}, &Error{
			HTTPStatus: http.StatusUnauthorized,
			Code:       "unauthorized",
			Detail:     "需要登录认证",
		}
	}
	if limit < 1 || limit > maxPageSize {
		return EventPage{}, &Error{
			HTTPStatus: http.StatusBadRequest,
			Code:       CodeValidationError,
			Detail:     "分页参数不合法",
			Fields: []FieldViolation{{
				Field:  "limit",
				Code:   "out_of_range",
				Detail: "limit 须在 1 到 100 之间",
			}},
		}
	}
	var cur pageCursor
	if rawCursor != "" {
		var err error
		cur, err = decodeCursor(rawCursor)
		if err != nil {
			return EventPage{}, &Error{
				HTTPStatus: http.StatusBadRequest,
				Code:       CodeValidationError,
				Detail:     "分页游标不合法",
				Fields: []FieldViolation{{
					Field:  "cursor",
					Code:   "invalid_format",
					Detail: "游标格式无效",
				}},
			}
		}
	}

	page := EventPage{Items: []EventRecord{}}
	err := s.store.ReadTx(ctx, func(ctx context.Context, tx *sql.Tx) error {
		q := queries.New(tx)
		total, err := q.CountPlayEventsByUser(ctx, userID)
		if err != nil {
			return err
		}
		page.Total = total

		type rowView struct {
			seq        int64
			eventID    string
			trackID    string
			playedAt   string
			playedSec  int64
			playedNsec int64
			receivedAt string
		}
		var rows []rowView
		if rawCursor == "" {
			got, err := q.ListPlayEventsFirstPage(ctx, queries.ListPlayEventsFirstPageParams{
				UserID:   userID,
				PageSize: int64(limit + 1),
			})
			if err != nil {
				return err
			}
			rows = make([]rowView, len(got))
			for i, r := range got {
				rows[i] = rowView{
					seq: r.Seq, eventID: r.EventID, trackID: r.TrackID,
					playedAt: r.PlayedAt, playedSec: r.PlayedAtSec, playedNsec: r.PlayedAtNsec, receivedAt: r.ReceivedAt,
				}
			}
		} else {
			got, err := q.ListPlayEventsAfterCursor(ctx, queries.ListPlayEventsAfterCursorParams{
				UserID:     userID,
				CursorSec:  cur.sec,
				CursorNsec: cur.nsec,
				CursorSeq:  cur.seq,
				PageSize:   int64(limit + 1),
			})
			if err != nil {
				return err
			}
			rows = make([]rowView, len(got))
			for i, r := range got {
				rows[i] = rowView{
					seq: r.Seq, eventID: r.EventID, trackID: r.TrackID,
					playedAt: r.PlayedAt, playedSec: r.PlayedAtSec, playedNsec: r.PlayedAtNsec, receivedAt: r.ReceivedAt,
				}
			}
		}

		if len(rows) > limit {
			last := rows[limit-1]
			page.NextCursor = encodeCursor(last.playedSec, last.playedNsec, last.seq)
			rows = rows[:limit]
		}
		page.Items = make([]EventRecord, len(rows))
		for i, r := range rows {
			playedAt, err := time.Parse(time.RFC3339Nano, r.playedAt)
			if err != nil {
				return fmt.Errorf("解析已存储播放时间失败: %w", err)
			}
			receivedAt, err := time.Parse(time.RFC3339Nano, r.receivedAt)
			if err != nil {
				return fmt.Errorf("解析已存储接收时间失败: %w", err)
			}
			page.Items[i] = EventRecord{
				EventID:    r.eventID,
				TrackID:    r.trackID,
				PlayedAt:   playedAt.UTC(),
				ReceivedAt: receivedAt.UTC(),
			}
		}
		return nil
	})
	if err != nil {
		return EventPage{}, err
	}
	return page, nil
}
