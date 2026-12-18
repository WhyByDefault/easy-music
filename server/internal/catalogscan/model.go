package catalogscan

// SQLite 持久化进度和扫描结果的字段独立于 HTTP 传输契约。
type scanJob struct {
	ID             string        `json:"id"`
	SourceID       string        `json:"sourceId"`
	Mode           string        `json:"mode"`
	State          string        `json:"state"`
	Reason         *string       `json:"reason,omitempty"`
	Checkpoint     *string       `json:"checkpoint,omitempty"`
	Files          int64         `json:"files"`
	Unique         int64         `json:"unique"`
	Duplicates     int64         `json:"duplicates"`
	Parsed         int64         `json:"parsed"`
	Unsupported    int64         `json:"unsupported"`
	Errors         int64         `json:"errors"`
	LyricsWarnings int64         `json:"lyricsWarnings"`
	Findings       []scanFinding `json:"findings"`
	Empty          *emptyScan    `json:"empty,omitempty"`
	pending        []scanFinding
}

type emptyScan struct {
	Snapshot   string      `json:"snapshot"`
	Impact     emptyImpact `json:"impact"`
	ImpactHash string      `json:"impactHash"`
}

type emptyImpact struct {
	Copies                   int64  `json:"copies"`
	Tracks                   int64  `json:"tracks"`
	TracksWithoutOtherCopies int64  `json:"tracksWithoutOtherCopies"`
	ExpiresAt                string `json:"expiresAt"`
}

type scanFinding struct {
	Code    string `json:"code"`
	FileKey string `json:"fileKey"`
}

type trackMetadata struct {
	Title        textValue    `json:"title"`
	Artists      *nameValues  `json:"artists,omitempty"`
	Album        *textValue   `json:"album,omitempty"`
	AlbumArtists *nameValues  `json:"albumArtists,omitempty"`
	Disc         *numberValue `json:"disc,omitempty"`
	Track        *numberValue `json:"track,omitempty"`
	Genre        *textValue   `json:"genre,omitempty"`
	Lyrics       *lyricValue  `json:"lyrics,omitempty"`
	Cover        *textValue   `json:"cover,omitempty"`
}

type textValue struct {
	Value  string `json:"value"`
	Source string `json:"source"`
}

type nameValues struct {
	Value  []string `json:"value"`
	Source string   `json:"source"`
}

type numberValue struct {
	Value  int64  `json:"value"`
	Source string `json:"source"`
}

type lyricValue struct {
	Value  string      `json:"value"`
	Source string      `json:"source"`
	Lines  []lyricLine `json:"lines,omitempty"`
}

type lyricLine struct {
	AtMs  int64       `json:"atMs"`
	Text  string      `json:"text"`
	Words []lyricWord `json:"words,omitempty"`
}

type lyricWord struct {
	AtMs int64  `json:"atMs"`
	Text string `json:"text"`
}
