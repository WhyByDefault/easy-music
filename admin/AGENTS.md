# 管理后台

改界面时查[管理端设计](DESIGN.md)，改权限时核对[角色矩阵](../docs/product/requirements.md)。账号、曲库与试听按[管理后台规格](../docs/specs/p1/s6-admin.md)先验证契约。已落地技术栈（Q57）为 React 19、TypeScript 5.9、Vite 8 与 Tailwind CSS v4，离线产物经 `npm --prefix admin run build` 输出至 `server/internal/adminui/dist/` 并随纯 Go 服务内嵌于 `/admin/`（零外链 CDN）。P0 样例仅供复验。

- 网络层直接消费生成的 [contract/wire.ts](contract/wire.ts)，禁止手改生成物；禁用外部服务时不发相关请求。
- 改动 `admin/src/` 后须使用 Node.js 22.23.4 运行 `npm --prefix admin run typecheck`、`npm --prefix admin test` 与 `npm --prefix admin run build`，同步更新内嵌产物后再运行 Go 侧 `server/internal/adminui` 测试与根目录 `./scripts/check.sh`。
- 浏览器中验证链接直达、会话失效清屏、过期续期/退出与权限拒绝；管理端试听走受保护的共享曲库接口。
- 表单、任务和破坏性操作均要验证失败、取消、重试与回读，桌面和 375px 手机尺寸分别留证。
