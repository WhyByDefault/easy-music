//go:build !darwin && !linux

package platform

// checkLocalFS 在非 Linux/macOS 平台上跳过自动判定，由部署检查说明人工核验本地存储。
func checkLocalFS(string) error {
	return nil
}
