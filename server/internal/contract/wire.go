// 由 scripts/contract/generate.py 生成，请勿手改。
package contract

type HealthStatus struct {
	Ready bool `json:"ready"`
}

type ServiceInfo struct {
	APIVersion string `json:"apiVersion"`
	Version    string `json:"version"`
	Audio      bool   `json:"audio"`
	Transcode  *bool  `json:"transcode,omitempty"`
	Relay      *bool  `json:"relay,omitempty"`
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
