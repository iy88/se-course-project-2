<!--
Version: 0.1.5
Version-Datetime: 2026-12-24T12:36:21+08:00
-->

# 学习推荐与知识网络公共契约

## 1. 模块及唯一写入责任

新增 Maven semantic（projection、recommendation、network、persistence、async），对外接口由共享 contracts 提供；backend-app 负责 HTTP 与运行装配。不直接读写其他模块私表。普通持久化使用 JPA；向量专用 SQL 放所属领域仓储，绑定参数。数据关系见 V11 迁移，投影实现见[详细设计](../../detailed-design/key-designs/学习推荐与知识网络.md)。

| Provider → Consumer | Port/事件 | 语义 |
| --- | --- | --- |
| search → semantic | SemanticSourcePort.freezePublishedVectorManifest(courseId, generation) → SourceManifestRef；readFrozenVectorPage(ref, cursor, limit) → SourcePage | 首次在一致短事务固定已核验活动 COURSE 发布版本；后续仅按冻结引用读精确快照，禁止重新解析活动指针。见下文冻结来源契约。 |
| course → semantic | SemanticCourseCatalogPort.scanPendingFirstPublications(afterCourseId, limit) | 按 UUID 升序返回已批准且仍在等待首次发布的课程 ID。只用于后台启动对账，待发布内容保持不可见。 |
| course → semantic | SemanticCourseCatalogPort.readCurrent/validateNodes(accountId, keys) | 批读当前内容版本、章/节及课程摘要、可访问资格；不接受调用者自报身份 |
| statistics → semantic | SemanticLearningPort.readRecentSectionVisits(accountId, cursor, limit), readVisitedCourseIds(accountId, candidateIds) | 读取本人已确认事实及候选课访问集合，按 occurredAt/visitId 稳定分页；业务确认、统计归属不改变 |
| statistics → semantic | SemanticLearningPort.openSectionLearnerScan() → LearnerScanRef；readSectionLearnerAccounts(ref, afterAccountId, limit) → LearnerAccountPage | 按已确认节访问发现账号，不要求存在 semantic 画像、不要求登录；有界 keyset 分页、固定扫描上界，见下文全局刷新契约。 |
| account → semantic | 账号能力/撤销/删除事件与批量资格 Port | 已注销/禁用或无学生能力账号不得读结果；删除时清理用户投影 |
| semantic → backend-app | RecommendationReadPort, SemanticNetworkReadPort | 只读已持久投影及授权过滤；无向量计算依赖 |
| semantic → semantic | SemanticQueryPort | 后台专用，输入规范查询描述与冻结候选清单，返回确定排序邻接；不作为 HTTP 暴露 |

学习确认成功插入事实与 Outbox 必须同事务；当前 LearningVisits.confirm 外层非事务以便唯一冲突后另事务恢复，需在 store.insert 同一个事务内追加事件，不将整个 confirm 粗暴包事务。重复 visitId 仍按既有 409/重放契约；回滚不得发事件。课程投影激活及退役从归属模块现有事务发稳定事件，必须同时覆盖恢复/seed/模型代次切换。无事件入口不得悄悄写他域表。事件只带 IDs、版本和引用，不传向量、正文或用户历史。

### 1.1 冻结向量来源

- SourceManifestRef = {courseId, contentId, publicationEpoch, modelGeneration, manifestId, manifestDigest, expectedChunkCount}；manifestId 必须唯一定位 search 已核验的具体 attempt/scope（包括实际 candidateId 等内部身份，由 search 解释），不是按 courseId 与模型代次实时解析的别名。首次 freeze 在同一个一致短事务按当前正式发布的 contentId 和 publicationEpoch 选取未退役的已核验 scope，并复核 manifest 和活动模型代次。新版索引已核验、课程尚未切换时，仍冻结原正式版本。课程未发布返回空，已发布但无匹配快照时按来源暂不可读处理。
- SourcePage = {manifestRef, chunks[{chunkKey, locator, vectorDigest, embedding}], nextCursor, complete}。游标绑定完整 ref 与最后 chunkKey；chunkKey 稳定唯一升序，limit 有界；每页、每次重试必须回显同一 ref，核对维度、摘要、数量和范围；不得因新版本上线而自动切换。只读冻结版本，不要求跨页保持数据库长事务。search 可按现有保留规则清理旧快照；若无法证明该精确 manifest 仍完整可读（含部分清理、恢复代次失效），返回 SOURCE_MANIFEST_UNAVAILABLE，严禁拼接新版、跳过缺页或当成空课。
- semantic 在第一批页结果写入前将 ref 持久登记于本轮 batch；每页 staging、游标、累计校验信息在同一短事务写入，使用 (batchId, manifestId, chunkKey) 幂等身份或等价确定性聚合 checkpoint，恢复从已提交游标继续。不得持久复制全量原始向量；可只保存每节部分向量和/计数/摘要与确定性游标。最终核对 expectedChunkCount、manifestDigest 及活动资格。同一 manifest 暂不可读时保留原批次、检查点和截止时间，在重试预算内重验。确认当前发布内容、模型代次或已核验 manifest 已替换时，废弃该候选及 checkpoint，按当前事实登记新的待处理窗口（已有更新窗口则合并且不重置其时间）；不得发布旧版或将旧页带入新批次。即便旧版尚完整可读，也不得替代新版活动投影。
- 来源版本及 scope 清理归 search；semantic 只消费契约与持久引用。模型换代、恢复闸门、撤下仍按权威事实校验，不新增供应商调用。

### 1.2 全局推荐账号发现

LearnerScanRef = {upperAccountId?, scanOpenedAt}，由 statistics 在短事务取具有已确认、sectionId 非空访问事实的账号最大 UUID（按 PG UUID 顺序）；无记录时为空。LearnerAccountPage = {accountIds, nextAfterAccountId?, complete}，按 accountId ASC、distinct、after < accountId <= upper 的 keyset 页查询，每次 limit 1..配置批次上限；不使用 OFFSET，不返回原访问内容；statistics 负责合适索引和查询计划验证。上界是有界扫描边界，不声称跨页 MVCC 快照。现有画像由 semantic 自己按同样的独立固定上界/keyset 扫描，包含需要失效的旧画像。两路游标及上界与目标 corpusRevision 写入全局 batch checkpoint；不得从其他模块私表枚举。

每个有效账号登记 PERSONAL_REFRESH 所需 corpusRevision，使用 (modelGeneration, corpusRevision, accountId) 唯一全局派发回执；普通语料更新跨批次按上述三元组去重，两路交集只登记一次。Worker 启动或恢复代次变化后的全量对账在待处理窗口记录 pendingRecoveryScan，领取时冻结为 recoveryScan。只有这种重扫可用新的 batchId 更新同一回执并再次登记个人任务，以补偿停用期学习或先前失败。恢复批次内的两路交集和重复页仍然只登记一次。活动批次与后续待处理窗口分别保存恢复标记。每页资格复核、逐账号合并 dirty、回执及游标推进同事务（跨模块端口只读）；页重放不会二次推进。资格失效的账号跳过并按账号生命周期清理；完成仅表示所有页已登记，不表示所有个人榜单已发布。

扫描开始后新进入（含 UUID 小于已处理游标、超出上界、由无资格变为可用）的账号，依赖已提交节访问和恢复资格事件独立登记 PERSONAL_REFRESH；消费者在登记时读取当前活动语料代次/版本，并与该账号既有 desiredCorpusRevision 取 max（同代），不得使用事件产生时的旧语料作为上限。若活动语料在扫描期间再推进，后续全局窗口从头扫描新版本；新个人任务捕获当时活动 corpusRevision，若运行中版本变化则保留下一窗口。历史数据初始化/恢复先完成事实与事件对账，再执行全量账号扫描，不能依靠用户重新登录。账号删除/撤销即时读端拒绝；恢复资格事件重新核验学习事实后登记。

## 2. PG 关系与不变量

原表 `search_vector_snapshot`、`learning_visit` 与课程发布指针继续由各原模块负责。V11 建立语义投影关系和活动网络的计算策略元数据。有向邻接以完整候选投影的 ID 分组，图读取仅使用语料头所指向的活动投影。旧节点映射以半开修订区间复用，无需逐代复制向量。

| 表 | 关键关系 |
|---|---|
| `semantic_corpus` | `model_generation` 主键，维护 `corpus_revision,network_revision,network_projection_id,network_algorithm,minimum_similarity,course_k,local_k,cross_k,computed_at`；图谱修订不超过语料修订 |
| `semantic_vector_value` | `vector_digest` 主键，记录代次、维度、向量值和来源计数；数据库检查维度和非零模 |
| `semantic_vector_projection` | `(model_generation,node_key,valid_from)` 主键，`valid_until` 为半开结束，有效向量可空。同代同节点只有一个当前区间。节点携所属课、节、章、内容和发布代 |
| `semantic_network_neighbor` | `(network_projection_id,source_node_key,neighbor_family,rank)` 主键，同投影与源的目标唯一。有向邻接分三族，禁止自环并记录相似度 |
| `semantic_profile` | `account_id` 主键，画像行同时为活动榜单头，保存代次、语料修订、画像修订、输入摘要、EMA 向量和学过的来源节点 |
| `semantic_recommendation_item` | `(account_id,rank)` 主键，同账号课程唯一，保存内容版本、向量摘要、分数及原因课程、节和内容版本；画像与榜单同事务替换 |
| `semantic_compute_state` / `semantic_compute_batch` | 合并状态以任务类型和范围为键，保存当前活动批次与独立待处理窗口。批次单独记录恢复代、派发号、执行代、尝试 ID、截止期、冻结来源和检查点 |
| `semantic_recommend_dispatch_receipt` / `semantic_cache_eviction` | 前者按模型代次、语料修订、账号去重；后者登记账号缓存清理，允许调度角色补做 |

活动指针发布时写入 `ejml-f32-v1`、阈值及三族 K。普通读取走领域服务和共享端口。向量批读、增量快照、个人推荐距离及账号筛选使用绑定参数的原生 SQL。只有个人推荐查询使用 Redis 复用结果。

## 3. 事件与路由

在既有 broker topology、信封及事件去重规则上登记以下路由：semantic.course.changed、semantic.learning.confirmed、semantic.generation.changed、semantic.account.invalidated；到期执行 semantic.vector.project、semantic.network.refresh、semantic.personal.refresh、semantic.corpus.recommend.refresh。课程变更按 courseId，个人按 accountId，全局按 generation 固定分片。消息 payloadRef 指向权威对象/任务，包含 schemaVersion、eventId/taskId、sourceVersion；源事务写 Outbox，事件消费短事务合并 dirty 后 ACK，长计算消息只在提交结果/重试处置后 ACK。旧 recoveryEpoch/dispatchNo/executionEpoch 拒绝。拓扑和 .env 样例同步既有 init/maintenance/权限清单；不引入新 exchange 服务、不新增轮询。事件及任务进入 `project2.event` 与 `project2.task`，语义死信进入 `project2.dead.semantic`。

### 3.1 持久执行协议

- Worker 启动和恢复时，全量扫描及其派生任务沿用同一套批次、回执和执行代次校验。启动扫描将 pendingRecoveryScan 置为 true，领取时冻结为 recoveryScan。只有在持有执行权的页面提交中登记的派生任务继承该标记。带标记的窗口立即到期。普通窗口合入启动任务时，仅在到期时间提前且没有活动批次时递增 dispatchNo 并补发一次唤醒。原消息仍可到达，但不能再领取。已有活动批次先按原协议收口。
- 对账先查待首次发布的课程 ID，再查公开课程，避免两次读取之间的发布被遗漏。若同一课程已公开或已有映射，则直接核对向量。其余待首次发布课程只登记一次性标记，不创建任务或读取候选内容。发布事件到达后消费标记，若事件抢先落库则提前唤醒已登记的任务。没有待执行批次的标记不计入图谱更新状态。
- scope 行锁是窗口合并的串行点。日常业务事件按公共 event_consumer_receipt 去重，dirtyRevision 单调增加，首次 pending 分配独立 batchId、保存 first/last、hardDue=first+h；后续仅更新 pendingToRevision、last、due=min(last+w,hardDue)，不重置 first/hardDue。无活动批次时首次登记一个到期 Outbox；已有待唤醒意图则到期后复核并必要时以递增 dispatchNo 登记唯一替代意图，不每次事件发送；有活动批次时只持久 pending，活动收口后登记 pending Outbox。
- 到期首次领取在短事务锁 scope/batch、核对 recoveryEpoch、taskId、dispatchNo、回执和 due，冻结 pending 捕获范围、时间、目标语料代次，转为 active RUNNING，清空仅被领取的 pending 字段；生成 executionAttemptId、递增 executionEpoch、计数并设置 attemptDeadlineAt=min(now+attemptLimit,taskDeadlineAt)，taskDeadlineAt 在首次领取设置且重试/接手不延长。计算在事务外，后续新事件另建 pending ID/时间窗。
- 遵循 [公共长任务与 ACK](../../detailed-design/key-designs/异步任务与可靠事件.md#交付执行代次与-ack)：固定 SAC 分片、prefetch=1、原 channel 持未 ACK 投递。领取前用单次执行时限约束等待，领取后按持久化的 attemptDeadlineAt 收紧截止时间。GuardedWork 到期后由监听线程关闭原 channel（必要时物理连接）；broker 回收重投且仍 RUNNING、无终态/回执才可锁内接手，生成新 attemptId/epoch，核对尝试上限和原 taskDeadlineAt。不得仅因时间戳过期就在活动 channel 上并发接手。相同 channel 重复回调不再入场。所有页 checkpoint、结果及终态写入必须锁后校验 recoveryEpoch、batchId、dispatchNo、executionEpoch、executionAttemptId、截止期、捕获范围与当前业务资格；迟到执行者只能留允许的诊断。
- 本轮成功：提交结果、processedRevision 推进至 capturedTo（不能直接赋 dirty）、回执、清 active 以及 pending 的唯一到期 Outbox 同事务，再原 channel ACK。pending 原 first/last/hardDue 保留，若已到期 available_at=now，不能重新等完整窗口。重试：本轮保持 active/captured、checkpoint，原窗口及 pending 不变，提交 RETRY_WAIT、dispatchNo+1、retryAt 和 Outbox 后 ACK；接手不清 pending。提交不明关闭 channel，由重投读 PG。
- 同一输入暂不可读沿用上述重试路径，不为重试创建新批次。仅在源已替换时终止本候选、回执、清 active，将仍未覆盖的范围并入 pending（无 pending 才创建窗口；有 pending 绝不延长其 hardDue），登记下一意图；不发布不完整结果。失败耗尽终态 FAILED+死信，processed 不伪推进；若已有 pending，将未完成范围并入下一次基于完整当前事实的重算并按原 pending 截止派发，否则保留 failed 水位待维护补偿，新的事件可合并未覆盖范围。仅完整成功重算才能覆盖失败范围。正常/异常/恢复均不能丢后续事件；终态或被替换投递幂等 ACK。
- 分页任务以有界页提交 checkpoint 后在同事务登记下一 dispatch（READY continuation）并 ACK，保留本 batch 捕获水位和 taskDeadlineAt。executionEpoch 每次有效领取递增；attempt_count 是当前未收口页或工作单元的执行尝试数，只有完整提交该页 checkpoint 并安排下一工作单元时重置。任务总期限限制全部页。派发与执行截止不同于 pending 最大等候时间；队列阻塞或活动批次仍未收口时记录逾期，收口后立即派发。
- 首次领取且预算充足时一次计算、分组写入。超预算或重试时固定修订号，按源批扫描所有候选批并用 EJML 合并排名。执行令牌校验通过后，源批结果、末尾源键和源批上限同事务提交，最后一页才更新活动指针。续算可改变资源预算，不能更换修订号、阈值或 K。

## 4. HTTP 和共享类型

使用生产 `/api/v1` 前缀。统一 envelope/error、会话/CSRF、UUID、分页规则由现有基线负责。均 GET，登录且具学生能力；匿名 401、登录无能力 403、不可访问/不存在对象沿现有课程读取防探测口径，非法参数 400。正常无数据 200 空列表，未计算不是 5xx，图未建成且构建失败为 503 `SEMANTIC_NETWORK_UNAVAILABLE`；不开放管理员读取他人画像。缓存/图拓展绝不触发语义计算。

| Method/path | 输入/限制 | 输出 |
| --- | --- | --- |
| GET /api/v1/me/recommendations | limit 默认4，1..20 | recommendationAvailability = EMPTY / READY / UPDATING；computedAt 可空、items（共享课程卡字段、rank、reason 可空） |
| GET /api/v1/semantic-network | mode=COURSE，focusCourseId 可选，projectionId 可选，cursor 可选，limit 默认60/最大100 | networkAvailability、projectionId、computedAt、nodes、edges、nextCursor、minimumSimilarity；全局列表稳定排序（有焦点先按已计算近邻，无焦点按当前合法课程 ID），不根据临时查询打分 |
| GET /api/v1/courses/{courseId}/semantic-network | focusSectionId 可选，includeCrossCourse=true/false，projectionId 可选，cursor 可选，limit 默认60/最大100 | 同 GraphView；课内节点及已算近邻/跨课端点，展开/分页固定投影 |
| GET /api/v1/semantic-network/nodes | q 标题文本、courseId 可选、cursor、limit 默认20/最大50 | 当前可见标题及已投影节点的普通数据库查找，`{items,nextCursor}`；不调用向量/ES 语义搜索 |

Node = nodeKey（COURSE:uuid 或 SECTION:courseUuid:sectionUuid）、nodeType、courseId、sectionId?、chapterId?、contentId、title、courseTitle、chapterTitle?、category（所属课程当前可见的 CourseCategory，缺失或停用时为 null）。图谱和标题搜索共用该结构。Edge = source、target、edgeType=COURSE_SIMILARITY / SECTION_LOCAL_SIMILARITY / SECTION_CROSS_SIMILARITY / COURSE_MEMBERSHIP、similarity?。结构边 score null；语义边端点按 canonical 顺序，双向去重。无正文或内部向量字段。GraphView 最多 100 节点/500 边，边只能连接同响应节点；聚焦/扩展可返回有界关联节点；每页附 projectionId，跨页收到旧代次用 409 SEMANTIC_PROJECTION_CHANGED、UI 提示更新并重新取首屏；cursor 签入过滤条件与投影标识，不包含私人正文。权限变化立即重验，即使版本不变仍删掉不可见边/节点，不泄露隐藏数量。不能让无资格结果占可见分页计数；候选不足如实返回。

示例（合成 UUID 简写，仅描述结构，不是运行 fixture）：

```json
{
  "recommendationAvailability": "READY",
  "computedAt": "2026-12-20T12:30:00Z",
  "items": [
    {"courseId":"course-b","name":"数据库系统","rank":1,
     "reason":{"reasonType":"RELATED_RECENT_SECTION","courseId":"course-a","sectionId":"section-a","title":"并发控制"}}
  ]
}
```

推荐原因必须当前可访问且版本有效；失效时省略 reason，不能返回已撤下节名。课程卡仅用既有公开字段；榜单相似度不返回用户。GraphView 空态明确 UPDATING / EMPTY，旧图仅过滤合法端点，模型换代不跨代混用。UI 不显示裸状态码。网络与推荐都可返回合法旧数据及 computedAt，后台更新不阻塞读。

## 5. 配置及观测

下表列出语义模块的配置项和初值。部署时由应用启动校验参数范围。

| 参数 | 初值 |
| --- | --- |
| SEMANTIC_EMA_ALPHA / SEMANTIC_HISTORY_LIMIT / SEMANTIC_VISIT_BUCKET_SECONDS | 0.2 / 100 / 1800 |
| SEMANTIC_COURSE_K / SEMANTIC_LOCAL_K / SEMANTIC_CROSS_K / SEMANTIC_MIN_COSINE | 10 / 5 / 5 / 0.65 |
| SEMANTIC_RECOMMEND_K / SEMANTIC_QUERY_CACHE_TTL_SECONDS | 20（1–20） / 3600 |
| SEMANTIC_VECTOR_WINDOW_SECONDS / SEMANTIC_VECTOR_MAX_WAIT_SECONDS | 120 / 600 |
| SEMANTIC_NETWORK_WINDOW_SECONDS / SEMANTIC_NETWORK_MAX_WAIT_SECONDS | 600 / 1800 |
| SEMANTIC_NETWORK_COMPUTE_THREADS | 2（1–8） |
| SEMANTIC_NETWORK_BLOCK_SIZE | 128（1–512） |
| SEMANTIC_NETWORK_MEMORY_MB | 512 MiB（1–1024 MiB） |
| SEMANTIC_PERSONAL_WINDOW_SECONDS / SEMANTIC_PERSONAL_MAX_WAIT_SECONDS | 300 / 900 |
| SEMANTIC_CORPUS_WINDOW_SECONDS / SEMANTIC_CORPUS_MAX_WAIT_SECONDS | 900 / 3600 |
| SEMANTIC_RETENTION_DAYS | 7 |
| SEMANTIC_MQ_CONNECTION_TIMEOUT_MS | 3000 |
| SEMANTIC_QUERY_BATCH_SIZE / SEMANTIC_WORKER_CONCURRENCY / SEMANTIC_STATEMENT_TIMEOUT_MS | 64 / 1 / 10000 |
| SEMANTIC_EXECUTION_ATTEMPT_TIMEOUT_SECONDS / SEMANTIC_TASK_TIMEOUT_SECONDS / SEMANTIC_EXECUTION_MAX_ATTEMPTS | 120 / 3600 / 4 |
| SEMANTIC_LEARNER_SCAN_PAGE_SIZE | 100 |
| SEMANTIC_QUERY_CACHE_MAX_KEYS / SEMANTIC_QUERY_CACHE_MAX_BYTES | 10000 / 67108864 |

网络内存预算按一次构建估算快照和工作区，用于决定向量驻留方式及源批、候选批大小。JVM 堆还需容纳其他并发任务和运行时开销。`SEMANTIC_QUERY_BATCH_SIZE` 用于个人推荐的课程分页。推荐查询缓存每账号最多 64 个键，单值最多 32 KiB 且不得超过推荐 K。记录 dirty age、到期派发/计算耗时、批次合并率、vector reuse、query cache hit/miss、计算失败/重试、邻接边数及积压；沿现有日志/观测，不新增业务管理端运维页，不记录用户向量/历史/私有文本。
