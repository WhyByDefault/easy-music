package fixture

import (
	"encoding/json"
	"testing"
)

func TestComplexFixtureWireRoundTripAndForwardCompatibility(t *testing.T) {
	disc := 2
	gain := -6.5
	cursor := "eyJvZmZzZXQiOjIwfQ"
	trackID := "trk_001"
	page := TrackPage{
		Items: []TrackSummary{
			{
				TrackID:      trackID,
				Title:        "冬夜回声",
				Status:       "active",
				DurationMs:   245123,
				ReplayGainDb: &gain,
				Album: &AlbumRef{
					AlbumID:    "alb_001",
					Title:      "北风集",
					DiscNumber: &disc,
				},
				Artists: []ArtistRef{
					{ArtistID: "art_1", Name: "林深"},
					{ArtistID: "art_2", Name: "陈澈"},
				},
				TagGroups: [][]string{{"民谣", "夜色"}, {"国语"}},
				UpdatedAt: "2026-12-18T12:00:00Z",
			},
		},
		Limit:      20,
		HasMore:    true,
		NextCursor: &cursor,
		Warnings:   []string{"lyrics_warning"},
	}

	raw, err := json.Marshal(page)
	if err != nil {
		t.Fatalf("marshal TrackPage: %v", err)
	}
	var gotPage TrackPage
	if err := json.Unmarshal(raw, &gotPage); err != nil {
		t.Fatalf("unmarshal TrackPage: %v", err)
	}
	if len(gotPage.Items) != 1 || gotPage.Items[0].Album == nil || *gotPage.Items[0].Album.DiscNumber != 2 {
		t.Fatalf("unexpected nested album: %+v", gotPage)
	}
	if len(gotPage.Items[0].TagGroups) != 2 || gotPage.Items[0].TagGroups[0][1] != "夜色" {
		t.Fatalf("unexpected nested tagGroups: %+v", gotPage.Items[0].TagGroups)
	}
	if gotPage.NextCursor == nil || *gotPage.NextCursor != cursor {
		t.Fatalf("unexpected nextCursor: %+v", gotPage.NextCursor)
	}

	// 旧读者忽略新增未知可选字段
	var forwardPage TrackPage
	withUnknown := `{"items":[{"trackId":"trk_002","title":"海风","status":"active","durationMs":120000,"artists":[],"tagGroups":[["器乐"]],"updatedAt":"2026-12-18T12:30:00Z","futureScore":99}],"limit":20,"hasMore":false,"futureMeta":{"ver":2}}`
	if err := json.Unmarshal([]byte(withUnknown), &forwardPage); err != nil {
		t.Fatalf("unmarshal forward-compatible TrackPage: %v", err)
	}
	if forwardPage.HasMore || forwardPage.NextCursor != nil || len(forwardPage.Items) != 1 {
		t.Fatalf("unexpected forward TrackPage: %+v", forwardPage)
	}

	// 逐项上传与整批事件回环
	upload := UploadBatchResult{
		BatchID: "bat_1",
		Items: []UploadItemResult{
			{ItemID: "item_1", Status: "accepted", TrackID: &trackID},
			{
				ItemID: "item_2",
				Status: "failed",
				Error: &Problem{
					Status:    400,
					Code:      "invalid_audio",
					Detail:    "无法解析音频流",
					RequestID: "req-upload-1",
					Errors:    []FieldError{{Field: "files[1]", Code: "corrupt", Detail: "损坏的文件头"}},
				},
			},
		},
	}
	uploadRaw, err := json.Marshal(upload)
	if err != nil {
		t.Fatalf("marshal UploadBatchResult: %v", err)
	}
	var gotUpload UploadBatchResult
	if err := json.Unmarshal(uploadRaw, &gotUpload); err != nil {
		t.Fatalf("unmarshal UploadBatchResult: %v", err)
	}
	if len(gotUpload.Items) != 2 || gotUpload.Items[1].Error == nil || len(gotUpload.Items[1].Error.Errors) != 1 {
		t.Fatalf("unexpected UploadBatchResult: %+v", gotUpload)
	}

	eventsReq := PlayEventBatchRequest{
		Events: []PlayEventInput{
			{EventID: "evt_1", TrackID: trackID, ListenedMs: 31000, OccurredAt: "2026-12-18T12:35:00Z"},
		},
	}
	eventsRaw, err := json.Marshal(eventsReq)
	if err != nil {
		t.Fatalf("marshal PlayEventBatchRequest: %v", err)
	}
	var gotEvents PlayEventBatchRequest
	if err := json.Unmarshal(eventsRaw, &gotEvents); err != nil {
		t.Fatalf("unmarshal PlayEventBatchRequest: %v", err)
	}
	if len(gotEvents.Events) != 1 || gotEvents.Events[0].ListenedMs != 31000 {
		t.Fatalf("unexpected PlayEventBatchRequest: %+v", gotEvents)
	}
}
