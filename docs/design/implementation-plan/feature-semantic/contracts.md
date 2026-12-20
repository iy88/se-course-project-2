<!--
Version: 0.1.0
Version-Datetime: 2026-12-20T22:34:00+08:00
-->

# 公共契约候选

## 1. 模块及唯一写入责任

新增 Maven semantic（projection、recommendation、network、persistence、async），对外接口由共享 contracts 提供；backend-app 负责 HTTP 与运行装配。不直接读写其他模块私表。普通持久化使用 JPA；向量专用 SQL 放所属领域仓储，绑定参数。以下名称为拟封板名称，不是已存在 Java 类。

| Provider → Consumer | Port/事件 | 语义 |
| --- | --- | --- |
| search → semantic | SemanticSourcePort.readPublishedVectorManifest(courseId, generation, cursor) | 读取已核验活动 COURSE scope 的冻结切片向量、定位、指纹和版本，分页有稳定顺序/manifest；不能返回未激活候选 |
| course → semantic | SemanticCourseCatalogPort.readCurrent/validateNodes(accountId, keys) | 批读当前内容版本、章/节及课程摘要、可访问资格；不接受调用者自报身份 |
| statistics → semantic | SemanticLearningPort.readRecentSectionVisits(accountId, cursor, limit), readVisitedCourseIds(accountId, candidateIds) | 读取本人已确认事实及候选课访问集合，按 occurredAt/visitId 稳定分页；业务确认、统计归属不改变 |
| account → semantic | 账号能力/撤销/删除事件与批量资格 Port | 已注销/禁用或无学生能力账号不得读结果；删除时清理用户投影 |
| semantic → backend-app | RecommendationReadPort, SemanticNetworkReadPort | 只读已持久投影及授权过滤；无向量计算依赖 |
| semantic → semantic | SemanticQueryPort | 后台专用，输入规范查询描述与冻结候选清单，返回确定排序邻接；不作为 HTTP 暴露 |

学习确认成功插入事实与 Outbox 必须同事务；当前 LearningVisits.confirm 外层非事务以便唯一冲突后另事务恢复，需在 store.insert 同一个事务内追加事件，不将整个 confirm 粗暴包事务。重复 visitId 仍按既有 409/重放契约；回滚不得发事件。课程投影激活及退役从归属模块现有事务发稳定事件，必须同时覆盖恢复/seed/模型代次切换。无事件入口不得悄悄写他域表。事件只带 IDs、版本和引用，不传向量、正文或用户历史。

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
| semantic_compute_state | (task_type,scope_key) PK，task_id、dirty_revision、processed_revision、first_dirty_at、last_dirty_at、next_run_at、execution_epoch、dispatch_no、compute_task_status、attempt、retry_at、input_manifest、page_cursor、last_error_code；processed<=dirty；持久全局批次游标/回执按现有 consumer receipt 契约 |
| semantic_scope_pointer | (projection_type,scope_key) PK，active_projection_id、active_revision、model_generation；事务 CAS 只推进合法代次，投影归属由数据库/服务双验 |

候选及已发布映射允许使用 COW/引用既有 vector value；不物理复制原始向量。规模增大再做分区/ANN，不把预估当实测。索引覆盖节点/课程/代次、正反邻接、accountId/rank、待处理任务到期；运行身份权限按 domain-storage-registry 扩展，不给 API 语义计算写权限（共享进程部署时以逻辑调用边界约束，#111 后分别授予）。缓存全部 Redis 非持久表。不要将 Top-K cache 与业务投影混为一谈。

## 3. 事件与路由

在既有 broker topology、信封及事件去重规则上登记拟议路由：semantic.course.changed、semantic.learning.confirmed、semantic.generation.changed、semantic.account.invalidated；到期执行 semantic.vector.project、semantic.network.refresh、semantic.personal.refresh、semantic.corpus.recommend.refresh。课程变更按 courseId，个人按 accountId，全局按 generation 固定分片。消息 payloadRef 指向权威对象/任务，包含 schemaVersion、eventId/taskId、sourceVersion；源事务写 Outbox，事件消费短事务合并 dirty 后 ACK，长计算消息只在提交结果/重试处置后 ACK。旧 recoveryEpoch/dispatchNo/executionEpoch 拒绝。拓扑和 .env 样例同步既有 init/maintenance/权限清单；不引入新 exchange 服务、不新增轮询。实际 routingKey 命名在共享契约封板依据当前拓扑定稿。

## 4. HTTP 和共享类型

路径候选采用当前 API 统一前缀（实施前核对路由约定）；统一 envelope/error、会话/CSRF、UUID、分页规则由现有基线负责。均 GET，登录且具学生能力；匿名 401、登录无能力 403、不可访问/不存在对象沿现有课程读取防探测口径，非法参数 400。正常无数据 200 空列表，未计算不是 5xx，持久层不可用 5xx；不开放管理员读取他人画像。缓存/图拓展绝不触发语义计算。

| Method/path | 输入/限制 | 输出 |
| --- | --- | --- |
| GET /api/v1/me/recommendations | limit 默认4，1..20 | recommendationAvailability = EMPTY / READY / UPDATING；computedAt 可空、items（共享课程卡字段、rank、reason 可空） |
| GET /api/v1/semantic-network | mode=COURSE，focusCourseId 可选，cursor 可选，limit 默认60/最大100 | networkAvailability、projectionId、computedAt、nodes、edges、nextCursor；全局列表稳定排序（有焦点先按已计算近邻，无焦点按当前合法课程 ID），不根据临时查询打分 |
| GET /api/v1/courses/{courseId}/semantic-network | focusSectionId 可选，includeCrossCourse=true/false，projectionId 可选，cursor 可选，limit 默认60/最大100 | 同 GraphView；课内节点及已算近邻/跨课端点，展开/分页固定投影 |
| GET /api/v1/semantic-network/nodes | q 标题文本、courseId 可选、cursor、limit 默认20/最大50 | 当前可见标题的普通数据库查找，NodeSummary；不调用向量/ES 语义搜索 |

Node = nodeKey（COURSE:uuid 或 SECTION:courseUuid:sectionUuid）、nodeType、courseId、sectionId?、chapterId?、contentId、title；Edge = source、target、edgeType=COURSE_SIMILARITY / SECTION_LOCAL_SIMILARITY / SECTION_CROSS_SIMILARITY / COURSE_MEMBERSHIP、similarity?。结构边 score null；语义边端点按 canonical 顺序，双向去重。无正文或内部向量字段。GraphView 最多 100 节点/500 边，边只能连接同响应节点；聚焦/扩展可返回有界关联节点；每页附 projectionId，跨页收到旧代次用 409 SEMANTIC_PROJECTION_CHANGED、UI 提示更新并重新取首屏；cursor 签入过滤条件与投影标识，不包含私人正文。权限变化立即重验，即使版本不变仍删掉不可见边/节点，不泄露隐藏数量。不能让无资格结果占可见分页计数；候选不足如实返回。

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
| SEMANTIC_QUERY_BATCH_SIZE / SEMANTIC_WORKER_CONCURRENCY / SEMANTIC_STATEMENT_TIMEOUT_MS | 64 / 1 / 10000 |
| SEMANTIC_QUERY_CACHE_MAX_KEYS / SEMANTIC_QUERY_CACHE_MAX_BYTES | 10000 / 67108864 |

已有共享分页上限适用；最大图节点/边、查询缓存单值容量、配置值与安全边界需联动校验。记录 dirty age、到期派发/计算耗时、批次合并率、vector reuse、query cache hit/miss、计算失败/重试、邻接边数及积压；沿现有日志/观测，不新增业务管理端运维页，不记录用户向量/历史/私有文本。 
