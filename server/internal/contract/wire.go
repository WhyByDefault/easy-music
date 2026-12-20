// 由 scripts/contract/generate.py 生成，请勿手改。
package contract

type BootstrapStatus struct {
	Initialized bool `json:"initialized"`
}

type BootstrapAdminRequest struct {
	SetupToken  string  `json:"setupToken"`
	Username    string  `json:"username"`
	Password    string  `json:"password"`
	DisplayName *string `json:"displayName,omitempty"`
	Transport   *string `json:"transport,omitempty"`
	DeviceName  *string `json:"deviceName,omitempty"`
}

type LoginRequest struct {
	Username   string  `json:"username"`
	Password   string  `json:"password"`
	Transport  *string `json:"transport,omitempty"`
	DeviceName *string `json:"deviceName,omitempty"`
}

type RefreshRequest struct {
	RefreshToken *string `json:"refreshToken,omitempty"`
}

type AuthUser struct {
	ID          string  `json:"id"`
	Username    string  `json:"username"`
	DisplayName string  `json:"displayName"`
	Role        string  `json:"role"`
	Status      string  `json:"status"`
	LastLoginAt *string `json:"lastLoginAt,omitempty"`
}

type SessionMeta struct {
	ID                string  `json:"id"`
	Transport         string  `json:"transport"`
	DeviceName        *string `json:"deviceName,omitempty"`
	AccessExpiresAt   string  `json:"accessExpiresAt"`
	RefreshExpiresAt  string  `json:"refreshExpiresAt"`
	AbsoluteExpiresAt string  `json:"absoluteExpiresAt"`
}

type AuthSessionResponse struct {
	User         AuthUser    `json:"user"`
	Session      SessionMeta `json:"session"`
	AccessToken  *string     `json:"accessToken,omitempty"`
	RefreshToken *string     `json:"refreshToken,omitempty"`
	CsrfToken    *string     `json:"csrfToken,omitempty"`
}

type CurrentAuthResponse struct {
	User    AuthUser    `json:"user"`
	Session SessionMeta `json:"session"`
}

type AdminStatus struct {
	Initialized  bool `json:"initialized"`
	ActiveUsers  int  `json:"activeUsers"`
	ActiveAdmins int  `json:"activeAdmins"`
}

type HealthStatus struct {
	Ready bool `json:"ready"`
}

type ServiceInfo struct {
	APIVersion            string  `json:"apiVersion"`
	Version               string  `json:"version"`
	Audio                 bool    `json:"audio"`
	Transcode             *bool   `json:"transcode,omitempty"`
	Relay                 *bool   `json:"relay,omitempty"`
	InstanceID            *string `json:"instanceId,omitempty"`
	Favorites             *bool   `json:"favorites,omitempty"`
	Playlists             *bool   `json:"playlists,omitempty"`
	PlaylistSubscriptions *bool   `json:"playlistSubscriptions,omitempty"`
	PlaylistCopy          *bool   `json:"playlistCopy,omitempty"`
}

type FieldError struct {
	Field  string `json:"field"`
	Code   string `json:"code"`
	Detail string `json:"detail"`
}

type Problem struct {
	Status    int          `json:"status"`
	Code      string       `json:"code"`
	Detail    string       `json:"detail"`
	RequestID string       `json:"requestId"`
	Errors    []FieldError `json:"errors,omitempty"`
}

type HealthProblem struct {
	Ready     bool         `json:"ready"`
	Status    int          `json:"status"`
	Code      string       `json:"code"`
	Detail    string       `json:"detail"`
	RequestID string       `json:"requestId"`
	Errors    []FieldError `json:"errors,omitempty"`
}

type CreateMemberRequest struct {
	Username    string  `json:"username"`
	Password    string  `json:"password"`
	DisplayName *string `json:"displayName,omitempty"`
	Role        string  `json:"role"`
}

type MemberStatusRequest struct {
	Status string `json:"status"`
}

type ResetPasswordRequest struct {
	Password string `json:"password"`
}

type ChangePasswordRequest struct {
	CurrentPassword string `json:"currentPassword"`
	NewPassword     string `json:"newPassword"`
}

type AuditSummary struct {
	OccurredAt string `json:"occurredAt"`
	Action     string `json:"action"`
	Outcome    string `json:"outcome"`
	Code       string `json:"code"`
	RequestID  string `json:"requestId"`
}

type MemberPage struct {
	Items      []AuthUser `json:"items"`
	NextCursor *string    `json:"nextCursor,omitempty"`
}

type SessionPage struct {
	Items      []SessionMeta `json:"items"`
	NextCursor *string       `json:"nextCursor,omitempty"`
}

type AuditPage struct {
	Items      []AuditSummary `json:"items"`
	NextCursor *string        `json:"nextCursor,omitempty"`
}

type CreateCatalogSourceRequest struct {
	Path  string  `json:"path"`
	Probe *string `json:"probe,omitempty"`
}

type CatalogSource struct {
	ID           string  `json:"id"`
	LatestScanID *string `json:"latestScanId,omitempty"`
	Status       *string `json:"status,omitempty"`
}

type CatalogSourcePage struct {
	Items      []CatalogSource `json:"items"`
	NextCursor *string         `json:"nextCursor,omitempty"`
}

type StartCatalogScanRequest struct {
	Mode string `json:"mode"`
}

type CatalogScanFinding struct {
	Code    string `json:"code"`
	FileKey string `json:"fileKey"`
}

type CatalogScan struct {
	ID             string               `json:"id"`
	SourceID       string               `json:"sourceId"`
	Mode           string               `json:"mode"`
	State          string               `json:"state"`
	Reason         *string              `json:"reason,omitempty"`
	Checkpoint     *string              `json:"checkpoint,omitempty"`
	Files          int64                `json:"files"`
	Unique         int64                `json:"unique"`
	Duplicates     int64                `json:"duplicates"`
	Parsed         int64                `json:"parsed"`
	Unsupported    int64                `json:"unsupported"`
	Errors         int64                `json:"errors"`
	LyricsWarnings int64                `json:"lyricsWarnings"`
	Findings       []CatalogScanFinding `json:"findings"`
	EmptyImpact    *CatalogEmptyImpact  `json:"emptyImpact,omitempty"`
}

type CatalogText struct {
	Value  string `json:"value"`
	Source string `json:"source"`
}

type CatalogNames struct {
	Value  []string `json:"value"`
	Source string   `json:"source"`
}

type CatalogNumber struct {
	Value  int64  `json:"value"`
	Source string `json:"source"`
}

type CatalogMetadata struct {
	Title        CatalogText    `json:"title"`
	Artists      *CatalogNames  `json:"artists,omitempty"`
	Album        *CatalogText   `json:"album,omitempty"`
	AlbumArtists *CatalogNames  `json:"albumArtists,omitempty"`
	Disc         *CatalogNumber `json:"disc,omitempty"`
	Track        *CatalogNumber `json:"track,omitempty"`
	Genre        *CatalogText   `json:"genre,omitempty"`
	Lyrics       *CatalogLyrics `json:"lyrics,omitempty"`
	Cover        *CatalogText   `json:"cover,omitempty"`
}

type CatalogTrack struct {
	ID       string          `json:"id"`
	Copies   int64           `json:"copies"`
	Metadata CatalogMetadata `json:"metadata"`
}

type CatalogTrackPage struct {
	Items      []CatalogTrack `json:"items"`
	NextCursor *string        `json:"nextCursor,omitempty"`
}

type CatalogCopy struct {
	SourceID string          `json:"sourceId"`
	FileKey  string          `json:"fileKey"`
	Metadata CatalogMetadata `json:"metadata"`
}

type CatalogCopyPage struct {
	Items      []CatalogCopy `json:"items"`
	NextCursor *string       `json:"nextCursor,omitempty"`
}

type CatalogLyricWord struct {
	AtMs int64  `json:"atMs"`
	Text string `json:"text"`
}

type CatalogLyricLine struct {
	AtMs  int64              `json:"atMs"`
	Text  string             `json:"text"`
	Words []CatalogLyricWord `json:"words,omitempty"`
}

type CatalogLyrics struct {
	Value  string             `json:"value"`
	Source string             `json:"source"`
	Lines  []CatalogLyricLine `json:"lines,omitempty"`
}

type CatalogFindingPage struct {
	Items      []CatalogScanFinding `json:"items"`
	NextCursor *string              `json:"nextCursor,omitempty"`
}

type CatalogEmptyImpact struct {
	Copies                   int64  `json:"copies"`
	Tracks                   int64  `json:"tracks"`
	TracksWithoutOtherCopies int64  `json:"tracksWithoutOtherCopies"`
	ExpiresAt                string `json:"expiresAt"`
}

type CatalogTrackAvailability struct {
	ID         string  `json:"id"`
	Status     string  `json:"status"`
	Copies     int64   `json:"copies"`
	DelistedAt *string `json:"delistedAt,omitempty"`
	RestoredAt *string `json:"restoredAt,omitempty"`
}

type CatalogUploadItem struct {
	ItemID  string  `json:"itemId"`
	Status  string  `json:"status"`
	TrackID *string `json:"trackId,omitempty"`
	Code    *string `json:"code,omitempty"`
}

type CatalogUploadBatch struct {
	BatchID string              `json:"batchId"`
	Items   []CatalogUploadItem `json:"items"`
}

type MemberTrack struct {
	ID       string          `json:"id"`
	Copies   int64           `json:"copies"`
	Status   string          `json:"status"`
	Metadata CatalogMetadata `json:"metadata"`
}

type MemberTrackPage struct {
	Items      []MemberTrack `json:"items"`
	NextCursor *string       `json:"nextCursor,omitempty"`
	Total      int64         `json:"total"`
}

type MemberCatalogGroup struct {
	ID           string   `json:"id"`
	Name         string   `json:"name"`
	TrackCount   int64    `json:"trackCount"`
	AlbumArtists []string `json:"albumArtists,omitempty"`
	SourceAlias  *string  `json:"sourceAlias,omitempty"`
	RelativePath *string  `json:"relativePath,omitempty"`
	ParentID     *string  `json:"parentId,omitempty"`
}

type MemberCatalogGroupPage struct {
	Items      []MemberCatalogGroup `json:"items"`
	NextCursor *string              `json:"nextCursor,omitempty"`
	Total      int64                `json:"total"`
}

type MemberSearchPage struct {
	Items      []MemberTrack `json:"items"`
	NextCursor *string       `json:"nextCursor,omitempty"`
	Truncated  bool          `json:"truncated"`
}

type MemberSearchRebuild struct {
	Indexed int64 `json:"indexed"`
}

type PlayEventInput struct {
	EventID  string `json:"eventId"`
	TrackID  string `json:"trackId"`
	PlayedAt string `json:"playedAt"`
}

type PlayEventBatchRequest struct {
	Events []PlayEventInput `json:"events"`
}

type PlayEventBatchResult struct {
	Accepted     int `json:"accepted"`
	Deduplicated int `json:"deduplicated"`
}

type PlayEventRecord struct {
	EventID    string `json:"eventId"`
	TrackID    string `json:"trackId"`
	PlayedAt   string `json:"playedAt"`
	ReceivedAt string `json:"receivedAt"`
}

type PlayEventPage struct {
	Items      []PlayEventRecord `json:"items"`
	NextCursor *string           `json:"nextCursor,omitempty"`
	Total      int64             `json:"total"`
}

type AdminTranscodeStatus struct {
	Enabled            bool     `json:"enabled"`
	ConfiguredMaxJobs  int      `json:"configuredMaxJobs"`
	EffectiveMaxJobs   int      `json:"effectiveMaxJobs"`
	ActiveJobs         int      `json:"activeJobs"`
	WaitingRequests    int      `json:"waitingRequests"`
	MaxWaitingQueue    int      `json:"maxWaitingQueue"`
	CacheMaxBytes      int64    `json:"cacheMaxBytes"`
	CacheUsedBytes     int64    `json:"cacheUsedBytes"`
	CacheEntryCount    int      `json:"cacheEntryCount"`
	CleanupScope       string   `json:"cleanupScope"`
	SupportedQualities []string `json:"supportedQualities"`
	ProfileVersion     string   `json:"profileVersion"`
}

type AdminDegradedSource struct {
	ID           string `json:"id"`
	Status       string `json:"status"`
	LatestScanID string `json:"latestScanId"`
}

type AdminOverview struct {
	SampledAt         string                `json:"sampledAt"`
	TotalTracks       int64                 `json:"totalTracks"`
	ActiveTracks      int64                 `json:"activeTracks"`
	DelistedTracks    int64                 `json:"delistedTracks"`
	UnavailableTracks int64                 `json:"unavailableTracks"`
	MissingTracks     int64                 `json:"missingTracks"`
	SourceCount       int64                 `json:"sourceCount"`
	DegradedSources   []AdminDegradedSource `json:"degradedSources"`
	Transcode         AdminTranscodeStatus  `json:"transcode"`
}

type AdminConfigEntry struct {
	Key       string `json:"key"`
	Value     string `json:"value"`
	Source    string `json:"source"`
	Locked    bool   `json:"locked"`
	Sensitive bool   `json:"sensitive"`
}

type AdminDiagnosticError struct {
	At        string  `json:"at"`
	RequestID string  `json:"requestId"`
	Route     string  `json:"route"`
	Status    int     `json:"status"`
	Code      string  `json:"code"`
	LatencyMs float64 `json:"latencyMs"`
}

type AdminDiagnostics struct {
	SampledAt       string                 `json:"sampledAt"`
	Config          []AdminConfigEntry     `json:"config"`
	DegradedSources []AdminDegradedSource  `json:"degradedSources"`
	RecentErrors    []AdminDiagnosticError `json:"recentErrors"`
}

type AssetTrack struct {
	TrackID string `json:"trackId"`
	Title   string `json:"title"`
	Artist  string `json:"artist"`
	Status  string `json:"status"`
}

type FavoritePage struct {
	Items      []AssetTrack `json:"items"`
	NextCursor *string      `json:"nextCursor,omitempty"`
}

type PlaylistSummary struct {
	ID          string `json:"id"`
	Title       string `json:"title"`
	Description string `json:"description"`
	Public      bool   `json:"public"`
	Version     int64  `json:"version"`
	Owned       bool   `json:"owned"`
	Subscribed  bool   `json:"subscribed"`
	HasCover    bool   `json:"hasCover"`
}

type PlaylistPage struct {
	Items      []PlaylistSummary `json:"items"`
	NextCursor *string           `json:"nextCursor,omitempty"`
}

type PlaylistDetail struct {
	Playlist PlaylistSummary `json:"playlist"`
	Tracks   []AssetTrack    `json:"tracks"`
}

type PlaylistCreate struct {
	Title       string `json:"title"`
	Description string `json:"description"`
}

type PlaylistUpdate struct {
	Version     int64    `json:"version"`
	Title       string   `json:"title"`
	Description string   `json:"description"`
	Public      bool     `json:"public"`
	TrackIds    []string `json:"trackIds"`
}
