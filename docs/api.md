# 序澜接口与迁移说明

以下路径统一以 `/api` 开头。示例省略前缀。接口按使用顺序分组，字段类型可对照 [前端类型](../frontend/src/types/domain.ts)、[请求封装](../frontend/src/api/client.ts) 和 [服务端代码](../backend/src/main/java/cn/xulan/)。浏览器路由不等于 API 地址。

## 调用约定

- JSON 直接返回对象，文件和表格按字节返回。除明确指定 multipart 外，写操作用 JSON POST，空命令可发 `{}`。请求中不要自报当前企业 ID、操作人、权限、名单人数或批准状态。字段名大小写须准确。
- `GET /health` 等待应用就绪并查库，成功返回 `{"status":"UP"}`。另有 `POST /login` 和 `POST /activate` 允许匿名访问。其余接口均使用同源会话。Cookie 名 `xulan-session`，路径 `/api`，HttpOnly、SameSite Strict，10 小时生效期。正式部署开启 Secure。本地开发只绑定回环地址。
- 登录后 POST 带 `X-CSRF-Token`，值取自当前会话的 `csrf`。每项操作另生成独立 `X-Request-Id`，使用 8 至 80 位字母、数字、冒号、点、下划线或短横线，建议使用 UUID。未提供有效请求号时服务端为该次请求生成追踪号，客户端将失去跨请求复用条件。响应的 `X-Trace-Id` 用于查错。
- 采用 [Actions](../backend/src/main/java/cn/xulan/core/Actions.java) 的业务命令按企业、操作人、动作和请求号去重。相同内容重试返回原结果，不同内容复用同一编号返回 `IDEMPOTENCY_CONFLICT`。响应中断时先查 `GET /requests/{key}`，已持久化时返回 `{operation,result}`。查无记录不能断言写入失败，先查业务现状，必要时用原编号和原内容重试。变更输入则使用新编号。激活凭据不会被命令历史再次返回。登录、读取表头、导入预检等不按普通业务命令重放。
- 分页列表用 `page` 从 1 开始、`size` 缺省 20，常规上限 100，返回 `{items,total,page,size}`。关键词用 `q`。下文「分页」均指这个结构。工号和业务编号为字符串。内部 ID 为数值，试点按 JavaScript 安全整数范围使用。日期时间用带时区的 ISO 8601，响应按 UTC。查询窗口、资源有效期均按 `[开始, 结束)`，时间缺省及无值可为 `null`。服务端时钟决定是否过期。
- 错误体为 `{code,message,traceId,fields?}`。400 检查输入，401 重新登录，403 或 404 清除不可用详情，409 读取最新状态并保留未保存内容，410 重新生成到期清单，413 调整上传大小。`STALE_SNAPSHOT` 要求复核最新差异，`GRANT_EXPIRED` 禁止继续访问或确认旧版。不要向用户回显数据库异常、凭据或文件路径。
- 对象更新带当前 `version`。写入结果可能只有 `id`，保存后重新读取对象以刷新版本、权限、统计和下一步。`id` 可能为新建审批、任务、回执、预检或处置记录，不一定是路径中的业务对象 ID。

## A01、A09　登录、工作台和审计

| 方法与路径 | 输入与返回 |
| --- | --- |
| `POST /login` · `GET /me` | 登录输入 `tenantCode,employeeNo,password`。返回当前人、企业、部门、roles、permissions、时区、语言和 csrf |
| `POST /activate` · `POST /logout` | 激活输入 `tenantCode,employeeNo,token,password`，完成后重新登录。退出注销当前会话 |
| `GET /profile` · `POST /profile` | 读取个人成员记录，写 `timezone,oldPassword?,password?`。修改密码后旧会话失效 |
| `GET /settings` · `POST /settings` | 企业名称、时区、语言和联系人 `name,timezone,languages,contact` |
| `GET /home` · `GET /tasks` | 工作台含 `stats,tasks,recent,batches,activity`。待办列表含类型、标题、描述、业务入口和时间 |
| `GET /messages` · `POST /messages/{id}/read` | 消息分页，可按 q 搜索。已读不改变业务完成状态 |
| `GET /options` · `GET /audit` | 当前身份可选的字典、角色和人员摘要。审计分页支持 `q,action,objectType,from,to`，仅允许全企业范围的 `audit` 授权。历史部门授权不显示审计入口、不能读取日志，其他动作按各自原范围生效 |

## A02 至 A04　目录、人员和授权

| 方法与路径 | 字段与规则 |
| --- | --- |
| `GET /dict/{kind}` · `POST /dict/{kind}` 或 `/dict/{kind}/{id}` | kind 取 departments、jobs、regions、products、devices、languages、categories。写 `code,name,parentId?,active,reason?,leaderId?,version?,impactHash?`。更新时使用下方预览结果 |
| `GET /members` · `GET /members/{id}` | 分页支持 `q,departmentId,jobId,deviceId,regionId,language,status,includeChildren`。详情返回岗位、主管、服务机型、角色、在岗及账号状态 |
| `POST /members` 或 `/members/{id}` | `employeeNo,name,departmentId,jobId,regionId?,managerId?,language?,deviceIds,version?`。工号创建后保持不变。新建成功的一次性凭据须私密交付。编辑先用同一份数据 `POST /members/{id}/impact`，按影响提交版本、`impactHash` 和原因 |
| `GET /members/{id}/impact` · `POST /members/{id}/status` | 先查关联数量，再传 `action,reason,successorId?`。操作值为 DISABLE、ENABLE、LEAVE、REISSUE。凭据 7 天有效，重发使旧凭据失效 |
| `POST /members/{id}/handover` · `GET /members/{id}/history` | 移交输入 `successorId,reason`。历史按页返回，受成员数据权限限制 |
| `GET /members/{id}/access/revisions` · `GET /members/{id}/access` | 前者按 q 检索可解释修订，后者传 `revisionId,action`。动作包括 WORK_READ、SOURCE_DOWNLOAD、EDIT、COMMENT、FORMAL_READ、FORMAL_DOWNLOAD，工作协作与正式授权分别解释 |
| `GET /members/{id}/roles` · `POST /members/{id}/roles/preview` · `POST /members/{id}/roles` | 读取 `grants,baseline`。预览提交 `grants:[{code,scopeId,expiresAt?}],baseline,reason`，确认时加 `impactHash`。每条独立指定范围与期限。全企业用 0，管理员及含 audit 的角色仅允许 0。必须保留一名长期有效的企业管理员 |
| `GET /roles` · `POST /roles` · `GET /roles/{id}/members` | 读内置与自定义角色、分页查持有人。创建或复制传新的 `name,code,permissions`。自定义角色不能包含 admin |
| `POST /roles/{id}/impact` · `POST /roles/{id}` | 传 `name,code,permissions,version`，确认提交再加 `impactHash,reason`。编码和内置角色不可改。有部门授权时不能增加企业审计权限 |

### 目录维护

`GET /dict/{kind}/overview` 返回 `items,version,global,canCreate`，按本人的组织范围计算在岗人数。部门树可关联负责人，`leaderId` 省略表示保留，传 0 表示移除。设备的 `parentId` 指向产品系列。现有设备未指定系列时可独立使用，设备编码仍按企业唯一，避免导入成员时产生歧义。区域管理员可维护所辖部门，企业统一字典由具有全企业组织权限者维护。

编辑前使用 `POST /dict/{kind}/{id}/impact`，带目录的 `version` 和拟保存的字段，获得 `fromPath,toPath,members,grantsLost,grantsGained,affectedBatches,affectedDeliveries,blockers,impactHash`。核对无阻塞后把相同输入及 `impactHash` 交给保存接口。稳定编码不可修改。移动或启停必须填写变更说明。数据变化返回 `STALE_SNAPSHOT`，读取最新目录后重新核对。组织移动会复核受影响成员的有效和待发义务，重新进入范围不自动恢复授权。

### 批量导入

1. `GET /imports/template?format=xlsx` 或 `format=csv`。可读 [字段和样例](./试点手册.md#member-import)。用 UTF-8 CSV 或首张工作表，最多 1,000 行。
2. `POST /imports/columns` 用 multipart 的 `file` 获取 `{headers,mapping,sourceHash}`。`mapping` 是目标字段到从 0 开始的来源列序号的映射。一个来源列只能分配一次。
3. `POST /imports` 用 multipart 再传相同文件和 `mode=CREATE` 或 `UPDATE`。采用列映射时传 `mapping` 的 JSON 文本与 `sourceHash`。更新需另传 `updateFields`，如 `language,deviceCodes`，只改选中的非空字段。工号只能定位记录。返回预检 `id,rows,valid,sourceHash,updateFields`，行结果为 NEW、UPDATE、SAME 或 ERROR。
4. `GET /imports/{id}/errors` 返回本人可领取的错误 CSV。存在错误时先改正再预检。`POST /imports/{id}/commit` 在事务内复核数据、组织版本和主管关系，返回 `id,created,updated,same`。批量导入后在待激活账号上重发凭据，不在结果表中分发口令。

## A05 至 A09　存储、资产、版本和共享

| 方法与路径 | 字段与规则 |
| --- | --- |
| `POST /files` · `GET /files` | 单件 multipart 字段 `file`，成功返回含 `id,name,size,mime,sha256,previewable` 的对象。本人上传记录分页，支持 `q,status,reading`。省略状态时为可用项，ALL 含取消和失败 |
| `GET /storage` · `POST /files/{id}/discard` | 容量、使用、预留、暂存、单件上限等。只可清理本人未绑定的可丢弃项，超过 24 小时的暂存清理前复核引用 |
| `GET /files/{id}/content` | 参数 `revisionId,purpose,download`。绑定后按 READ、SOURCE、TRANSLATION、ATTACHMENT 及确切修订复核。未指定修订只可取本人已就绪的未绑定文件。下载需独立授权 |
| `GET /revisions/{id}/thumbnail` | 对有权读取的图片按需生成最长边不超过 480 像素的 PNG，无公开静态地址，不在浏览器长期缓存 |
| `GET /assets` · `GET /assets/{id}` | 分页支持 `q,type,deviceId,categoryId,status,tag,ownerId,departmentId,language,mine,folderId,revisionStatus,updatedFrom,updatedTo,thumbnails`。列表默认不含归档。启用缩略视图时按权限返回 `thumbnailRevisionId`。详情含可见修订、译本、协作、事件和操作权限 |
| `POST /assets` 或 `/assets/{id}` | `title,code?,type,categoryId?,departmentId?,level,tags,summary?,version?`。类型 MANUAL、POLICY、IMAGE、VIDEO、OTHER，级别 INTERNAL、RESTRICTED |
| `POST /assets/organize-preview` 与 `/assets/organize` | `items:[{id,version}],categoryId?,addTags?,mergeTags?,mergeInto?`。每次 1 至 100 项。预览后重新核查权限和版本，只改符合条件的记录 |
| `POST /assets/{id}/revisions` 或 `/revisions/{id}` | `language,deviceIds,general,changeNote,parentId?,startsAt,endsAt?,sourceId?,readingId?,version?,attachmentIds?`。父版描述替代关系。工作附件至多 20 个，更新时省略保留，主动传空数组表示清空 |
| `POST /revisions/{id}/freeze` | `version`。核对文件、范围和必改批注后分配正式修订号，后续基于历史稿另建草稿 |
| `POST /assets/{id}/comments` · `POST /comments/{id}/resolve` | `revisionId,body,required,location?,parentId?`。解决或重开传 `resolved` |
| `POST /assets/{id}/shares` · `POST /shares/{id}/revoke` | `memberId,comment,edit,download,expiresAt?`。撤销传 `reason`，继续按其他有效来源鉴权 |
| `POST /assets/{id}/transfer` · `/archive` · `/restore` | 后两项也接在资产 ID 之后。均传 `reason`，移交另传 `ownerId`。归档和恢复不重开历史授权 |
| `GET /folders` · `POST /folders` 或 `/folders/{id}` | 个人文件夹列表，创建或编辑传 `name,parentId?`。`POST /folders/{id}/items` 用 `assetId,remove` 改关联，`POST /folders/{id}/delete` 只允许空目录 |

## B01 至 B02　审核与逐语种校对

| 方法与路径 | 字段与规则 |
| --- | --- |
| `POST /revisions/{id}/submit` | `reviewerId,note?`。冻结源修订提交技术审核，返回审批编号 |
| `POST /revisions/{id}/translations` | `language,translatorId,proofreaderId,dueAt,note?`。同一源版和语种复用进行中的任务。引用历史译文同时传 `referenceTaskId,referenceNumber`，仅作为受控参考，当前修订须重新送校 |
| `GET /translations` · `POST /translations/{id}/reassign` | 分页支持 `id,q,status`。改派传 `version,translatorId,proofreaderId,dueAt,reason`，保留当前草稿 |
| `POST /translations/{id}/draft` 或 `/translations/{id}/submit` | `fileId,version,note?`。分别保存译稿或生成送校轮次。过期版本须刷新，旧源版的批准状态不可沿用 |
| `GET /approvals` · `GET /approvals/{id}` | 分页支持 `tab=pending`、`mine`、`done` 和 q。详情包含轮次、人员、意见、时间与审批快照。类型 SOURCE、TRANSLATION、BATCH、SUPPLEMENT |
| `POST /approvals/{id}/decision` | `action,reason?,reviewerId?,confirmGaps?`。操作为 APPROVE、RETURN、CANCEL、REASSIGN。退回及改派写明原因。发起人不能自审。部分先发须显式确认缺口。失效或错过排期时重新核对并提交 |

## B03 至 B06　模板、批次与预览

`GET /policies` 返回可见策略版本。`POST /policies` 创建，`POST /policies/{id}` 编辑草稿或创建新版本。输入 `name,required,allowDownload,partial,hours,departmentId?,jobId?,description,draft?,rowVersion?,audience?`。使用相应路径加 `/validate` 可先校验，保存草稿传 `draft:true`，更新时带上返回的 `rowVersion`。`GET /policies/{id}/usage` 核对引用和待处理批次，再将 `reason,impactHash` 提交到 `POST /policies/{id}/disable` 停用或作废。已冻结批次继续使用批准快照。

`departmentId` 限定管理范围。`audience` 支持 `departmentIds,includeChildren,memberIds,excludeIds,jobIds,regionIds,deviceIds`。部门与点名取并集后仍受排除、岗位、地区、设备和权限限制。批次不能放宽策略。历史策略未提供 audience 时保留原规则。

1. `GET /batches` 分页，按 `q,status` 查询。`POST /batches` 新建或 `POST /batches/{id}` 保存草稿。以下输入按 [Rules](../backend/src/main/java/cn/xulan/delivery/Rules.java) 传递。
   - 资料与适用范围使用 `title,policyId,revisionId,deviceIds`。
   - 人员使用 `departmentIds,includeChildren,memberIds,excludeIds,jobIds,regionIds`。部门和指定人员不能同时为空。服务端按成员去重，保留命中来源。
   - 生效与交付使用 `required,allowDownload,partial,hours,startsAt?,endsAt?,responsibleId`。立即生效省略开始时刻。必读签收期限为 1 至 8,760 小时，并须落在有效期内。
   - 编辑传 `version`。关联、重复签收分别用 `relatedId?,repeat?,repeatReason?`。重复签收需说明原因。
2. `POST /batches/{id}/preview` 支持同步返回预览。传 `{background:true,version}` 时返回 `jobId`，用 `GET /batches/{id}/preview-jobs/{job}` 查询，READY 后读取 `previewId`。`GET /batches/{id}/preview?previewId=…&page=1&size=20` 分页复查静态快照，按 `departmentId,jobId,regionId,deviceId,language,unit` 筛选。预览不发放，不接受实时签收和通知筛选。过期编号返回冲突。
3. `GET /batches/{id}` 读取授权范围内的明细、人数、义务数、审批信息及可用动作。`unit` 为 people 或 obligations。可在静态筛选外传 `deliveredFrom,deliveredTo,receipt,notice,exception`。获发时间按左闭右开过滤，时间窗口内不含未获发记录。签收、通知和异常枚举见 [跟进规则](../backend/src/main/java/cn/xulan/delivery/BatchTracking.java)。导出复用相同筛选。`GET /batches/{id}/progress` 用于查看进度。
4. `POST /batches/{id}/submit` 传 `previewId,reviewerId,confirmGaps,note?`。审批前重算匹配和文件摘要。批准后立即或到计划时间按明细执行，人员、授权、有效期和文件再次复核。停用、撤回及失效记录不能被重试覆盖。 计划执行前若某阅读件被停用，保留原停用原因，冲突范围不切换，缺译继续暂缓。没有可执行范围时不写激活时间。

| 维度 | 需要区分的状态 |
| --- | --- |
| 预览 `result` | READY 可发、HELD 暂缓、KEEP 保留、EXCLUDE 排除、BLOCK 待核查 |
| 实际交付 `delivery` | NONE、PENDING、HELD、DELIVERED、FAILED、CANCELLED |
| 站内通知 `notice` | NONE、PENDING、SENT、FAILED，与实际交付独立 |
| 在线权限 `access` | NONE、ACTIVE、REVOKED、EXPIRED、REPLACED |
| 证据 | `source,reason,previous,target,fileName,sha256,deliveredAt,dueAt,openedAt,signedAt,downloadedAt,receiptId` 等 |
| 统计 | `coverage=delivered/current`，`signRate=signed/requiredSent`，`completion=signed/requiredCurrent`。服务端返回百分数，分母为零返回 null。按人数时全部现行应签义务都已完成才算该人完成 |

## B07 至 B12　签收、跟进、撤回与报表

| 方法与路径 | 字段与规则 |
| --- | --- |
| `GET /inbox` · `GET /inbox/{id}` | 本人收件分页，支持 `tab,q,deviceId,language,categoryId`。tab 取 all、pending、signed、expired、active。失效正文隐藏，历史回执仍可查 |
| `GET /inbox/{id}/content` | 取当前正式阅读件，显式下载加 `download=true`。不能用工作文件接口替代。普通读取记录本次提供的授权范围 |
| `POST /inbox/{id}/open` · `POST /inbox/{id}/sign` | 实际展示成功才上报 open，返回 `openedAt,scope`。本人明确确认后用该 `scope` 签收，返回回执 `id,signedAt`。范围变化需重新打开，撤权或到期拒绝确认 |
| `POST /inbox/{id}/issue` | `type,detail`，类型 DEVICE、LANGUAGE、ERROR、UNREADABLE、OTHER。相同类型未结时追加说明 |
| `POST /batches/{id}/remind` · `/retry` | `rowIds` 为明确的义务明细 ID。重试另传 `type` 为 NOTICE 或 DELIVERY。催签只处理有效、已发、需签、未签且不在冷却期内的记录 |
| `POST /batches/{id}/supplement` | `rowIds,reviewerId,note?`。对原暂缓明细另行审批，只使用本次获批的文件和范围 |
| `POST /batches/{id}/stop` · `/close` | 终止传 `reason`，只停止未发项。结案传 `exception,reason?`。未解决问题阻止正常结案，例外需要理由 |
| `GET /issues` · `GET /changes` | 异议和变动复核分页，按场景支持 `q,status,departmentId,batchId,type`。工单另支持 `issueId,assigneeId,overdue`。`POST /changes/{id}/resolve` 传 `reason` |
| `GET /issues/{id}/handling` · `POST /issues/{id}/{action}` | 读取工单版本、可选处理人、事件。受理 accept、转交 transfer、解决 resolve、关闭 close 均传 `version,reason`。受理及转交传 `dueAt`，转交另传 `assigneeId`。追加反馈改变版本。员工异议解决后通知本人，内部副本及纠错处置说明和关闭备注不发给员工。工单不代替签收、补发或撤回 |
| `GET /expiring` | 分页支持 `q,status,days`，状态 UPCOMING 或 EXPIRED，缺省观察未来 30 天 |
| `GET /recalls` · `GET /recalls/{id}` | 可按 `q,batchId` 查处置记录，详情含分页明细。`POST /recalls/{id}/lines/{delivery}/retry` 只重试失败的处置通知 |

### 三类撤权

先 POST 影响预览。结果 `id` 为本次处置预览号，另含数量、已打开、已下载、已签收与其他来源保留情况。几类人数可以重叠。确认时原样提交同一范围，加 `previewId` 和 `reason`，使用新的请求号。服务端重新核对影响，变更时重新预览。

- 批次使用 `/batches/{id}/recall-preview` 和 `/batches/{id}/recall`，输入 `rowIds,type`。WRONG_TARGET 只撤本次选中来源。BAD_FILE 按错误文件绑定跨批次处置，需要文件处置权限。
- 文件使用 `/assets/{id}/files/{fileId}/disable-preview` 和 `/assets/{id}/files/{fileId}/disable`，输入 `revisionId,language`。只停该业务绑定，不按存储字节去重关系联动。
- 机型退役使用 `/revisions/{id}/retire-preview` 和 `/revisions/{id}/retire`，输入 `deviceIds`，额外核对剩余范围、未签、待补与副本。历史回执和撤权记录保留。

### 清单生成与领取

`POST /batches/{id}/exports` 输入 `{previewId,filters,metric?,keyword?}`。filters 与批次详情筛选一致，metric 为下钻项，如 signed、held 或 remindNow。返回领取记录 ID。`GET /batches/{id}/exports` 列出本人最近 5 项有效记录，`GET /exports/{id}` 返回范围、字段、人数、行数与有效期，`GET /exports/{id}/download` 返回 UTF-8 CSV。15 分钟内领取。生成、查看和下载分别复核当前身份、范围和清单摘要。内容改变后需重新生成。`GET /batches/{id}/export` 为兼容的即时下载入口，同样按当下范围查询并记录事件。

## 运行配置

以 [application.yml](../backend/src/main/resources/application.yml) 为准。参数应由部署环境注入。实际值不得写入客户端、公开文档、日志和版本控制。 部署包另读 [部署配置](../backend/src/release/resources/application-deployment.yml)，参见 [部署与恢复](./部署与恢复.md) 和 [监控与告警](./监控与告警.md)。

| 参数 | 用途 |
| --- | --- |
| `DB_URL,DB_USER,DB_PASSWORD,DB_POOL` | MySQL 8，连接固定 UTC，池默认 12。各环境使用独立库和账户，Flyway 需要相应迁移权限 |
| `FILE_ROOT` | 受控文件根目录，运行账户可读写，须位于静态网站根目录之外。PDF、图片、Office、视频做基础校验，视频依赖 FFprobe |
| `REDIS_HOST,REDIS_PORT,REDIS_PASSWORD,CACHE_NAMESPACE` | 字典键 `asset:{环境}:{企业}:dict:{类型}:v{版本}`。TTL 10 分钟，事务提交后失效，故障回源 MySQL。授权和幂等记录独立保存在 MySQL |
| `BIND_ADDRESS,PORT,SECURE_COOKIE` | 默认回环、8781、Secure。正式环境使用 HTTPS，同源代理 `/api`，限制请求体、上传时间和访问来源 |
| `SCHEDULER_ENABLED` | 正常运行开启执行、站内通知、提醒与恢复任务。隔离核验恢复库时关闭 |
| `DEMO_ENABLED,DEMO_PASSWORD` | 仅本机启动器为虚构样本启用。正式环境停用，不能拿本机启动器发布 |
| `BOOTSTRAP_CODE,BOOTSTRAP_NAME,BOOTSTRAP_PASSWORD` | 非演示环境首次初始化企业管理员时按需注入，完成后移除。已存在企业不会重复初始化 |

开发 UI 入口为 5180，代理至 8781。测试使用独立账户、存储与 Redis 命名空间，页面及后端分别为 5181、8782。生产须另行评估防病毒与内容安全、受管终端、凭据轮换、备份加密、日志保留、告警和容量，应用内拒绝下载无法阻止用户对已展示内容自行截取。

## 迁移与恢复

Flyway 按 [迁移目录](../backend/src/main/resources/db/migration/) 递增执行，禁止改写已应用脚本或清库解决版本冲突。

| 版本 | 变化与存量处理 |
| --- | --- |
| V1 至 V3 | 创建企业、组织、账号、审计、文件和资产修订、审批、批次、个人义务、授权、签收及处置的基础结构 |
| V4 | 补充批次序号、审批与交付证据、文件摘要、名单索引和已打开范围。由旧记录回填已有编号、文件摘要、批准来源和批次成员 |
| V5 | 允许从资产发起文件停用，增加逐条处置记录与索引，已有批次撤回回填所属资产 |
| V6 | 增加机型退役记录，防止旧任务重新授权。历史批注没有可靠解决时间时保留空值 |
| V7 | 增加原上传大小和失败说明，历史成功文件沿用对象记录大小 |
| V8 | 新增短期导出记录，只存筛选条件、摘要、行数和有效期 |
| V9 | 预检增加源文件摘要、列映射和选择字段。旧更新预检需重新选择字段再预检 |
| V10 | 增加有序工作附件关联和唯一约束，既有修订无附件记录时保持原源稿与阅读件 |
| V11 | 字典增加企业内可空的负责人关联与索引。产品系列复用字典的上级关系。历史资料保留原归属，负责人为空时由管理员按实际情况指定 |
| V12 至 V14 | 工作流衔接与交接、上传请求去重、身份验证限流 |
| V15 至 V16 | 请求记录补充关联对象，预览明细单独存储，支持权限复核与分页 |
| V17 至 V18 | 后台任务租约、重试与恢复、异步预览任务 |
| V19 至 V20 | 策略草稿与行版本、自定义角色定义版本 |
| V21 | 译文参考关系与任务版本，保留旧校对依据 |
| V22 | 工单受理人、处理期限、版本、解决和关闭记录 |
| V23 | 策略增加可空的 audience。旧策略保留原匹配约束，不批量改写已批准名单 |

1. **升级前**暂停写入和后台处理，核对进行中的上传及任务，记录版本与时间点。保护数据库、相同时间点的文件对象、部署配置及匹配的程序包。数据库快照与文件快照必须配套。不要依赖 Redis 作为业务备份。
2. **隔离恢复**到独立数据库、独立文件目录和全新缓存命名空间，关闭演示初始化、调度和外部入口。核对迁移历史、每表数量和摘要、对象大小与 SHA-256、文件绑定，失效恢复库的旧会话。用不同权限身份验证三语正文、历史回执、撤回和停用。若备份早于最后一次撤权，先补核之后的处置记录，无法确定授权时保持关闭。
3. **升级异常**保留出错现场，阻止任务继续写入。优先以向前修复的迁移处理。确需回退时，在隔离位置恢复同一时间点的数据库、文件和对应旧程序，核对备份之后的增量、授权及回执后再切换。不要只换旧 JAR 或直接删除新表。
4. **重新开放**前，抽查待执行、已经成功、失败和已终止的任务，确保重放不会造成重发或恢复旧授权。确认回执、审计和副本处置未丢失，再恢复调度并观察任务进度。

[恢复演练脚本](../scripts/check_restore.py) 只针对启动器的独立测试库，先停测试 API，再创建本次专用的临时库与文件副本。脚本完成后清理临时库。它不产生长期备份。结果见 [验收记录](./验收记录.md)。
