# I02 实现契约封板清单

本清单覆盖 [I02 四个业务切片](README.md)，不改变分工、联调顺序或业务规则。**以下是按当前 main 和 #83 核对的覆盖差异，不是已封板声明。** 详细设计若与 I02 已确认口径冲突，须在同一契约变更中对齐，不让切片自行选版本。袁尚峰统一维护共享文件；提供方和消费方核对同一案例。

## 开工凭据

| 类别 | 交付形式 | 完成条件 |
| --- | --- | --- |
| HTTP 及前端接缝 | OpenAPI、生成 TS 类型、共享组件 props／回调、正反例 | 每个任务卡里的入口逐一归属；方法、路径、身份、请求与响应、错误、幂等／分页明确；已上线接口兼容；不以说明文档替代生成类型 |
| 持久化 | 逐表规格与迁移清单，含 PG、ES 持久投影、浏览器存储及 OSS 对象边界 | 表及投影唯一写入方；列、类型、空值／默认、PK/FK/unique/check、索引、生命周期、锁序与迁移前置明确。依赖未落地的跨模块 FK 后置；禁止两人各写同一表或同一迁移 |
| 跨模块端口 | `backend/course-contracts` 中实际 Java 签名，及已存在的公共运行时端口 | 提供／消费、字段类型与可空、空与失败、调用方事务／锁、版本、幂等、批量和顺序均有单一约定；不跨模块直查私表，不让消费方自行发明 DTO |
| MQ | 复用现有信封、路由及 Outbox；列出 I02 生产者／消费者和实际负载 | 每个事件／任务的目的地与版本、分片键、最小载荷、提交／ACK、重复、过期及重试可复验；不传私有原文／凭据 |
| Redis | 记录 I02 每个实际使用的现有或新增键形态 | 所属模块、命名空间、键维度、值类型、TTL、原子性与故障行为明确；不用的能力明确记为不新增，不把 PG 权威业务状态平移进 Redis |
| 独立验证 | 同一合成夹具供提供方和消费方使用；独立启动脚本／测试入口 | 前端能模拟每个所需 HTTP；后端能通过测试替身验证跨模块与依赖动作；跨模块真实事务与外部依赖验收仍按原计划，不把替身当生产验证 |

## 替身、临时逻辑与调试数据

- 前端用同源 HTTP 替身，后端用测试装配注入固定返回或可断言的模拟端口。数据库写入、Redis 键与 TTL、MQ 发布和持久化／ACK 等分别模拟并断言；用真实数据库验证本切片自行拥有的约束与迁移。保留正向、权限拒绝、版本失效、重放和依赖失败样例。
- 仅测试源集中的固定替身、合成夹具或模拟行为可提交 Git，临时替身标 `TODO` 并指向对应端口／任务；真实接线时移除临时联调替身，不删除用于回归的契约测试。不注册生产 placeholder 模块，不提交业务路径里写死的结果或绕过授权、落库、MQ 等行为的临时代码。确需临时写死结果，只在未提交的本地调试副本使用。
- 没有创建／修改入口时，可在个人临时测试库用本地 SQL 写调试数据，遵守约定的键和状态。调试 seed 与数据不入 Git，不进入生产逻辑、正式迁移或交付包；不复用环境凭据。受控测试夹具另归测试源集。
- 缺未定义或冲突的契约，按现有规则登记缺口，只暂停依赖该契约的实现；不以 TODO、默认值、私有临时接口代替契约。契约未封板不能宣称相关切片可由替身完整验证。

## 已核对的接口覆盖

当前 [OpenAPI 源文件](../../../../backend/backend-app/src/main/resources/static/openapi.json) 中显式标记 I02 的 **79** 个操作均为 planned。以下是已登记路线，不是全部 I02 API：

- `GET /public/course-categories`（`listPublicCourseCategories`）
- `GET /public/course-discovery`（`discoverCourses`）
- `GET /public/courses`（`searchPublicCourses`）
- `GET /courses`（`searchCourses`）
- `GET /courses/{courseId}`（`getCourse`）
- `GET /courses/{courseId}/toc`（`getCourseToc`）
- `GET /courses/{courseId}/sections/{sectionId}`（`getCourseSection`）
- `GET /courses/{courseId}/draft/sections/{sectionId}/body`（`getDraftSectionBody`）
- `PUT /courses/{courseId}/draft/sections/{sectionId}/body`（`saveDraftSectionBody`）
- `GET /courses/{courseId}/sections/{sectionId}/references/{referenceId}/open`（`openSectionReference`）
- `GET /materials/{materialId}/open`（`openMaterial`）
- `POST /learning/visits`（`recordLearningVisit`）
- `GET /courses/{courseId}/visit-count`（`getCourseVisitCount`）
- `POST /feedbacks`（`submitFeedback`）
- `GET /feedbacks/{feedbackId}`（`getFeedback`）
- `GET /admin/llm-calls/summary`（`summarizeModelCalls`）
- `GET /admin/llm-calls`（`listModelCalls`）
- `GET /sections/{sectionId}/visit-count`
- `GET /materials/{materialId}/visit-count`
- `POST /material-files/{fileId}/confirm`
- `PUT /materials/{materialId}/restriction`
- `POST /courses`
- `PUT /courses/{courseId}/draft`
- `PUT /courses/{courseId}/draft/structure`
- `PUT /courses/{courseId}/draft/bindings`

上述清单已覆盖草稿读取、送审／审核、资料上传与撤下、反馈处理和课／节／资料统计。教师／管理工作台、冻结审核详情、草稿预览、人工重试与通知入口也已注册；按各任务实际实现验证，不以静态夹具冒充端到端联调。

## 具体补齐

- [资料打开与学习统计表契约](storage-access-contract.md)：分开 02 事实与 04 课程／节确认及聚合。
- [I02 MQ 与 Redis 契约](runtime-dependencies-contract.md)：任务生产／消费、Redis 准入键、TTL 与故障边界，容量由各环境填写。
- 在原 17 个操作外新增 62 个 HTTP 操作的 OpenAPI、生成类型和测试替身；替身同时验权限与重放／修订冲突。

- C-09 submit course review：`POST /courses/{courseId}/review-requests`
- C-10 submit course offline request：`POST /courses/{courseId}/offline-requests`
- C-11 decide course review：`POST /review-requests/{requestId}/decisions`
- C-12 withdraw course review：`POST /review-requests/{requestId}/withdraw`
- M-01 create material and obtain upload ticket：`POST /materials`
- M-02 create material version：`POST /materials/{materialId}/versions`
- M-03 issue or replace file upload：`POST /material-versions/{versionId}/files`
- M-06 submit material version：`POST /material-versions/{versionId}/submit`
- M-07 withdraw material version：`POST /material-versions/{versionId}/withdraw`
- M-08 record material review; approval waits for index verification：`POST /material-reviews/{versionId}/decision`
- M-17 read material management projection：`GET /materials/{materialId}/management`
- M-15 change material maintainer：`PUT /materials/{materialId}/maintainer`
- M-09 request material takedown：`POST /materials/{materialId}/takedown-requests`
- M-10 read current takedown impact：`GET /materials/{materialId}/takedown-requests/{requestId}/impact`
- M-11 confirm takedown impact：`POST /takedown-requests/{requestId}/confirmation`
- M-12 decide material takedown：`POST /takedown-requests/{requestId}/decisions`
- M-13 withdraw material takedown：`POST /takedown-requests/{requestId}/withdraw`
- C-05 read authoring draft：`GET /courses/{courseId}/draft`
- C-15 change course maintainers：`PUT /courses/{courseId}/maintainers`
- M-18 inspect material extraction：`GET /materials/{materialId}/extraction`
- M-19 retry material extraction：`POST /material-versions/{versionId}/extraction/retry`
- FB-02 list my feedback：`GET /feedbacks`
- FB-04 reopen replied feedback by submitter：`POST /feedbacks/{feedbackId}/disputes`
- FB-05 record a feedback conclusion：`POST /feedbacks/{feedbackId}/conclusions`
- FB-06 transfer or assign feedback：`POST /feedbacks/{feedbackId}/assignment`
- FB-07 list assigned or fallback feedback：`GET /feedback-inbox`
- FB-09 accept feedback for processing：`POST /feedbacks/{feedbackId}/acceptance`
- ST-01 read own course and material activity; I02 question lists stay empty：`GET /me/learning-records`
- ST-05 read aggregate statistics; I02 question count is zero：`GET /admin/statistics`

- C-16 list course maintenance items：`GET /maintenance-items`
- C-16 read course maintenance item：`GET /maintenance-items/{itemId}`
- C-17 apply an idempotent maintenance action：`POST /maintenance-items/{itemId}/actions`
- C-18 list course maintenance history：`GET /maintenance-items/{itemId}/history`
- C-13 list historical course snapshots：`GET /courses/{courseId}/snapshots`
- C-14 read immutable course snapshot：`GET /courses/{courseId}/snapshots/{snapshotId}`
- C-16 read authorized assignee avatar：`GET /maintenance-items/{itemId}/assignee/avatar`
- FB-03 read authorized feedback-handler avatar：`GET /feedbacks/{feedbackId}/assignee/avatar`
- Read draft bindings and taxonomy proposals：`GET /courses/{courseId}/draft/taxonomy`
- Save taxonomy bindings and name proposals atomically：`PUT /courses/{courseId}/draft/taxonomy`
- List active directory choices for authoring：`GET /course-taxonomy`
- Set administrator directory status or ordering：`PUT /admin/course-taxonomy/{directoryId}`

- [组件共享类型](../../../../frontend/packages/contracts/src/course-composition.ts) 固定资料选择、Markdown 渲染、纠错与发现的回调；不提供运行时占位。

- [PostgreSQL 列级补充](domain-columns-contract.md) 明确目录、提案、索引及模型事实和个人学习投影。

- List courses maintained by the current account：`GET /me/courses`
- List course review requests：`GET /admin/course-review-requests`
- List materials in the authoring workbench：`GET /materials/management`
- List candidate versions for material review：`GET /admin/material-reviews`
- List available choices for the current course draft：`GET /courses/{courseId}/draft/material-options`
- Preview a confirmed material version without recording a visit：`GET /material-versions/{versionId}/preview`
- Preview a material referenced by the current authorized draft：`GET /courses/{courseId}/draft/sections/{sectionId}/references/{referenceId}/preview`
- Retry an eligible failed course publication：`POST /admin/course-publications/{contentId}/retry`
- Retry an eligible failed material publication：`POST /admin/material-publications/{versionId}/retry`
- NT-01 list current account notifications：`GET /notifications`
- NT-02 count current account unread notifications：`GET /notifications/unread-count`
- NT-03 mark one current-account notification read：`POST /notifications/{notificationId}/read`
- Read the frozen review candidate and previous published snapshot：`GET /admin/course-review-requests/{requestId}`

- [工作台、预览、重试及通知](workbench-contract.md)补充边界和跨模块授权。ST-06 的 `provider + model` 和独立 prepared 计数已在 #83 对齐；#84 不复制实现。

- 分类标签：I02 不设每课标签数业务上限；标签仍须符合目录资格、去重及审核约束。标签目录列表继续使用统一分页上限，二者不混用。

## 已确认的封板缺口

| 范围 | 已有 | 待封板 |
| --- | --- | --- |
| 01 课程 | KD-01 已定义课程、内容版本、章／节、绑定、审核的关系；分类／标签有正式实体 | 定稿节引用、目录提案、课程绑定／资料关系的表字段、组合键及物理 FK 前置；登记 01 的逐表迁移 |
| 02 资料 | KD-02／03 定义版本、原件、审核、提取源块与撤下 | 资料事实的表归属和幂等键现在见存储契约；批读游标仍需验证并发晚提交 |
| 03 检索与模型 | 已有向量快照、ES 可重建投影、`course.search` 信封负载、`model_attempt` 概念和用量字段 | 定稿向量快照源键、执行回执与活动 scope 的列和索引，以及逐索引 ES mapping／权限字段。核对资料索引与清理的精确路由、负载及消费者；不可复用 `course.search` 代替资料契约 |
| 04 反馈和统计 | 概念表包含 feedback 系列、去重、累计、学习记录；已有跨切片事件批读及课程数端口 | 补齐课程／节事件及各聚合的键、角色快照、重放去重、水位与来源；以 I02 的资料 302 口径更正旧文档差异。独立验证 04 聚合不写资料表 |
| 公共端口 | 已有 Course／Material／Learning／Feedback／Publication／ModelUsage Java 端口；#83 补激活复核和全窗口聚合 | 方法级落清完整输入、输出和失败；ST-06 按供应商＋模型分组，需以 #83 更新后的共享签名为实现基线。共享上传、renderer、反馈及发现组件的实际 TypeScript 接缝也纳入 |
| MQ／Redis | 已有公共 RabbitMQ 拓扑、Outbox、ACK／重投语义及公共 Redis 命名空间 | 路由、格式、TTL 与准入签名已登记；真实 Redis 容量及故障恢复仍须验收，不引入 QA 缓存键 |

## 一项怎样算封板

逐项在规格中标出唯一写入人、实现任务、契约来源和可执行测试入口。没有定义的项目保留缺口，不标通过。重新核对 OpenAPI 及生成类型、Flyway 顺序、跨模块编译、测试替身隔离，以及按切片从 UI 至存储的独立验证；真实依赖测试仍采用原有验收要求。
