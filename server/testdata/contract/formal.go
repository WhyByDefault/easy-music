// 正式契约验收的 Go 样例，从 server 目录以 go run ./testdata/contract/formal.go 运行。
package main

import (
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"os"
	"time"

	"github.com/yongchangsong/easy-music/server/internal/contract"
)

func read(client *http.Client, url string, status int, body any) (string, error) {
	response, err := client.Get(url)
	if err != nil {
		return "", err
	}
	defer response.Body.Close()
	requestID := response.Header.Get("X-Request-Id")
	if requestID == "" || response.Header.Get("Cache-Control") != "no-store" || response.StatusCode != status {
		return "", fmt.Errorf("HTTP 状态或标准响应头不符合契约，实际状态 %d", response.StatusCode)
	}
	return requestID, json.NewDecoder(response.Body).Decode(body)
}

func main() {
	if len(os.Args) != 2 {
		log.Fatal("需要正式服务的回环地址")
	}
	base := os.Args[1]
	client := &http.Client{Timeout: 5 * time.Second}
	var info contract.ServiceInfo
	if _, err := read(client, base+"/v1/info", http.StatusOK, &info); err != nil {
		log.Fatal(err)
	}
	if info.APIVersion != "v1" || info.Version == "" || !info.Audio {
		log.Fatal("服务说明字段不符合契约")
	}
	var problem contract.Problem
	requestID, err := read(client, base+"/v1/catalog/search?q=firstplay", http.StatusUnauthorized, &problem)
	if err != nil {
		log.Fatal(err)
	}
	if problem.Status != 401 || problem.Code != "unauthorized" || problem.Detail == "" || problem.RequestID != requestID {
		log.Fatal("权限拒绝正文与响应头不符合契约")
	}
	fmt.Println("Go 正式 HTTP 契约 200、401 通过")
}
