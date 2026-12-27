# 序澜 · 企业数字资产管理与分发平台

序澜面向内部售后团队。资料负责人维护工作稿，技术审核和翻译校对分别把关。分发专员按人员、服务机型和工作语言预览实际名单，批准后发放。员工从收件箱阅读和签收。主管可以追查缺口、催办、补发和处理错误版本。

**业务工程版 V23** 支持两种运行方式。本机试点使用虚构企业、人员与演练数据。独立部署包使用同源前端、空企业初始化和本机监控端点，拒绝启用演示数据。已完成本机隔离验证，正式环境仍需现场验收。

## 在这台电脑上打开

1. 双击 [启动序澜.cmd](./启动序澜.cmd)，或直接访问已启动的 [序澜工作台](http://127.0.0.1:5180/)。
2. 打开本机目录 `.runtime/登录信息.txt`。首选企业代码 `HAILAN`、工号 `owner`，使用其中的本机初始密码。密码修改后以新密码为准。登录文件仅在启动后存在，不随源码分发。
3. 从工作台打开 **B-031 · C200 调试手册 · B 型换版**。首次样本中应看到 12 名候选、9 人应发、7 人可发、2 人缺日文、1 人保留原版和 2 人排除。先核对，再决定是否在演练环境推进。若要保留开场状态，请让这个批次保持草稿，也先保留对应日文校对任务。
4. 在资产库查看 A-017 的 V2 和 V3，切换到 `E001` 可以查看已结案 B-030 的 V2 与签收记录。多角色同时演示请使用不同浏览器配置文件，避免同源会话相互覆盖。
5. 按需双击 [停止序澜.cmd](./停止序澜.cmd)。本地数据与文件保留，重新启动会复用它们。不要移动已初始化的项目目录或删除 `.runtime`。

本机流程见 [试点手册](./docs/试点手册.md) 和 [早期试点验收记录](./docs/验收记录.md)。V23 接口与升级见 [接口与迁移说明](./docs/api.md)。第一次用新代码连接已有库时 Flyway 会迁移，保留旧环境时应先在隔离副本验证，操作见 [部署与恢复](./docs/部署与恢复.md)。

## 新电脑首次启动

以下为 Windows PowerShell 操作，在解压后的项目根目录执行。首次启动需要能下载 Maven、npm 与 Python 依赖。

| 所需组件 | 本机验证环境与说明 |
| --- | --- |
| Java | Temurin JDK 21.0.12.1，配置 `JAVA_HOME` 和 `PATH`。仓库自带 Maven Wrapper 3.9.15 |
| Node.js | 已用 Node 24.6.0 和 npm 11.5.1。版本范围见 [前端构建清单](./frontend/package.json) |
| MySQL | 8.0.40。提供 `mysqld`、`mysqladmin`，恢复演练还需要同目录的 `mysql` 和 `mysqldump`。找不到 `mysqld` 时设置环境变量 `MYSQLD` 为可执行文件完整路径 |
| Redis | 可用的本地 `redis-server` 可执行文件。找不到时设置环境变量 `REDIS_SERVER` 为完整路径，无需预先启动实例 |
| Python | 3.11 及以上，本机用 3.13。依赖见 [requirements.txt](./scripts/requirements.txt)。演示图使用本机中日文字体，缺失时可用 `XULAN_FONT` 指向支持中日文的字体 |
| 媒体与浏览器 | MP4 校验需要 FFprobe。自动化测试优先使用 Chrome，可指定 `CHROME_PATH`，或安装 Playwright Chromium |

```powershell
python -m pip install -r scripts/requirements.txt
python -X utf8 scripts/dev.py start --reuse
python -X utf8 scripts/dev.py status
```

启动器创建独立的本地 MySQL 数据目录和 Redis 配置，只监听回环地址。端口占用或检测到不属于本项目的进程时会停止启动。原有系统数据库不需要改端口。首次启动会编译后端、按锁文件安装前端依赖、运行迁移并通过业务接口生成示例。已有初始化完成标记时保留现状。

| 本机端口 | 用途 |
| --- | --- |
| 5180 / 8781 | 开发页面与开发 API，页面同源代理 `/api` |
| 33179 / 16389 | 本项目 MySQL 与 Redis，开发和测试分别使用独立数据库、账号及缓存命名空间 |
| 5181 / 8782 | 仅用于隔离的浏览器流程和测试 API，测试完成后可关闭 |

```powershell
python -X utf8 scripts/dev.py stop
```

`start --reuse --open` 会在就绪后打开默认浏览器。`start` 强制重建后端，`start --reuse` 会核对构建时间和运行中的包，重复打开可复用进程。`start --no-pilot` 跳过示例资料和批次的生成，仍会初始化本地示例企业。若各账号已经改过密码，不要通过删除状态文件尝试重置。

## 源码与数据

| 目录 | 内容 |
| --- | --- |
| [frontend](./frontend/README.md) | Vue 3、TypeScript、Vite 6。页面、路由、请求、权限状态、通用抽屉与预览组件 |
| [backend](./backend/pom.xml) | Spring Boot 3.5.16 模块化单体，Spring JDBC、Flyway、Redis、BCrypt、PDFBox、POI |
| [业务代码](./backend/src/main/java/cn/xulan/) | `identity`、`org`、`storage`、`asset`、`review`、`delivery`、`workspace`、`ops` 与公共组件 |
| [迁移](./backend/src/main/resources/db/migration/) | V1 至 V23。业务记录与恢复状态入 MySQL，Redis 仅缓存可重建字典 |
| [脚本](./scripts/) | 本机启动、虚构数据生成、接口回归、真实浏览器、负载和备份恢复 |
| [成员 Excel 模板](./backend/src/main/resources/templates/members.xlsx) · [CSV 模板](./backend/src/main/resources/templates/members.csv) | 表头与三行多语种样例，实际导入前替换示例 |
| [需求规格](./requirements.md) · [工程约定](./AGENTS.md) · [产品规划原件](./docs/企业数字资产管理与分发平台_产品规划.docx) | 原始范围与验收依据 |

`.runtime` 放在本机，含随机凭据、登录提示、运行包、文件、状态、日志及测试截图。Windows 的 MySQL 目录在 `%LOCALAPPDATA%\Xulan\<项目路径摘要>\mysql\data`，启动器会打印具体位置。两者须一起保护。源码包不包含这些内容，也不包含依赖目录或已编译包。

## 开发与复测

先按上文安装依赖。下面的验证命令会在 `xulan_test` 累积合成数据、建立临时故障、重启测试服务及创建短期恢复库。请按顺序执行，避免同时运行多套修改数据的测试。勿用 `python -O` 跳过断言。

```powershell
python -X utf8 scripts/dev.py verify
$env:XULAN_SCHEDULE_TEST = '1'
python -X utf8 scripts/dev.py test --no-build
foreach ($suite in 'a','reviews','b','governance','edges','boundaries','assignments','catalog','attachments','directory','recovery') {
    python -X utf8 -u "scripts/check_$suite.py"
    if ($LASTEXITCODE -ne 0) { throw "验收失败 $suite" }
}
python -X utf8 -u scripts/check_scale.py
python -X utf8 -u scripts/browser_flow.py
python -X utf8 -u scripts/check_restore.py
```

`verify` 执行 `mvnw.cmd verify -Dxulan.integration=true`，包含真实 MySQL 事务测试。`check_restore.py` 会先停测试 API，核对数据库与文件并验证撤权，最后清理本次临时库。`browser_flow.py` 依赖 Chrome 或 Chromium，缺失时可运行 `python -m playwright install chromium`。开发样例已启动时，可另行运行 `python -X utf8 scripts/browser_smoke.py`。它会登录多个虚构身份并查看资料，可能产生登录、最近访问和文件交付痕迹，不提交批次或代签。

下列回归各自建立临时库，需保留项目 MySQL 和 Redis 运行，并先构建当前后端。按顺序运行，避免共用恢复日志。已有 V11 本机试点库及对应文件、开发服务已停止时，可单独运行 `python -X utf8 scripts/check_upgrade.py`，验证从旧库复制出的副本。

```powershell
foreach ($suite in 'business','tracking','cluster','storage','media','history','online_backup') {
    python -X utf8 -u "scripts/check_$suite.py"
    if ($LASTEXITCODE -ne 0) { throw "回归失败 $suite" }
}
```

```powershell
Push-Location frontend
npm run format:check
npm run typecheck
npm run test:unit
npm run build
npm audit --registry=https://registry.npmjs.org
Pop-Location
```

## 生成交付包

执行 `python -X utf8 scripts/package_release.py`，会在 `交付` 下生成源码 ZIP 和同名 SHA-256 校验文件。脚本只收录源码、构建清单、迁移、模板、原规划和指定文档，核对相对链接和文件摘要，自动排除本机进程、密码、业务数据与依赖缓存。用 `python -X utf8 scripts/package_release.py --check` 可对照当前源码复核已有包。解压到独立目录后再按上文准备环境，避免覆盖正在使用的目录。

在本项目 MySQL 和 Redis 已运行时，可再执行 `python -X utf8 scripts/check_release.py`。它对照当前源码核验 ZIP，在临时空目录执行 Maven 打包、`npm ci` 与前端构建，再用独立临时库从零迁移并两次初始化示例，核对批次、回执和产品系列。结束后清理临时库和目录，保留正在使用的开发服务。

## 上线边界

## 独立部署包

在项目根目录使用 `python -X utf8 -u scripts/build_deploy.py --ci` 构建含前端静态资源的 `backend/target/xulan-deploy.jar` 和 SHA-256。项目 MySQL、Redis 及 Chromium 可用时，运行 `python -X utf8 -u scripts/check_deployment.py`，在本机临时库验证 HTTPS、空企业初始化、发放签收、监控与重启。参数、恢复顺序及告警分别见 [部署与恢复](./docs/部署与恢复.md) 和 [监控与告警](./docs/监控与告警.md)。

本机启动器启用虚构样本和本机 HTTP。请勿在公网暴露 Vite、数据库、Redis、管理端口或示例账号。真实部署需独立的 HTTPS 同源入口、受保护的凭据与存储、权限审批和受监督的备份恢复。本期只提供站内交付。外部门户、自动翻译、实时共同编辑、桌面同步及正文全文检索不在本期范围。
