<!--
Version: 0.1.3
Version-Datetime: 2026-12-23T21:49:10+08:00
-->

# 公共契约候选

## 1. 模块及唯一写入责任

新增 Maven semantic（projection、recommendation、network、persistence、async），对外接口由共享 contracts 提供；backend-app 负责 HTTP 与运行装配。不直接读写其他模块私表。普通持久化使用 JPA；向量专用 SQL 放所属领域仓储，绑定参数。以下名称为拟封板名称，不是已存在 Java 类。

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

原表 search_vector_snapshot、learning_visit、课程发布指针保留。以下为逻辑 schema，实施前确定 Flyway 编号、类型、FK、索引和授予；不指定生产现存迁移号，不修改已发布迁移。UUID 与现有对象 ID 一致，timestamptz、UTC 计算；业务状态字段按 AGENTS 使用对象专名。

| 表（semantic 唯一写） | 核心列/约束 |
| --- | --- |
| semantic_vector_value | vector_digest PK，model_generation、model_id、dimensions、algorithm_version、source_digest、embedding vector、source_count、created_at；同模型/算法/源摘要唯一，CHECK dimensions>0、vector_dims一致；写前有限/非零校验 |
| semantic_vector_projection | (corpus_revision,node_type,course_id,node_id) PK，content_id、publication_epoch、vector_digest FK、chapter_id nullable；COURSE node_id=course_id、SECTION chapter_id必有，模型代一致；只存映射，不存正文 |
| semantic_corpus | (model_generation,corpus_revision) PK，algorithm_version、candidate_manifest_digest、created_at、corpus_projection_status、completed_at；独立当前 ready 指针按 generation 唯一；local scope_revision 登记随课程映射变更 |
| semantic_profile | account_id PK，model_generation、profile_revision、source_digest、corpus_revision、interest_embedding vector、dimensions、last_visit_at、updated_at；无有效画像时移除向量或清空；账号删除级联由生命周期事件处理 |
| semantic_network_projection | network_projection_id PK，model_generation、corpus_revision、algorithm_version、network_projection_status、computed_at、manifest_digest；单一活动指针，防回退 |
| semantic_network_neighbor | (network_projection_id,neighbor_family,source_node_key,target_node_key) PK，source/target courseId、contentId、vector_digest、rank、similarity；每源/族 rank 唯一，rank>0，similarity 有限且 [-1,1]，禁止自环；族范围符合课程/节身份；源、目标 B-tree 双索引，反向失效可查；有向榜单即图谱持久边，API union 无向不另存重复边表 |
| semantic_recommendation_projection | recommendation_projection_id PK，account_id、profile_revision、corpus_revision、model_generation、recommendation_projection_status、computed_at；账号单一活动榜单指针 |
| semantic_recommendation_item | (recommendation_projection_id,rank) PK，course_id、content_id、vector_digest、similarity、reason_course_id、reason_section_id、reason_content_id；同榜 course_id 唯一，最多配置 K；排序不可在读时重新打分 |
| semantic_compute_state | (task_type,scope_key) PK，dirty_revision、processed_revision、active_batch_id nullable、pending_batch_id nullable、pending_from_revision/to_revision、pending_first_dirty_at、pending_last_dirty_at、pending_due_at、pending_hard_due_at、desired_corpus_generation/revision（个人/全局任务）、compute_scope_status；processed<=dirty，待处理字段整组有/无，pending_due<=pending_hard_due，活动与待处理批次 ID 不同；不得用活动批次字段覆盖 pending 窗口 |
| semantic_compute_batch | batch_id UUID PK（稳定 taskId），task_type、scope_key、captured_from_revision/to_revision、window_first_dirty_at/last_dirty_at/hard_due_at、recovery_epoch、dispatch_no、execution_epoch、execution_attempt_id、attempt_count、attempt_started_at、attempt_deadline_at、task_deadline_at、compute_batch_status、retry_at、input_manifest_ref、page_cursor/checkpoint、last_error_code；同 scope 最多一个活动批次，执行标识及截止非空（RUNNING），捕获范围/窗口时间在领取后不可变；首次 pending 建行时执行字段与捕获字段可空，领取时填充；终态及回执不可改写；存储两路账号扫描 checkpoint 和冻结来源引用，跨页 staging 按 batch 隔离 |
| semantic_recommend_dispatch_receipt | (model_generation,corpus_revision,account_id) PK，batch_id、registered_at；普通刷新按主键去重，恢复重扫仅在批次变化时更新；与个人 dirty 合并及全局页游标同事务；未收口回执不按时间裁剪 |
| semantic_scope_pointer | (projection_type,scope_key) PK，active_projection_id、active_revision、model_generation；事务 CAS 只推进合法代次，投影归属由数据库/服务双验 |

候选及已发布映射允许使用 COW/引用既有 vector value；不物理复制原始向量。规模增大再做分区/ANN，不把预估当实测。索引覆盖节点/课程/代次、正反邻接、accountId/rank、待处理任务到期；运行身份权限按 domain-storage-registry 扩展，不给 API 语义计算写权限（共享进程部署时以逻辑调用边界约束，#111 后分别授予）。缓存全部 Redis 非持久表。不要将 Top-K cache 与业务投影混为一谈。

## 3. 事件与路由

在既有 broker topology、信封及事件去重规则上登记拟议路由：semantic.course.changed、semantic.learning.confirmed、semantic.generation.changed、semantic.account.invalidated；到期执行 semantic.vector.project、semantic.network.refresh、semantic.personal.refresh、semantic.corpus.recommend.refresh。课程变更按 courseId，个人按 accountId，全局按 generation 固定分片。消息 payloadRef 指向权威对象/任务，包含 schemaVersion、eventId/taskId、sourceVersion；源事务写 Outbox，事件消费短事务合并 dirty 后 ACK，长计算消息只在提交结果/重试处置后 ACK。旧 recoveryEpoch/dispatchNo/executionEpoch 拒绝。拓扑和 .env 样例同步既有 init/maintenance/权限清单；不引入新 exchange 服务、不新增轮询。实际 routingKey 命名在共享契约封板依据当前拓扑定稿。

### 3.1 持久执行协议

- Worker 启动和恢复时，全量扫描及其派生任务沿用同一套批次、回执和执行代次校验。启动扫描将 pendingRecoveryScan 置为 true，领取时冻结为 recoveryScan。只有在持有执行权的页面提交中登记的派生任务继承该标记。带标记的窗口立即到期。普通窗口合入启动任务时，仅在到期时间提前且没有活动批次时递增 dispatchNo 并补发一次唤醒。原消息仍可到达，但不能再领取。已有活动批次先按原协议收口。
- 对账先查待首次发布的课程 ID，再查公开课程，避免两次读取之间的发布被遗漏。若同一课程已公开或已有映射，则直接核对向量。其余待首次发布课程只登记一次性标记，不创建任务或读取候选内容。发布事件到达后消费标记，若事件抢先落库则提前唤醒已登记的任务。没有待执行批次的标记不计入图谱更新状态。
- scope 行锁是窗口合并的串行点。日常业务事件按公共 event_consumer_receipt 去重，dirtyRevision 单调增加，首次 pending 分配独立 batchId、保存 first/last、hardDue=first+h；后续仅更新 pendingToRevision、last、due=min(last+w,hardDue)，不重置 first/hardDue。无活动批次时首次登记一个到期 Outbox；已有待唤醒意图则到期后复核并必要时以递增 dispatchNo 登记唯一替代意图，不每次事件发送；有活动批次时只持久 pending，活动收口后登记 pending Outbox。
- 到期首次领取在短事务锁 scope/batch、核对 recoveryEpoch、taskId、dispatchNo、回执和 due，冻结 pending 捕获范围、时间、目标语料代次，转为 active RUNNING，清空仅被领取的 pending 字段；生成 executionAttemptId、递增 executionEpoch、计数并设置 attemptDeadlineAt=min(now+attemptLimit,taskDeadlineAt)，taskDeadlineAt 在首次领取设置且重试/接手不延长。计算在事务外，后续新事件另建 pending ID/时间窗。
- 遵循 [公共长任务与 ACK](../../detailed-design/key-designs/异步任务与可靠事件.md#交付执行代次与-ack)：固定 SAC 分片、prefetch=1、原 channel 持未 ACK 投递。领取前用单次执行时限约束等待，领取后按持久化的 attemptDeadlineAt 收紧截止时间。GuardedWork 到期后由监听线程关闭原 channel（必要时物理连接）；broker 回收重投且仍 RUNNING、无终态/回执才可锁内接手，生成新 attemptId/epoch，核对尝试上限和原 taskDeadlineAt。不得仅因时间戳过期就在活动 channel 上并发接手。相同 channel 重复回调不再入场。所有页 checkpoint、结果及终态写入必须锁后校验 recoveryEpoch、batchId、dispatchNo、executionEpoch、executionAttemptId、截止期、捕获范围与当前业务资格；迟到执行者只能留允许的诊断。
- 本轮成功：提交结果、processedRevision 推进至 capturedTo（不能直接赋 dirty）、回执、清 active 以及 pending 的唯一到期 Outbox 同事务，再原 channel ACK。pending 原 first/last/hardDue 保留，若已到期 available_at=now，不能重新等完整窗口。重试：本轮保持 active/captured、checkpoint，原窗口及 pending 不变，提交 RETRY_WAIT、dispatchNo+1、retryAt 和 Outbox 后 ACK；接手不清 pending。提交不明关闭 channel，由重投读 PG。
- 同一输入暂不可读沿用上述重试路径，不为重试创建新批次。仅在源已替换时终止本候选、回执、清 active，将仍未覆盖的范围并入 pending（无 pending 才创建窗口；有 pending 绝不延长其 hardDue），登记下一意图；不发布不完整结果。失败耗尽终态 FAILED+死信，processed 不伪推进；若已有 pending，将未完成范围并入下一次基于完整当前事实的重算并按原 pending 截止派发，否则保留 failed 水位待维护补偿，新的事件可合并未覆盖范围。仅完整成功重算才能覆盖失败范围。正常/异常/恢复均不能丢后续事件；终态或被替换投递幂等 ACK。
- 全局/全量任务以有界页/批次 checkpoint 提交后在同事务登记下一 dispatch（READY continuation）并 ACK，保留本 batch 捕获水位和 taskDeadlineAt；不跨整个全量任务持有一个 delivery，分页续接不重置任务期限。executionEpoch 每次有效领取递增；attempt_count 是当前未收口页/工作单元的执行尝试数（包含首次领取和异常接手），只有完整提交该页 checkpoint 并安排下一工作单元时重置，正常续页不耗尽下一页的重试额度；任务总期限限制全部页。派发与执行截止不同于 pending 最大等候时间；队列阻塞/活动批次仍未收口时记录逾期，收口后立即派发。

## 4. HTTP 和共享类型

路径候选采用当前 API 统一前缀（实施前核对路由约定）；统一 envelope/error、会话/CSRF、UUID、分页规则由现有基线负责。均 GET，登录且具学生能力；匿名 401、登录无能力 403、不可访问/不存在对象沿现有课程读取防探测口径，非法参数 400。正常无数据 200 空列表，未计算不是 5xx，持久层不可用 5xx；不开放管理员读取他人画像。缓存/图拓展绝不触发语义计算。

| Method/path | 输入/限制 | 输出 |
| --- | --- | --- |
| GET /api/v1/me/recommendations | limit 默认4，1..20 | recommendationAvailability = EMPTY / READY / UPDATING；computedAt 可空、items（共享课程卡字段、rank、reason 可空） |
| GET /api/v1/semantic-network | mode=COURSE，focusCourseId 可选，cursor 可选，limit 默认60/最大100 | networkAvailability、projectionId、computedAt、nodes、edges、nextCursor；全局列表稳定排序（有焦点先按已计算近邻，无焦点按当前合法课程 ID），不根据临时查询打分 |
| GET /api/v1/courses/{courseId}/semantic-network | focusSectionId 可选，includeCrossCourse=true/false，projectionId 可选，cursor 可选，limit 默认60/最大100 | 同 GraphView；课内节点及已算近邻/跨课端点，展开/分页固定投影 |
| GET /api/v1/semantic-network/nodes | q 标题文本、courseId 可选、cursor、limit 默认20/最大50 | 当前可见标题的普通数据库查找，NodeSummary；不调用向量/ES 语义搜索 |

Node = nodeKey（COURSE:uuid 或 SECTION:courseUuid:sectionUuid）、nodeType、courseId、sectionId?、chapterId?、contentId、title、courseTitle、chapterTitle?、category（所属课程当前可见的 CourseCategory，缺失或停用时为 null）。图谱和标题搜索共用该结构。Edge = source、target、edgeType=COURSE_SIMILARITY / SECTION_LOCAL_SIMILARITY / SECTION_CROSS_SIMILARITY / COURSE_MEMBERSHIP、similarity?。结构边 score null；语义边端点按 canonical 顺序，双向去重。无正文或内部向量字段。GraphView 最多 100 节点/500 边，边只能连接同响应节点；聚焦/扩展可返回有界关联节点；每页附 projectionId，跨页收到旧代次用 409 SEMANTIC_PROJECTION_CHANGED、UI 提示更新并重新取首屏；cursor 签入过滤条件与投影标识，不包含私人正文。权限变化立即重验，即使版本不变仍删掉不可见边/节点，不泄露隐藏数量。不能让无资格结果占可见分页计数；候选不足如实返回。

示例（合成 UUID 简写，仅描述结构，不是运行 fixture）：

```json
{
  "recommendationAvailability": "READY",
  "computedAt": "2026-12-20T12:30:00Z",
  "items": [
    {"courseId":"course-b","title":"数据库系统","rank":1,
     "reason":{"reasonType":"RELATED_RECENT_SECTION","courseId":"course-a","sectionId":"section-a","title":"并发控制"}}
  ]
}
```

推荐原因必须当前可访问且版本有效；失效时省略 reason，不能返回已撤下节名。课程卡仅用既有公开字段；榜单相似度不返回用户。GraphView 空态明确 UPDATING / EMPTY，旧图仅过滤合法端点，模型换代不跨代混用。UI 不显示裸状态码。网络与推荐都可返回合法旧数据及 computedAt，后台更新不阻塞读。

## 5. 配置及观测（候选初值）

所有新键写入无秘密环境样例并验证范围/启动失败规则；不硬编码生产参数。以下为 feature 的 limits 默认值，真实配置以封板为准。

| 参数 | 初值 |
| --- | --- |
| SEMANTIC_EMA_ALPHA / SEMANTIC_HISTORY_LIMIT / SEMANTIC_VISIT_BUCKET_SECONDS | 0.2 / 100 / 1800 |
| SEMANTIC_COURSE_K / SEMANTIC_LOCAL_K / SEMANTIC_CROSS_K / SEMANTIC_MIN_COSINE | 10 / 5 / 5 / 0.65 |
| SEMANTIC_RECOMMEND_K / SEMANTIC_QUERY_CACHE_TTL_SECONDS | 20 / 3600 |
| SEMANTIC_VECTOR_WINDOW_SECONDS / SEMANTIC_VECTOR_MAX_WAIT_SECONDS | 120 / 600 |
| SEMANTIC_NETWORK_WINDOW_SECONDS / SEMANTIC_NETWORK_MAX_WAIT_SECONDS | 600 / 1800 |
| SEMANTIC_PERSONAL_WINDOW_SECONDS / SEMANTIC_PERSONAL_MAX_WAIT_SECONDS | 300 / 900 |
| SEMANTIC_CORPUS_WINDOW_SECONDS / SEMANTIC_CORPUS_MAX_WAIT_SECONDS | 900 / 3600 |
| SEMANTIC_ENABLED / SEMANTIC_RETENTION_DAYS | true / 7 |
| SEMANTIC_MQ_CONNECTION_TIMEOUT_MS | 3000 |
| SEMANTIC_QUERY_BATCH_SIZE / SEMANTIC_WORKER_CONCURRENCY / SEMANTIC_STATEMENT_TIMEOUT_MS | 64 / 1 / 10000 |
| SEMANTIC_EXECUTION_ATTEMPT_TIMEOUT_SECONDS / SEMANTIC_TASK_TIMEOUT_SECONDS / SEMANTIC_EXECUTION_MAX_ATTEMPTS | 120 / 3600 / 4 |
| SEMANTIC_LEARNER_SCAN_PAGE_SIZE | 100 |
| SEMANTIC_QUERY_CACHE_MAX_KEYS / SEMANTIC_QUERY_CACHE_MAX_BYTES | 10000 / 67108864 |

已有共享分页上限适用；最大图节点/边、查询缓存单值容量、配置值与安全边界需联动校验。记录 dirty age、到期派发/计算耗时、批次合并率、vector reuse、query cache hit/miss、计算失败/重试、邻接边数及积压；沿现有日志/观测，不新增业务管理端运维页，不记录用户向量/历史/私有文本。 
