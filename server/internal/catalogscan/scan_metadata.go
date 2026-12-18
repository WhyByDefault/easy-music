package catalogscan

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"image"
	_ "image/jpeg"
	_ "image/png"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

const (
	maxLyrics         = 65536
	maxCover          = 4 << 20
	maxLyricMarks     = 12000
	maxExpandedLyrics = 4 * maxLyrics
)

type audioFormat struct {
	demuxer string
	codecs  []string
	mime    string
}

var scanFormats = map[string]audioFormat{
	".flac": {"flac", []string{"flac"}, "audio/flac"},
	".m4a":  {"mov", []string{"alac", "aac"}, "audio/mp4"},
	".alac": {"mov", []string{"alac"}, "audio/mp4"},
	".mp3":  {"mp3", []string{"mp3"}, "audio/mpeg"},
	".aac":  {"aac", []string{"aac"}, "audio/aac"},
}

var (
	errScanAudio = errors.New("音频校验失败")
	errScanTools = errors.New("缺少音频工具")
	errScanInput = errors.New("检查点输入已变化")
	timedLyric   = regexp.MustCompile(`^\[([0-9]{1,4}):([0-5][0-9])(?:[.:]([0-9]{1,3}))?\]`)
	wordLyric    = regexp.MustCompile(`<([0-9]{1,4}):([0-5][0-9])(?:[.:]([0-9]{1,3}))?>`)
	lrcHeader    = regexp.MustCompile(`^\[[A-Za-z]+:[^\[\]]*\]$`)
)

type scanMedia struct{ ffmpeg, ffprobe string }

type scanCover struct {
	id, mime string
	data     []byte
}

func (m scanMedia) read(ctx context.Context, root *os.Root, name string, format audioFormat, previous, checkpoint string, sidecars sidecarSet, toolsReady bool) (scanCandidate, bool, []string, error) {
	item := scanCandidate{name: name}
	f, info, err := openRegular(root, name)
	if err != nil {
		return item, false, nil, err
	}
	defer f.Close()
	ctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
	defer cancel()
	hash := sha256.New()
	if _, err = io.Copy(hash, scanReader{ctx, f}); err != nil {
		return item, false, nil, err
	}
	item.digest = hex.EncodeToString(hash.Sum(nil))
	if checkpoint != "" && checkpoint != item.digest {
		return item, false, nil, errScanInput
	}
	parsed := checkpoint == "" && item.digest != previous
	var warnings []string
	if parsed {
		if !toolsReady {
			return item, false, nil, errScanTools
		}
		metadata, cover, warning, track, err := m.extract(ctx, f, name, format)
		if err != nil {
			return item, true, nil, err
		}
		if warning != "" {
			warnings = append(warnings, warning)
		}
		item.track = track
		b, err := json.Marshal(metadata)
		if err != nil {
			return item, true, nil, err
		}
		item.embedded = string(b)
		if cover != nil {
			item.covers = append(item.covers, *cover)
		}
	}
	if !unchanged(root, name, info) {
		return item, parsed, nil, errScanAudio
	}
	override, cover, sideWarnings := readSidecars(root, sidecars)
	if cover != nil {
		item.covers = append(item.covers, *cover)
	}
	b, err := json.Marshal(override)
	item.override = string(b)
	return item, parsed, append(warnings, sideWarnings...), err
}

type scanReader struct {
	ctx context.Context
	r   io.Reader
}

func (r scanReader) Read(p []byte) (int, error) {
	if err := r.ctx.Err(); err != nil {
		return 0, err
	}
	return r.r.Read(p)
}

type cappedOutput struct {
	buf bytes.Buffer
	max int
}

func (o *cappedOutput) Write(data []byte) (int, error) {
	if len(data) > o.max-o.buf.Len() {
		return 0, errScanAudio
	}
	return o.buf.Write(data)
}

// 只向媒体进程传入已打开的文件描述符。强制容器类型，禁止打开路径或网络 URL。
func runMedia(ctx context.Context, f *os.File, tool string, max int, args ...string) ([]byte, error) {
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		return nil, err
	}
	out := &cappedOutput{max: max}
	cmd := exec.CommandContext(ctx, tool, args...)
	cmd.Stdin, cmd.Stdout, cmd.WaitDelay = f, out, time.Second
	// 媒体工具只需要命令路径和固定语言环境，无需读取服务部署变量。
	cmd.Env = []string{"PATH=" + os.Getenv("PATH"), "LC_ALL=C"}
	if err := cmd.Run(); err != nil {
		return nil, errScanAudio
	}
	return out.buf.Bytes(), nil
}

func (m scanMedia) extract(ctx context.Context, f *os.File, name string, format audioFormat) (trackMetadata, *scanCover, string, string, error) {
	meta := trackMetadata{}
	var info struct {
		Format  struct{ Tags map[string]string }
		Streams []struct {
			Index       int
			CodecType   string `json:"codec_type"`
			CodecName   string `json:"codec_name"`
			Tags        map[string]string
			Disposition struct {
				AttachedPic int `json:"attached_pic"`
			}
		}
	}
	probe, err := runMedia(ctx, f, m.ffprobe, 512<<10, "-v", "error", "-protocol_whitelist", "fd",
		"-f", format.demuxer, "-show_entries",
		"format_tags:stream=index,codec_type,codec_name:stream_tags:stream_disposition=attached_pic",
		"-of", "json", "fd:")
	if err != nil || json.Unmarshal(probe, &info) != nil {
		return meta, nil, "", "", errScanAudio
	}
	codec, coverIndex := "", -1
	var tags = make(map[string]string)
	for key, value := range info.Format.Tags {
		tags[strings.ToLower(key)] = value
	}
	for _, stream := range info.Streams {
		if stream.CodecType == "audio" && codec == "" {
			codec = stream.CodecName
			for key, value := range stream.Tags {
				if strings.TrimSpace(value) != "" {
					tags[strings.ToLower(key)] = value
				}
			}
		}
		if stream.CodecType == "video" && stream.Disposition.AttachedPic == 1 && coverIndex < 0 {
			coverIndex = stream.Index
		}
	}
	supported := false
	for _, allowed := range format.codecs {
		supported = supported || allowed == codec
	}
	if !supported {
		return meta, nil, "", "", errScanAudio
	}
	input := []string{"-v", "error", "-nostdin", "-xerror", "-protocol_whitelist", "fd,pipe", "-f", format.demuxer, "-i", "fd:"}
	// 哈希只覆盖主音频压缩包。并行映射到空输出，完整解码后才接受指纹。
	hash, err := runMedia(ctx, f, m.ffmpeg, 256, append(input,
		"-map", "0:a:0", "-c:a", "copy", "-f", "hash", "-hash", "sha256", "pipe:1",
		"-map", "0:a:0", "-threads", "1", "-f", "null", "-")...)
	sum, ok := strings.CutPrefix(strings.TrimSpace(string(hash)), "SHA256=")
	digest, hexErr := hex.DecodeString(sum)
	if err != nil || !ok || hexErr != nil || len(digest) != sha256.Size || sum == digestBytes(nil) {
		return meta, nil, "", "", errScanAudio
	}
	id := digestBytes([]byte(codec + ":" + sum))
	meta = extractedTags(tags, name)
	if coverIndex < 0 {
		return meta, nil, "", id, nil
	}
	data, err := runMedia(ctx, f, m.ffmpeg, maxCover, append(input,
		"-map", "0:"+strconv.Itoa(coverIndex), "-frames:v", "1", "-c:v", "copy", "-f", "image2pipe", "pipe:1")...)
	if err == nil {
		if cover := coverImage(data); cover != nil {
			meta.Cover = &textValue{Source: "embedded", Value: cover.id}
			return meta, cover, "", id, nil
		}
	}
	return meta, nil, "cover_warning", id, nil
}

func firstTag(tags map[string]string, keys ...string) string {
	for _, key := range keys {
		if val := strings.TrimSpace(tags[key]); val != "" {
			return val
		}
	}
	return ""
}

func textField(value, source string, limit int) *textValue {
	if value == "" || len(value) > limit || !utf8.ValidString(value) || strings.ContainsRune(value, 0) {
		return nil
	}
	return &textValue{Source: source, Value: value}
}

func namesField(raw string) *nameValues {
	var names []string
	seen := make(map[string]bool)
	for _, value := range strings.FieldsFunc(raw, func(r rune) bool { return r == ';' || r == 0 }) {
		value = strings.TrimSpace(value)
		if value != "" && len(value) <= 512 && !seen[value] {
			names = append(names, value)
			seen[value] = true
			if len(names) == 64 {
				break
			}
		}
	}
	if len(names) == 0 {
		return nil
	}
	return &nameValues{Source: "embedded", Value: names}
}

func numberField(raw string) *numberValue {
	value, _, _ := strings.Cut(raw, "/")
	n, err := strconv.ParseInt(strings.TrimSpace(value), 10, 32)
	if err != nil || n <= 0 {
		return nil
	}
	return &numberValue{Source: "embedded", Value: n}
}

func extractedTags(tags map[string]string, name string) trackMetadata {
	title := textField(tags["title"], "embedded", 512)
	if title == nil {
		title = &textValue{Source: "filename", Value: strings.ToValidUTF8(strings.TrimSuffix(path.Base(name), path.Ext(name)), "�")}
	}
	return trackMetadata{
		Title:        *title,
		Artists:      namesField(firstTag(tags, "artists", "artist", "author")),
		Album:        textField(tags["album"], "embedded", 512),
		AlbumArtists: namesField(firstTag(tags, "album_artists", "albumartists", "album_artist", "albumartist", "album artist")),
		Disc:         numberField(firstTag(tags, "disc", "discnumber")),
		Track:        numberField(firstTag(tags, "track", "tracknumber")),
		Genre:        textField(tags["genre"], "embedded", 512),
		Lyrics:       embeddedLyrics(firstTag(tags, "lyrics", "unsyncedlyrics", "unsynced_lyrics", "lyrics-eng")),
	}
}

func lyricTime(raw string, match []int) int64 {
	minutes, _ := strconv.ParseInt(raw[match[2]:match[3]], 10, 64)
	seconds, _ := strconv.ParseInt(raw[match[4]:match[5]], 10, 64)
	var fraction int64
	if match[6] >= 0 {
		part := raw[match[6]:match[7]]
		fraction, _ = strconv.ParseInt(part+strings.Repeat("0", 3-len(part)), 10, 64)
	}
	return minutes*60000 + seconds*1000 + fraction
}

func lyricWords(text string) (string, []lyricWord) {
	times := wordLyric.FindAllStringSubmatchIndex(text, -1)
	if len(times) == 0 {
		return text, nil
	}
	var plain strings.Builder
	plain.WriteString(text[:times[0][0]])
	words := make([]lyricWord, 0, len(times))
	for i, mark := range times {
		end := len(text)
		if i+1 < len(times) {
			end = times[i+1][0]
		}
		word := text[mark[1]:end]
		plain.WriteString(word)
		if word != "" {
			words = append(words, lyricWord{AtMs: lyricTime(text, mark), Text: word})
		}
	}
	return plain.String(), words
}

// 保留原始 LRC，并按原顺序保留同一时间点的翻译行。只把实际时间标记解释为逐字时间。
func timedLyrics(raw string) []lyricLine {
	var lines []lyricLine
	var offset int64
	marks, expanded := 0, 0
	for line := range strings.SplitSeq(raw, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if lrcHeader.MatchString(line) {
			if strings.HasPrefix(strings.ToLower(line), "[offset:") {
				parsed, err := strconv.ParseInt(strings.TrimSpace(line[len("[offset:"):len(line)-1]), 10, 32)
				if err != nil {
					return nil
				}
				offset = parsed
			}
			continue
		}
		var times []int64
		for {
			match := timedLyric.FindStringSubmatchIndex(line)
			if match == nil {
				break
			}
			times = append(times, lyricTime(line, match))
			line = line[match[1]:]
		}
		if len(times) == 0 {
			return nil
		}
		text, words := lyricWords(line)
		marks += len(times) * (1 + len(words))
		expanded += len(times) * 2 * len(text)
		if marks > maxLyricMarks || expanded > maxExpandedLyrics {
			return nil
		}
		for _, at := range times {
			entry := lyricLine{AtMs: at, Text: text}
			for _, word := range words {
				word.AtMs += at - times[0]
				entry.Words = append(entry.Words, word)
			}
			lines = append(lines, entry)
		}
	}
	for i := range lines {
		lines[i].AtMs = max(0, lines[i].AtMs+offset)
		for j := range lines[i].Words {
			lines[i].Words[j].AtMs = max(0, lines[i].Words[j].AtMs+offset)
		}
	}
	return lines
}

func embeddedLyrics(value string) *lyricValue {
	if field := textField(value, "embedded", maxLyrics); field != nil {
		return &lyricValue{Source: field.Source, Value: field.Value, Lines: timedLyrics(field.Value)}
	}
	return nil
}

type sidecarSet map[string]string

func sidecarExtension(ext string) bool {
	switch ext {
	case ".lrc", ".png", ".jpg", ".jpeg":
		return true
	}
	return false
}

// 每层目录读取一次，同时索引同名配套文件，兼容大小写敏感的挂载。
type scanEntryVisitor func(*os.Root, string, fs.DirEntry, sidecarSet) error

func walkScanSource(ctx context.Context, root *os.Root, dir string, visit scanEntryVisitor) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	before, err := root.Stat(".")
	if err != nil {
		return err
	}
	entries, err := fs.ReadDir(root.FS(), ".")
	if err != nil {
		return err
	}
	sidecars := make(map[string]sidecarSet)
	for _, entry := range entries {
		ext := path.Ext(entry.Name())
		lower := strings.ToLower(ext)
		if !entry.IsDir() && sidecarExtension(lower) {
			base := strings.TrimSuffix(entry.Name(), ext)
			if sidecars[base] == nil {
				sidecars[base] = make(sidecarSet)
			}
			if sidecars[base][lower] == "" || ext == lower {
				sidecars[base][lower] = entry.Name()
			}
		}
	}
	for _, entry := range entries {
		if err := ctx.Err(); err != nil {
			return err
		}
		name := path.Join(dir, entry.Name())
		base := strings.TrimSuffix(entry.Name(), path.Ext(entry.Name()))
		err := visit(root, name, entry, sidecars[base])
		switch {
		case errors.Is(err, fs.SkipDir):
			continue
		case err != nil:
			return err
		case entry.IsDir():
			if err := walkChild(ctx, root, name, entry, visit); err != nil {
				return err
			}
		}
	}
	if !unchanged(root, ".", before) {
		return errSource
	}
	return nil
}

// 子目录通过固定描述符读取，目录条目被更换时丢弃这次扫描。
func walkChild(ctx context.Context, parent *os.Root, name string, entry fs.DirEntry, visit scanEntryVisitor) error {
	before, err := entry.Info()
	if err != nil || !before.IsDir() {
		return errSource
	}
	dir, err := parent.OpenRoot(entry.Name())
	if err != nil {
		return errSource
	}
	defer dir.Close()
	opened, err := dir.Stat(".")
	if err != nil || !os.SameFile(before, opened) {
		return errSource
	}
	if err := walkScanSource(ctx, dir, name, visit); err != nil {
		return err
	}
	if !unchanged(parent, entry.Name(), before) {
		return errSource
	}
	return nil
}

func readSidecars(root *os.Root, sidecars sidecarSet) (map[string]any, *scanCover, []string) {
	fields := make(map[string]any)
	var warnings []string
	if name := sidecars[".lrc"]; name != "" {
		data, err := readBounded(root, name, maxLyrics)
		raw := string(data)
		if err == nil && utf8.ValidString(raw) && !strings.ContainsRune(raw, 0) {
			lines := timedLyrics(strings.TrimPrefix(raw, "\uFEFF"))
			if len(lines) > 0 {
				fields["lyrics"] = lyricValue{Source: "sidecar", Value: raw, Lines: lines}
			}
		}
		if _, ok := fields["lyrics"]; !ok {
			warnings = append(warnings, "lyrics_warning")
		}
	}
	for _, ext := range []string{".png", ".jpg", ".jpeg"} {
		name := sidecars[ext]
		if name == "" {
			continue
		}
		data, err := readBounded(root, name, maxCover)
		if err == nil {
			if cover := coverImage(data); cover != nil {
				fields["cover"] = textValue{Source: "sidecar", Value: cover.id}
				return fields, cover, warnings
			}
		}
		warnings = append(warnings, "cover_warning")
	}
	return fields, nil, warnings
}

func coverImage(data []byte) *scanCover {
	conf, format, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || conf.Width < 1 || conf.Height < 1 || conf.Width > 8192 || conf.Height > 8192 || conf.Width*conf.Height > 16<<20 {
		return nil
	}
	if _, _, err := image.Decode(bytes.NewReader(data)); err != nil {
		return nil
	}
	return &scanCover{id: digestBytes(data), mime: "image/" + format, data: data}
}
