package contract

import (
	"encoding/json"
	"testing"
)

func TestServiceInfoAndProblemWireRoundTrip(t *testing.T) {
	transcode := false
	relay := false
	info := ServiceInfo{
		APIVersion: "v1",
		Version:    "0.1.0-dev",
		Audio:      false,
		Transcode:  &transcode,
		Relay:      &relay,
	}
	raw, err := json.Marshal(info)
	if err != nil {
		t.Fatalf("marshal ServiceInfo: %v", err)
	}
	var gotInfo ServiceInfo
	if err := json.Unmarshal(raw, &gotInfo); err != nil {
		t.Fatalf("unmarshal ServiceInfo: %v", err)
	}
	if gotInfo.APIVersion != "v1" || gotInfo.Version != "0.1.0-dev" || gotInfo.Audio || gotInfo.Transcode == nil || *gotInfo.Transcode || gotInfo.Relay == nil || *gotInfo.Relay {
		t.Fatalf("unexpected ServiceInfo round-trip: %+v", gotInfo)
	}

	// 旧读者忽略新增未知可选字段
	var forwardInfo ServiceInfo
	payload := `{"apiVersion":"v1","version":"0.1.0-dev","audio":true,"futureFlag":true,"futureNested":{"k":[1,2]}}`
	if err := json.Unmarshal([]byte(payload), &forwardInfo); err != nil {
		t.Fatalf("unmarshal ServiceInfo with unknown optional fields: %v", err)
	}
	if !forwardInfo.Audio || forwardInfo.Transcode != nil || forwardInfo.Relay != nil {
		t.Fatalf("unexpected forward-compatible ServiceInfo: %+v", forwardInfo)
	}

	// Problem 无 errors 时省略该可选数组；含 errors 时保留字段级明细
	prob := Problem{
		Status:    503,
		Code:      "not_ready",
		Detail:    "数据目录不可写",
		RequestID: "req-1",
	}
	probRaw, err := json.Marshal(prob)
	if err != nil {
		t.Fatalf("marshal Problem: %v", err)
	}
	var probMap map[string]any
	if err := json.Unmarshal(probRaw, &probMap); err != nil {
		t.Fatalf("unmarshal Problem map: %v", err)
	}
	if _, exists := probMap["errors"]; exists {
		t.Fatalf("expected empty errors omitted in Problem JSON: %s", probRaw)
	}

	probWithErrors := Problem{
		Status:    400,
		Code:      "invalid_argument",
		Detail:    "参数校验失败",
		RequestID: "req-2",
		Errors: []FieldError{
			{Field: "limit", Code: "out_of_range", Detail: "单页上限为 100"},
		},
	}
	errRaw, err := json.Marshal(probWithErrors)
	if err != nil {
		t.Fatalf("marshal Problem with errors: %v", err)
	}
	var gotProb Problem
	if err := json.Unmarshal(errRaw, &gotProb); err != nil {
		t.Fatalf("unmarshal Problem with errors: %v", err)
	}
	if len(gotProb.Errors) != 1 || gotProb.Errors[0].Field != "limit" || gotProb.Errors[0].Code != "out_of_range" {
		t.Fatalf("unexpected Problem errors: %+v", gotProb.Errors)
	}
}
