package auth

import (
	"sync"
	"time"
)

const defaultRateLimiterMaxKeys = 4096

type slidingWindowLimiter struct {
	mu      sync.Mutex
	window  time.Duration
	limit   int
	maxKeys int
	now     func() time.Time
	buckets map[string][]time.Time
}

func newSlidingWindowLimiter(limit int, window time.Duration, maxKeys int, now func() time.Time) *slidingWindowLimiter {
	if maxKeys <= 0 {
		maxKeys = defaultRateLimiterMaxKeys
	}
	if now == nil {
		now = func() time.Time { return time.Now().UTC() }
	}
	return &slidingWindowLimiter{
		window:  window,
		limit:   limit,
		maxKeys: maxKeys,
		now:     now,
		buckets: make(map[string][]time.Time),
	}
}

// Check 仅检查 key 当前是否已超限（不增加计数），超限时返回建议等待时长。
func (l *slidingWindowLimiter) Check(key string) (allowed bool, retryAfter time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	ts := l.prune(key, now)
	if len(ts) >= l.limit {
		return false, l.retryAfter(ts[0], now)
	}
	return true, 0
}

// Allow 在未超限时记录一次命中；超限时返回 false 及建议等待时长。
func (l *slidingWindowLimiter) Allow(key string) (allowed bool, retryAfter time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	ts := l.prune(key, now)
	if len(ts) >= l.limit {
		return false, l.retryAfter(ts[0], now)
	}
	l.evictIfNeeded(now)
	l.buckets[key] = append(ts, now)
	return true, 0
}

// RecordFailure 记录一次失败尝试（用于登录失败计数，与成功清零配合）。
func (l *slidingWindowLimiter) RecordFailure(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	ts := l.prune(key, now)
	l.evictIfNeeded(now)
	l.buckets[key] = append(ts, now)
}

// Reset 清空指定 key 的失败计数（例如登录成功后清除同 IP+账号失败窗口）。
func (l *slidingWindowLimiter) Reset(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.buckets, key)
}

func (l *slidingWindowLimiter) prune(key string, now time.Time) []time.Time {
	cutoff := now.Add(-l.window)
	ts := l.buckets[key]
	if len(ts) == 0 {
		return nil
	}
	idx := 0
	for idx < len(ts) && !ts[idx].After(cutoff) {
		idx++
	}
	if idx == len(ts) {
		delete(l.buckets, key)
		return nil
	}
	if idx > 0 {
		ts = append([]time.Time(nil), ts[idx:]...)
		l.buckets[key] = ts
	}
	return ts
}

func (l *slidingWindowLimiter) evictIfNeeded(now time.Time) {
	if len(l.buckets) < l.maxKeys {
		return
	}
	cutoff := now.Add(-l.window)
	for k, ts := range l.buckets {
		if len(ts) == 0 || !ts[len(ts)-1].After(cutoff) {
			delete(l.buckets, k)
		}
	}
	if len(l.buckets) < l.maxKeys {
		return
	}
	// 仍满时淘汰最久未活动的桶，确保内存严格有界。
	var oldestKey string
	var oldestTime time.Time
	first := true
	for k, ts := range l.buckets {
		last := ts[len(ts)-1]
		if first || last.Before(oldestTime) {
			oldestKey = k
			oldestTime = last
			first = false
		}
	}
	if !first {
		delete(l.buckets, oldestKey)
	}
}

func (l *slidingWindowLimiter) retryAfter(oldest, now time.Time) time.Duration {
	wait := oldest.Add(l.window).Sub(now)
	if wait < time.Second {
		return time.Second
	}
	return wait
}
