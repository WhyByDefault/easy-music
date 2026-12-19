// Package platform 提供正式服务的配置解析、纯 Go SQLite 存储与单写者协调、结构化脱敏诊断日志及基础 HTTP 设施。
package platform

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"math"
	"strings"
	"time"
)

// Logger 输出受限白名单字段的 JSON 结构化诊断日志，禁止记录原始路径、URL、凭据或个人明细。
type Logger struct {
	base *slog.Logger
	diag *diagnosticRing
}

// NewLogger 创建输出到 w 的结构化日志器。level 仅接受 debug、info、warn、error。
func NewLogger(w io.Writer, level string) (*Logger, error) {
	if w == nil {
		w = io.Discard
	}
	parsed, err := parseLogLevel(level)
	if err != nil {
		return nil, err
	}
	handler := slog.NewJSONHandler(w, &slog.HandlerOptions{
		Level: parsed,
		ReplaceAttr: func(groups []string, a slog.Attr) slog.Attr {
			if len(groups) == 0 && a.Key == slog.TimeKey {
				if t, ok := a.Value.Any().(time.Time); ok {
					return slog.String(slog.TimeKey, t.UTC().Format(time.RFC3339Nano))
				}
			}
			return a
		},
	})
	return &Logger{
		base: slog.New(handler),
		diag: newDiagnosticRing(defaultDiagnosticRingCap),
	}, nil
}

func parseLogLevel(raw string) (slog.Level, error) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "debug":
		return slog.LevelDebug, nil
	case "info":
		return slog.LevelInfo, nil
	case "warn":
		return slog.LevelWarn, nil
	case "error":
		return slog.LevelError, nil
	default:
		return slog.LevelInfo, &ConfigError{
			Code:    "invalid_config_value",
			Message: "日志级别仅支持 debug、info、warn、error",
		}
	}
}

func roundMs(d time.Duration) float64 {
	return math.Round(float64(d.Nanoseconds())/1e3) / 1e3
}

// HTTPRequest 记录单次请求的结构化诊断行。route 必须为路由模板或固定占位值，禁止传入原始 URL。
func (l *Logger) HTTPRequest(requestID, route string, status int, code string, latency time.Duration) {
	if l == nil {
		return
	}
	lvl := slog.LevelInfo
	if status >= 500 {
		lvl = slog.LevelError
	} else if status >= 400 {
		lvl = slog.LevelWarn
	}
	attrs := []slog.Attr{
		slog.String("requestId", requestID),
		slog.String("route", route),
		slog.Int("status", status),
		slog.Float64("latencyMs", roundMs(latency)),
	}
	if code != "" {
		attrs = append(attrs, slog.String("code", code))
	}
	l.base.LogAttrs(context.Background(), lvl, "http.request", attrs...)
	if status >= 400 {
		l.diag.record(DiagnosticError{
			RequestID: requestID,
			Route:     route,
			Status:    status,
			Code:      code,
			LatencyMs: roundMs(latency),
		})
	}
}

// RecentErrors 返回最近脱敏错误事件的只读副本（按时间倒序）。
func (l *Logger) RecentErrors(limit int) []DiagnosticError {
	if l == nil {
		return []DiagnosticError{}
	}
	return l.diag.snapshot(limit)
}

// StartupFailed 记录脱敏启动失败事件，仅包含固定错误码与安全中文说明。
func (l *Logger) StartupFailed(code, detail string) {
	if l == nil {
		return
	}
	attrs := []slog.Attr{slog.String("code", code)}
	if detail != "" {
		attrs = append(attrs, slog.String("detail", detail))
	}
	l.base.LogAttrs(context.Background(), slog.LevelError, "startup.failed", attrs...)
}

// ServerReady 记录服务就绪与独立的迁移耗时。
func (l *Logger) ServerReady(port int, schemaVersion int, startup, migration time.Duration) {
	if l == nil {
		return
	}
	l.base.LogAttrs(context.Background(), slog.LevelInfo, "server.ready",
		slog.Int("port", port),
		slog.Int("schemaVersion", schemaVersion),
		slog.Float64("latencyMs", roundMs(startup)),
		slog.Float64("migrationMs", roundMs(migration)),
	)
}

// ModuleEvent 记录业务模块的脱敏状态或异常事件（仅允许固定枚举与错误码，禁止记录路径、凭据或个人明细）。
func (l *Logger) ModuleEvent(module, event, status, code string) {
	if l == nil {
		return
	}
	lvl := slog.LevelInfo
	if status == "error" {
		lvl = slog.LevelError
	} else if status == "warn" {
		lvl = slog.LevelWarn
	}
	attrs := []slog.Attr{
		slog.String("module", module),
		slog.String("event", event),
		slog.String("status", status),
	}
	if code != "" {
		attrs = append(attrs, slog.String("code", code))
	}
	l.base.LogAttrs(context.Background(), lvl, "module.event", attrs...)
}

// TaskWarning 记录已分配的服务端任务 ID 与固定错误码，供管理员回读关联任务。
func (l *Logger) TaskWarning(module, taskID, code string) {
	if l == nil {
		return
	}
	l.base.LogAttrs(context.Background(), slog.LevelWarn, "task.warning",
		slog.String("module", module), slog.String("taskId", taskID), slog.String("code", code))
}

// ServerShutdown 记录服务优雅关闭耗时。
func (l *Logger) ServerShutdown(code string, duration time.Duration) {
	if l == nil {
		return
	}
	lvl := slog.LevelInfo
	if code != "ok" {
		lvl = slog.LevelError
	}
	l.base.LogAttrs(context.Background(), lvl, "server.shutdown",
		slog.String("code", code),
		slog.Float64("latencyMs", roundMs(duration)),
	)
}

// WriterSummary 记录本次进程的写队列等待与结果计数。
func (l *Logger) WriterSummary(metrics StoreMetrics) {
	if l == nil {
		return
	}
	l.base.LogAttrs(context.Background(), slog.LevelDebug, "storage.writer_summary",
		slog.Uint64("committed", metrics.Committed),
		slog.Uint64("failed", metrics.Failed),
		slog.Uint64("cancelled", metrics.Cancelled),
		slog.Uint64("backpressured", metrics.Backpressured),
		slog.Int64("totalWaitNs", metrics.TotalWaitNs),
		slog.Int64("maxWaitNs", metrics.MaxWaitNs),
	)
}

// StorageEvent 记录数据库打开、迁移、快照等脱敏事件。
func (l *Logger) StorageEvent(event, code string, schemaVersion int, duration time.Duration) {
	if l == nil {
		return
	}
	lvl := slog.LevelInfo
	if code != "" && code != "ok" {
		lvl = slog.LevelError
	}
	attrs := []slog.Attr{
		slog.String("task", event),
		slog.Int("schemaVersion", schemaVersion),
		slog.Float64("latencyMs", roundMs(duration)),
	}
	if code != "" {
		attrs = append(attrs, slog.String("code", code))
	}
	l.base.LogAttrs(context.Background(), lvl, "storage.event", attrs...)
}

// TaskSummary 记录脱敏后台任务摘要，不含文件路径或个人记录。
func (l *Logger) TaskSummary(category, status, code string, count int, duration time.Duration) {
	if l == nil {
		return
	}
	lvl := slog.LevelInfo
	if code != "" && code != "ok" {
		lvl = slog.LevelWarn
	}
	attrs := []slog.Attr{
		slog.String("task", category),
		slog.String("status", status),
		slog.Int("count", count),
		slog.Float64("latencyMs", roundMs(duration)),
	}
	if code != "" {
		attrs = append(attrs, slog.String("code", code))
	}
	l.base.LogAttrs(context.Background(), lvl, "task.summary", attrs...)
}

type sanitizedError interface {
	error
	SanitizedCode() string
	SanitizedMessage() string
}

// RuntimeError 表示运行时监听、服务或关闭阶段的脱敏错误。
type RuntimeError struct {
	Code    string
	Message string
}

func (e *RuntimeError) Error() string {
	return e.Message
}

func (e *RuntimeError) SanitizedCode() string {
	return e.Code
}

func (e *RuntimeError) SanitizedMessage() string {
	return e.Message
}

// FormatSanitizedError 返回不含原始输入的安全诊断码与消息。
func FormatSanitizedError(err error) (code string, msg string) {
	if err == nil {
		return "", ""
	}
	var se sanitizedError
	if errors.As(err, &se) {
		return se.SanitizedCode(), se.SanitizedMessage()
	}
	return "internal_error", "服务初始化失败"
}
