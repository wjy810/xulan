# 序澜前端

页面使用 Vue 3、TypeScript、Vite 6、Vue Router 和 Lucide。先读 [项目运行说明](../README.md)，用根目录的启动器同时启动 API、数据库、缓存和页面，并从本机登录文件获得首次访问所需的信息。

- 已验证 Node.js 24.6.0 和 npm 11.5.1。引擎范围为 `^22.12.0 || ^24.0.0 || >=26.0.0`，以 [package.json](./package.json) 与 [锁文件](./package-lock.json) 为准。
- 开发入口是 [本机 5180](http://127.0.0.1:5180/)，同源 `/api` 转发到 `127.0.0.1:8781`。登录使用 HttpOnly Cookie，写操作由请求层附加 CSRF 和请求编号。
- [端到端配置](./vite.e2e.config.ts) 使用 5181 和 8782，仅供 [隔离浏览器流程](../scripts/browser_flow.py) 使用。请按根目录说明先准备数据和调度服务。
- [路由与权限](./src/router/index.ts)、[请求封装](./src/api/client.ts)、[接口类型](./src/types/domain.ts) 与 [接口说明](../docs/api.md) 可对照阅读。

## 独立开发

在 `frontend` 目录下运行。使用启动器时无需重复运行 `npm ci` 或另开 Vite。

```powershell
npm ci
npm run dev
```

## 检查与构建

```powershell
npm run format:check
npm run typecheck
npm run test:unit
npm run build
```

`build` 先做类型检查，再生成 `dist`。部署静态构建时，页面路由回退到 `index.html`，`/api` 由同源反向代理交给后端。权限、名单、签收和撤权均由服务端复核。
