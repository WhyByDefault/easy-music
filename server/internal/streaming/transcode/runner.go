package transcode

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"math"
	"os"
	"os/exec"
	"strconv"
	"time"
)

// SourceProbe 描述源音频首音频流的探测结果。
type SourceProbe struct {
	Codec       string
	BitrateBps  int64
	DurationSec float64
}

// OutputProbe 描述转码产物的完整性探测结果。
type OutputProbe struct {
	Codec       string
	BitrateBps  int64
	DurationSec float64
	Frames      int64
	ReadPackets int64
}

// ToolRunner 抽象受控的媒体探测与 AAC 转码执行器。
type ToolRunner interface {
	ProbeSource(ctx context.Context, in *os.File, demuxer string) (SourceProbe, error)
	EncodeAAC(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error
	VerifyOutput(ctx context.Context, path string, expectedDuration float64) (OutputProbe, error)
}

var errInvalidMedia = errors.New("媒体探测或校验失败")

const (
	maxProbeBytes       = 512 << 10
	maxAllowedDuration  = 12 * 3600.0
	minDurationDeltaSec = 0.15
)

type execToolRunner struct {
	ffmpeg  string
	ffprobe string
}

func newExecToolRunner(ffmpegPath, ffprobePath string) *execToolRunner {
	if ffmpegPath == "" {
		ffmpegPath = "ffmpeg"
	}
	if ffprobePath == "" {
		ffprobePath = "ffprobe"
	}
	return &execToolRunner{ffmpeg: ffmpegPath, ffprobe: ffprobePath}
}

func sanitizedEnv() []string {
	return []string{"PATH=" + os.Getenv("PATH"), "LC_ALL=C"}
}

type limitedWriter struct {
	buf bytes.Buffer
	max int
}

func (w *limitedWriter) Write(p []byte) (int, error) {
	if len(p) > w.max-w.buf.Len() {
		return 0, errInvalidMedia
	}
	return w.buf.Write(p)
}

type ffprobeResult struct {
	Format struct {
		Duration string `json:"duration"`
	} `json:"format"`
	Streams []struct {
		CodecName     string `json:"codec_name"`
		BitRate       string `json:"bit_rate"`
		Duration      string `json:"duration"`
		NBFrames      string `json:"nb_frames"`
		NBReadPackets string `json:"nb_read_packets"`
	} `json:"streams"`
}

func (r *execToolRunner) ProbeSource(ctx context.Context, in *os.File, demuxer string) (SourceProbe, error) {
	if in == nil {
		return SourceProbe{}, errInvalidMedia
	}
	if _, err := in.Seek(0, io.SeekStart); err != nil {
		return SourceProbe{}, err
	}
	args := []string{
		"-v", "error",
		"-protocol_whitelist", "file",
	}
	if demuxer != "" {
		args = append(args, "-f", demuxer)
	}
	args = append(args,
		"-select_streams", "a:0",
		"-show_entries", "stream=codec_name,bit_rate,duration:format=duration",
		"-of", "json",
		"/dev/fd/3",
	)
	var stdout, stderr limitedWriter
	stdout.max = maxProbeBytes
	stderr.max = 64 << 10

	cmd := exec.CommandContext(ctx, r.ffprobe, args...)
	cmd.Stdin = nil
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	cmd.Env = sanitizedEnv()
	cmd.ExtraFiles = []*os.File{in}
	cmd.WaitDelay = time.Second
	if err := cmd.Run(); err != nil || stderr.buf.Len() > 0 {
		return SourceProbe{}, errInvalidMedia
	}

	var parsed ffprobeResult
	if err := json.Unmarshal(stdout.buf.Bytes(), &parsed); err != nil || len(parsed.Streams) != 1 {
		return SourceProbe{}, errInvalidMedia
	}
	s := parsed.Streams[0]
	var rate int64
	if s.BitRate != "" {
		if v, err := strconv.ParseInt(s.BitRate, 10, 64); err == nil && v > 0 {
			rate = v
		}
	}
	durRaw := s.Duration
	if durRaw == "" {
		durRaw = parsed.Format.Duration
	}
	dur, err := strconv.ParseFloat(durRaw, 64)
	if err != nil || !(dur > 0 && dur <= maxAllowedDuration) {
		return SourceProbe{}, errInvalidMedia
	}
	return SourceProbe{
		Codec:       s.CodecName,
		BitrateBps:  rate,
		DurationSec: dur,
	}, nil
}

func (r *execToolRunner) EncodeAAC(ctx context.Context, in *os.File, demuxer string, quality Quality, outPath string) error {
	kbps := quality.BitrateKbps()
	if in == nil || kbps <= 0 || outPath == "" {
		return errInvalidMedia
	}
	if _, err := in.Seek(0, io.SeekStart); err != nil {
		return err
	}
	args := []string{
		"-v", "error",
		"-nostdin",
		"-xerror",
		"-y",
		"-protocol_whitelist", "file",
	}
	if demuxer != "" {
		args = append(args, "-f", demuxer)
	}
	args = append(args,
		"-i", "/dev/fd/3",
		"-map", "0:a:0",
		"-c:a", "aac",
		"-b:a", strconv.Itoa(kbps)+"k",
		"-movflags", "+faststart",
		"-f", "mp4",
		outPath,
	)
	var stderr limitedWriter
	stderr.max = 64 << 10

	cmd := exec.CommandContext(ctx, r.ffmpeg, args...)
	cmd.Stdin = nil
	cmd.Stdout = io.Discard
	cmd.Stderr = &stderr
	cmd.Env = sanitizedEnv()
	cmd.ExtraFiles = []*os.File{in}
	cmd.WaitDelay = time.Second
	if err := cmd.Run(); err != nil || stderr.buf.Len() > 0 {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return errInvalidMedia
	}
	return nil
}

func (r *execToolRunner) VerifyOutput(ctx context.Context, path string, expectedDuration float64) (OutputProbe, error) {
	if path == "" {
		return OutputProbe{}, errInvalidMedia
	}
	args := []string{
		"-v", "error",
		"-protocol_whitelist", "file",
		"-select_streams", "a:0",
		"-show_entries", "stream=codec_name,bit_rate,duration,nb_frames,nb_read_packets",
		"-count_packets",
		"-of", "json",
		path,
	}
	var stdout, stderr limitedWriter
	stdout.max = maxProbeBytes
	stderr.max = 64 << 10

	cmd := exec.CommandContext(ctx, r.ffprobe, args...)
	cmd.Stdin = nil
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	cmd.Env = sanitizedEnv()
	cmd.WaitDelay = time.Second
	if err := cmd.Run(); err != nil || stderr.buf.Len() > 0 {
		return OutputProbe{}, errInvalidMedia
	}

	var parsed ffprobeResult
	if err := json.Unmarshal(stdout.buf.Bytes(), &parsed); err != nil || len(parsed.Streams) != 1 {
		return OutputProbe{}, errInvalidMedia
	}
	s := parsed.Streams[0]
	rate, rateErr := strconv.ParseInt(s.BitRate, 10, 64)
	dur, durErr := strconv.ParseFloat(s.Duration, 64)
	frames, frameErr := strconv.ParseInt(s.NBFrames, 10, 64)
	packets, packetErr := strconv.ParseInt(s.NBReadPackets, 10, 64)
	if rateErr != nil || durErr != nil || frameErr != nil || packetErr != nil {
		return OutputProbe{}, errInvalidMedia
	}
	probe := OutputProbe{
		Codec:       s.CodecName,
		BitrateBps:  rate,
		DurationSec: dur,
		Frames:      frames,
		ReadPackets: packets,
	}
	if !validOutputProbe(probe, expectedDuration) {
		return OutputProbe{}, errInvalidMedia
	}
	return probe, nil
}

func validOutputProbe(p OutputProbe, expectedDuration float64) bool {
	if p.Codec != "aac" || p.BitrateBps <= 0 || !(p.DurationSec > 0 && p.DurationSec <= maxAllowedDuration) {
		return false
	}
	if p.Frames <= 0 || p.ReadPackets <= 0 || p.Frames != p.ReadPackets {
		return false
	}
	if expectedDuration > 0 {
		tolerance := math.Max(minDurationDeltaSec, expectedDuration*0.01)
		if math.Abs(p.DurationSec-expectedDuration) > tolerance {
			return false
		}
	}
	return true
}
