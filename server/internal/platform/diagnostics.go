package platform

import (
	"sync"
	"time"
)

const defaultDiagnosticRingCap = 50

// DiagnosticError 表示单条经脱敏的最近错误事件。
// Route 仅允许 ServeMux 模板或固定占位值，绝不包含原始 URL、查询参数、本机路径或凭据。
type DiagnosticError struct {
	At        string
	RequestID string
	Route     string
	Status    int
	Code      string
	LatencyMs float64
}

type diagnosticRing struct {
	mu    sync.Mutex
	cap   int
	items []DiagnosticError
	head  int
	count int
}

func newDiagnosticRing(capacity int) *diagnosticRing {
	if capacity <= 0 {
		capacity = defaultDiagnosticRingCap
	}
	return &diagnosticRing{
		cap:   capacity,
		items: make([]DiagnosticError, capacity),
	}
}

func (r *diagnosticRing) record(entry DiagnosticError) {
	if r == nil {
		return
	}
	if entry.At == "" {
		entry.At = time.Now().UTC().Format(time.RFC3339Nano)
	}
	r.mu.Lock()
	r.items[r.head] = entry
	r.head = (r.head + 1) % r.cap
	if r.count < r.cap {
		r.count++
	}
	r.mu.Unlock()
}

func (r *diagnosticRing) snapshot(limit int) []DiagnosticError {
	if r == nil {
		return []DiagnosticError{}
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.count == 0 {
		return []DiagnosticError{}
	}
	n := r.count
	if limit > 0 && limit < n {
		n = limit
	}
	out := make([]DiagnosticError, n)
	for i := 0; i < n; i++ {
		idx := (r.head - 1 - i + r.cap) % r.cap
		out[i] = r.items[idx]
	}
	return out
}
