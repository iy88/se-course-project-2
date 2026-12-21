# I03-02 跨切片联调候选记录

## 输入版本

- #122（01 会话/受理/历史/SSE）实际 head：`be2c68862dd0d315bfc8bc9568f3ef72802dd8e6`
- #123（03 共享契约/生成/SSE）实际 head：`ac632822243b1614fd381724f18dd3b5c2f35b52`
- 02 分支：`feat/i03-02-attachments-citations`，临时候选使用提交 `87874a71`、`3f69ca64`、`0db9d351`、`49a99edb`（对应 PR #127 的首批提交）

为验证合流行为，在工作区外临时副本中合并上述两个 PR head，并把 02 的组件与候选补丁应用到临时副本；没有把 #122/#123 的实现提交到当前 02 分支。

## 已运行的候选验证

- 02 分支完整后端验证：`mvn -B -ntp verify` 通过（测试、Checkstyle、Spotless、PMD）。
  - 修复了 02 分支独立运行时 `QaCitationService` 必需 `QaReadPort` 导致应用上下文失败的问题；改为可选注入，合流 #122 后仍由真实 `QaSessionPorts` 提供。
  - 修复了 maintenance 种子上下文未注册新增资料提取仓储/提取器的问题。
- 后端全量编译（临时合流候选）：`mvn -B -ntp -DskipTests compile` 通过。
- QA 模块测试（含 #122 与 02 的 QA 测试）：`mvn -B -ntp -pl qa -am test`，155 tests，0 failures。
- 前端类型检查：`user-web`、`@project2/api-client` 通过。
- #122 问答工作区回归（临时把 `e2e/qa-harness/components.tsx` 的附件/引用槽位改为 02 的真实组件）：
  - `pnpm exec playwright test --config playwright.qa.config.mjs --project regression`：15 passed。
  - `pnpm exec playwright test --config playwright.qa.config.mjs --project screenshots`：6 passed。
- 截图证据：
  - `qa-workspace-citation-panel.png`
  - `qa-workspace-citation-mobile.png`
  - `qa-workspace-attachment-error.png`
  - `qa-workspace-expired-attachment.png`

## 真实本机 PG / RabbitMQ / Redis 验证（临时候选）

本机 Docker 实际运行：PostgreSQL 18.7（`pgvector/pgvector:pg18`）、RabbitMQ 4.4.1、Redis 8、Elasticsearch 9.5.7。测试使用隔离数据库、独立 RabbitMQ vhost/账号和临时测试配置文件；凭据不写入仓库或证据。

- `QaPersistenceIT`、`QaFlowIT`、`QaGuardsIT`（真实 PostgreSQL，正式 Flyway 迁移 V1–V87，包含 02 的 V70–V72）：
  - 24 tests，0 failures。
- `GenerationWorkerChainIT`（真实 PostgreSQL + RabbitMQ + Redis，模型/检索引擎/业务端口为测试替身）：
  - 1 test passed；验证三阶段 Worker、Outbox、Rabbit 投递及跨 API 续读/SSE。
- `GenerationEventChainIT`（真实 PostgreSQL + RabbitMQ + Redis）：
  - 1 test passed。
- `GenerationRabbitDeliveryIT`（真实 RabbitMQ task/completion 路由）：
  - 1 test passed。
- `GenerationOutboxPostgresIT`（真实 PostgreSQL Outbox）：
  - 1 test passed。
- `CrossInstanceStreamIT`（真实 PostgreSQL + Redis 跨实例流续读）：
  - 1 test passed。
- OSS：本机现有开发配置未提供 QA 附件桶配置；临时 OSS 冒烟测试被跳过，真实 OSS 上传/读取/删除尚未验证。
- 后续把 #124 最新 head `a691f9366ad1ed1bba909d7ee10635cbb05866b2` 合入临时候选后：
  - `user-web` 类型检查通过；#122 QA harness regression 15 passed（仍挂载 02 真实组件，反馈/额度槽位暂用 harness 默认替身）。
  - `admin-web` 类型检查仍有一个配额摘要类型不一致（`AdminAccountQuotaSummary` 与 `Summary` 的 `lastActivityAt` 字段），属于 #124 现有集成问题，未在 02 分支修改。
  - 候选已包含 #124 的生产 `AnswerFeedbackAction`、`QuotaIndicator` 组件，但 #122 生产 `router.tsx` 仍未注册 `/qa` 路由，故尚未完成生产路由下的真实问答工作区截图。

## 临时合流候选需要保留的跨切片修正

这些修正属于 01/03 的合流候选，不应作为 02 业务实现混入 02 PR diff；需要在最终合流分支应用并复验。

1. **`QaErrorAdvice` 的错误映射范围**
   - 文件：`backend/backend-app/src/main/java/io/github/iy88/project2/qa/web/QaErrorAdvice.java`
   - 现状：`@RestControllerAdvice(assignableTypes = QaController.class)`，不覆盖 02 的 `QaCitationController`；`QaCitationController` 调用 `QaReadPort` 时抛出的 `QaFailure` 会落到通用 500。
   - 候选修法：把 `QaCitationController` 加入 `assignableTypes`，或在保持错误语义不变的前提下把 QA 异常 advice 作用域扩大到全部 QA 控制器。

2. **未提取附件的受理计量 `DEFERRED_ATTACHMENT`**
   - 文件：
     - `backend/qa/src/main/java/io/github/iy88/project2/qa/QaPorts.java`
     - `backend/qa/src/main/java/io/github/iy88/project2/qa/rag/PathContextMeter.java`
     - `backend/qa/src/main/java/io/github/iy88/project2/qa/QaGenerationService.java`
   - 候选修法：`ContextMeter` 增加内部 `preflight`，对非空待处理附件且已知文本/历史计量成功时返回 `DEFERRED_ATTACHMENT`；`validateContext` 接受该 disposition，同时保持已知超限 422、计量依赖故障 503。公共 `measure` 对非空附件仍返回 `UNAVAILABLE`，不伪造准确计数。
   - 已在临时候选新增 `PathContextMeterTest` 覆盖并通过。

3. **正式问答页路由/组件挂载**
   - #122 当前只在 `e2e/qa-harness` 中挂载 `QaPage`；生产 `router.tsx` 尚未注册 `/qa` 与 `/qa/$sessionId`。
   - 临时候选仅验证了 QA harness 挂载；正式 SPA 路由和路由守卫需由 01/#119 提供，随后才能用真实页面截图替换当前 harness 截图。
   - 02 已在临时候选中验证 `AttachmentPicker`、`AttachmentCard`、`CitationMark`、`CitationPanel` 能直接替换 harness 的默认组件，且 15 项回归通过。

## 02 自有真实 PostgreSQL 附件验收

- `QaAttachmentPersistenceIT`（本机隔离 PostgreSQL 18.7，正式 Flyway 迁移包含 V70–V72）：
  - 运行方式：`mvn -B -ntp -pl qa -am -Dtest=QaAttachmentPersistenceIT -Dsurefire.failIfNoSpecifiedTests=false -Dit.dbInitEnvFile=<admin.env> test`：3 tests passed。
  - 覆盖：上传/确认/打开、重复确认幂等、跨会话拒绝、过期拒绝、并发同 requestId 复用一行上传、按需提取一次并复用、清理级联（提取/分段/图片删除、对象 DELETED、附件元数据保留）。
  - 真实数据库测试发现并修复了初始提取记录以 attempt=0 写入、违反 `attempt >= 1` 约束的问题：新提取改为先 claim 再首次保存，并使用 JPA 返回的托管实体。
  - QA 模块 `verify` 通过（151 tests，无失败；Checkstyle、Spotless、PMD 通过）。
- 真实 OSS 验收脚本 `QaAttachmentOssIT`（`-Dit.ossEnvFile=backend/.env.dev`）：1 test passed。
  - 真实 QA 附件桶上完成预签名 PUT → HEAD/摘要校验 → GET 读取 → DELETE → 缺失确认。
  - 真实 OSS 联调发现并修复了适配器缺陷：OSS SDK 将 `ServiceException` 包装在 `OperationException` 中，原实现只识别直接 `ServiceException`，导致对象缺失不能被识别为 `Optional.empty()` / 幂等删除；现沿 cause 链识别缺失。另将 `OSS_PREFIX` 首尾斜线归一化，避免对象键不一致。
  - 未记录任何凭据、对象键或签名 URL。

## 尚未运行

- 真实 OSS 下的完整浏览器 QA-10→PUT→QA-11→QA-02 202→Worker 生成/SSE 全链路；本轮真实 OSS 验证覆盖存储适配器，但未启动完整浏览器链路。
- 真实 OSS 对象过期/删除会话级联清理、派生资料图清理与并发竞态。
- 真实百炼模型受控请求捕获与 Token/媒体出站校验。
- 真实生产路由下的最终问答页面截图。
