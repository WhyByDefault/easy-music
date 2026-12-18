// 由 scripts/contract/generate.py 生成，请勿手改。
package main

type ServiceInfo struct {
	APIVersion string `json:"apiVersion"`
	Version    string `json:"version"`
	Audio      bool   `json:"audio"`
	Transcode  *bool  `json:"transcode,omitempty"`
	Relay      *bool  `json:"relay,omitempty"`
}

type Problem struct {
	Status    int    `json:"status"`
	Code      string `json:"code"`
	Detail    string `json:"detail"`
	RequestID string `json:"requestId"`
}
