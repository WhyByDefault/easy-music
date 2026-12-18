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

// RecordFailure 记录一次失败尝试。
func (l *slidingWindowLimiter) RecordFailure(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	ts := l.prune(key, now)
	l.evictIfNeeded(now)
	l.buckets[key] = append(ts, now)
}

// Reset 清空指定 key 的计数。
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

// loginPairKey 为无歧义的 IP + 规范化用户名复合限流键，避免原始字符串拼接碰撞。
type loginPairKey struct {
	ip       string
	username string
}

type cooldownEntry struct {
	failures    int
	lastFailAt  time.Time
	lockedUntil time.Time
}

// cooldownLimiter 实现“连续失败达到阈值后自末次失败起严格冷却固定时长”的有界内存限流器。
type cooldownLimiter struct {
	mu           sync.Mutex
	maxFailures  int
	cooldown     time.Duration
	maxKeys      int
	now          func() time.Time
	entries      map[loginPairKey]*cooldownEntry
}

func newCooldownLimiter(maxFailures int, cooldown time.Duration, maxKeys int, now func() time.Time) *cooldownLimiter {
	if maxKeys <= 0 {
		maxKeys = defaultRateLimiterMaxKeys
	}
	if now == nil {
		now = func() time.Time { return time.Now().UTC() }
	}
	return &cooldownLimiter{
		maxFailures: maxFailures,
		cooldown:    cooldown,
		maxKeys:     maxKeys,
		now:         now,
		entries:     make(map[loginPairKey]*cooldownEntry),
	}
}

func (c *cooldownLimiter) Check(key loginPairKey) (allowed bool, retryAfter time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	now := c.now()
	entry, ok := c.entries[key]
	if !ok {
		return true, 0
	}
	if !entry.lockedUntil.IsZero() {
		if now.Before(entry.lockedUntil) {
			wait := entry.lockedUntil.Sub(now)
			if wait < time.Second {
				wait = time.Second
			}
			return false, wait
		}
		delete(c.entries, key)
		return true, 0
	}
	if now.Sub(entry.lastFailAt) >= c.cooldown {
		delete(c.entries, key)
	}
	return true, 0
}

func (c *cooldownLimiter) RecordFailure(key loginPairKey) {
	c.mu.Lock()
	defer c.mu.Unlock()
	now := c.now()
	entry, ok := c.entries[key]
	if !ok || (!entry.lockedUntil.IsZero() && !now.Before(entry.lockedUntil)) || now.Sub(entry.lastFailAt) >= c.cooldown {
		c.evictIfNeeded(now)
		entry = &cooldownEntry{}
		c.entries[key] = entry
	}
	entry.failures++
	entry.lastFailAt = now
	if entry.failures >= c.maxFailures {
		entry.lockedUntil = now.Add(c.cooldown)
	}
}

func (c *cooldownLimiter) Reset(key loginPairKey) {
	c.mu.Lock()
	defer c.mu.Unlock()
	delete(c.entries, key)
}

func (c *cooldownLimiter) evictIfNeeded(now time.Time) {
	if len(c.entries) < c.maxKeys {
		return
	}
	for k, e := range c.entries {
		if (!e.lockedUntil.IsZero() && !now.Before(e.lockedUntil)) || (e.lockedUntil.IsZero() && now.Sub(e.lastFailAt) >= c.cooldown) {
			delete(c.entries, k)
		}
	}
	if len(c.entries) < c.maxKeys {
		return
	}
	var oldestKey loginPairKey
	var oldestTime time.Time
	first := true
	for k, e := range c.entries {
		if first || e.lastFailAt.Before(oldestTime) {
			oldestKey = k
			oldestTime = e.lastFailAt
			first = false
		}
	}
	if !first {
		delete(c.entries, oldestKey)
	}
}
