// Package importer 仅连接同一隔离回环内显式配置的 AudioRelay。
package importer

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"time"
	"unicode/utf8"
)

var (
	ErrExpired  = errors.New("请重新选择候选")
	ErrTransfer = errors.New("交接中断")
	filePath    = regexp.MustCompile(`^/v1/files/[a-zA-Z0-9_-]{1,200}$`)
)

type Relay struct {
	Port int
	Key  string
}

var client = http.Client{Timeout: 3 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

// 上游地址和凭据不进入任务响应，禁止重定向。
func (r Relay) request(ctx context.Context, path string, input any, limit int64) ([]byte, int, error) {
	method := http.MethodGet
	var body io.Reader
	if input != nil {
		method = http.MethodPost
		b, err := json.Marshal(input)
		if err != nil {
			return nil, 0, err
		}
		body = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, fmt.Sprintf("http://127.0.0.1:%d%s", r.Port, path), body)
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("Content-Type", "application/json")
	if r.Key != "" {
		req.Header.Set("Authorization", "Bearer "+r.Key)
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, 0, ErrTransfer
	}
	defer resp.Body.Close()
	code := resp.StatusCode
	if code == 410 {
		return nil, code, ErrExpired
	}
	if code != 200 && code != 202 {
		return nil, code, ErrTransfer
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, limit+1))
	if err != nil || len(b) == 0 || int64(len(b)) > limit {
		return nil, code, ErrTransfer
	}
	return b, code, nil
}

type Candidate struct {
	Title  string `json:"title"`
	Key    string `json:"key"`
	handle string
}

func (r Relay) Search(ctx context.Context, title string, page int) ([]Candidate, error) {
	var reply struct {
		Candidates []struct{ SongName, CandidateID, CandidateKey string }
	}
	b, _, err := r.request(ctx, "/v1/search", map[string]any{"query": title, "page": page}, 1<<20)
	if err != nil || json.Unmarshal(b, &reply) != nil {
		return nil, ErrTransfer
	}
	items := []Candidate{}
	for _, c := range reply.Candidates {
		if c.SongName == title && c.CandidateID != "" && c.CandidateKey != "" && len(c.CandidateKey) <= 256 {
			items = append(items, Candidate{title, c.CandidateKey, c.CandidateID})
			if len(items) > 100 {
				return nil, ErrTransfer
			}
		}
	}
	return items, nil
}

func (r Relay) Parse(ctx context.Context, input string) ([]string, error) {
	var reply struct {
		Tracks    []struct{ Title string }
		Truncated bool
	}
	b, _, err := r.request(ctx, "/v1/parse-playlist", map[string]string{"input": input}, 1<<20)
	if err != nil || json.Unmarshal(b, &reply) != nil || reply.Truncated {
		return nil, ErrTransfer
	}
	var titles []string
	for _, t := range reply.Tracks {
		titles = append(titles, t.Title)
	}
	return titles, nil
}

type job struct {
	JobID, Status, SongName, AudioDownloadURL, LyricsDownloadURL string
	FileSizeBytes                                                int
}

// 先查持久任务号，区分丢回执与尚未提交。下载只接受本服务的文件路径。
func (r Relay) Fetch(ctx context.Context, id, title, key string, page int) ([]byte, string, error) {
	for attempt := 0; attempt < 40; attempt++ {
		b, status, err := r.request(ctx, "/v1/jobs/"+id, nil, 1<<20)
		if attempt == 0 && status == 404 {
			candidates, e := r.Search(ctx, title, page)
			if e != nil {
				return nil, "", e
			}
			handle := ""
			for _, c := range candidates {
				if c.Key == key {
					if handle != "" {
						return nil, "", ErrExpired
					}
					handle = c.handle
				}
			}
			if handle == "" {
				return nil, "", ErrExpired
			}
			_, _, err = r.request(ctx, "/v1/jobs", map[string]string{"jobId": id, "candidateId": handle}, 1<<20)
			if err != nil {
				return nil, "", err
			}
			continue
		}
		if err != nil {
			return nil, "", err
		}
		var j job
		if json.Unmarshal(b, &j) != nil || j.JobID != id {
			return nil, "", ErrTransfer
		}
		switch j.Status {
		case "queued", "running":
			select {
			case <-ctx.Done():
				return nil, "", ErrTransfer
			case <-time.After(100 * time.Millisecond):
			}
		case "expired", "failed":
			return nil, "", ErrExpired
		case "succeeded":
			if j.SongName != title || !filePath.MatchString(j.AudioDownloadURL) {
				return nil, "", ErrTransfer
			}
			audio, _, err := r.request(ctx, j.AudioDownloadURL, nil, 16<<20)
			if err != nil {
				return nil, "", err
			}
			if j.FileSizeBytes != len(audio) {
				return nil, "", ErrTransfer
			}
			if j.LyricsDownloadURL == "" {
				return audio, "", nil
			}
			if !filePath.MatchString(j.LyricsDownloadURL) {
				return nil, "", ErrTransfer
			}
			lyrics, _, err := r.request(ctx, j.LyricsDownloadURL, nil, 65536)
			if err != nil {
				return nil, "", err
			}
			if !utf8.Valid(lyrics) {
				return nil, "", ErrTransfer
			}
			return audio, string(lyrics), nil
		default:
			return nil, "", ErrTransfer
		}
	}
	return nil, "", ErrTransfer
}
