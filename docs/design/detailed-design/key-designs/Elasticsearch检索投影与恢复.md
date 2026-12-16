# Elasticsearch 检索投影、发布一致性与恢复

D0 草案 0.1.1，2026-12-05。依据 [Issue #33](https://github.com/iy88/se-course-project-2/issues/33)、[Issue #32](https://github.com/iy88/se-course-project-2/issues/32)、[ADR-03](../../decisions/adr/ADR-03-Spring-AI自实现RAG.md) 和现有 [问答与历史](问答与历史.md) 契约。本文只定义生产设计；MVP 已验证的 Elasticsearch、`cross_fields`、kNN 和 RRF 行为作为实现参考，不直接成为生产状态协议。

## 决策边界

- PostgreSQL 是资料版本、提取快照、检索资格、发布指针、任务执行代次和问答历史的唯一事实源。Elasticsearch 是可重建的检索投影，不承担业务资格或活动版本判定。
- Elasticsearch 同索引承载中文 BM25 与 dense vector kNN，应用仍通过 Spring AI 和既有问答编排执行召回、资格复核、重排、图文预算和生成。
- PostgreSQL 的 `qa_index_chunk.embedding` 使用 pgvector 的 `vector` 类型保存文档向量，不建立 HNSW、IVFFlat 或其他 pgvector 向量索引。向量快照用于恢复和重建 Elasticsearch，不参与在线 ANN 查询。
- PostgreSQL 的 embedding generation 记录实际模型 ID 和维度。列使用无固定维度的 `vector`，应用在写入和查询时校验维度；模型或维度变化创建新全库代和新 Elasticsearch 索引，不混用向量。
- Redis 继续承担 Session、跨实例协调和短时通知；OSS 继续保存原件和图文派生对象。二者不保存 Elasticsearch 的权威活动指针。
- 首版部署单个 Elasticsearch 节点，不要求搜索集群。应用实例保持同构多实例，共享 PostgreSQL、RabbitMQ、Redis、Elasticsearch 和 OSS。

Lucene 本地索引、`IndexWriter`、`SearcherManager`、本地索引卷和 pgvector ANN 查询全部退出运行架构。pgvector 扩展只提供向量类型、维度与距离运算校验，不建立向量索引。

## Elasticsearch 索引模型

当前可复现基线为 Java 27、Spring Boot 4.1.2、Elasticsearch 9.5.7 和官方 `co.elastic.clients:elasticsearch-rest5-client:9.5.0`，依赖与启动方式见 [Elasticsearch MVP 实验台](../../../../experiments/rag-mvp-elasticsearch/README.md)。这组版本已在 MVP 中跑通索引创建、Bulk、BM25 与 kNN。升级任一组件前必须重新验证官方兼容矩阵、mapping、客户端 API 和恢复流程，不能只按主版本号替换依赖。

每个全库 `embeddingGeneration` 使用独立索引，名称为 `ELASTICSEARCH_INDEX_PREFIX + embeddingGeneration`，例如部署前缀 `rag-chunks-gdev-` 与代次键 `g<generation-key>` 组成 `rag-chunks-gdev-g<generation-key>`。索引映射设置 `dynamic: strict`，首版可使用 1 primary shard、0 replica；副本和分片数按容量验证决定。

| 字段 | 类型或配置 | 用途 |
|---|---|---|
| `document_kind` | `keyword` | `chunk` 或 `manifest`，召回只匹配 `chunk` |
| `chunk_id` | `keyword` | 项目稳定切片 ID |
| `scope_key` | `keyword` | `materialId + publicationEpoch + buildAttempt` 的精确检索范围 |
| `build_attempt` | `keyword` | 一次不可变写入尝试；重新执行已进入 ES 写入的阶段时必须换新值 |
| `material_id` | `keyword` | 资格复核和清理 |
| `material_version_id` | `keyword` | 固定资料版本 |
| `material_file_id` | `keyword` | 固定文件身份 |
| `embedding_generation` | `keyword` | 全库 Embedding 代 |
| `publication_epoch` | `long` | 单资料发布代 |
| `source_revision` | `long` | 发布时的源修订 |
| `title`、`section`、`body` | `text`，CJK analyzer | BM25；字段权重由注册的索引配置确定 |
| `embedding` | `dense_vector`，固定本代维度，cosine | kNN；仅在 Elasticsearch 中建立 ANN 索引 |
| `chunk_count`、`chunk_digest` | `integer`、`keyword` | manifest 的可见性、条数和摘要校验 |

首版向量检索基线为 `dense_vector` cosine、`index_options.type=hnsw`、`m=16`、`ef_construction=100`；查询目标 `k=8`、初始 `num_candidates=64`，再按有界补召回规则扩大。该参数与 1 primary shard、0 replica 只作为实现和测试起点，正式值必须通过真实向量规模、P95、召回重合和段合并峰值验证。

文档 ID 使用确定性摘要：

```text
SHA-256(embeddingGeneration + materialId + publicationEpoch + buildAttempt + chunkId)
```

同一 build attempt 的重放覆盖相同文档，不产生重复；不同 attempt 的文档 ID 和 scope 不同。每个 build attempt 另写一条稳定 manifest，记录有序切片 ID 摘要、条数、提取代、源修订和 attempt ID。合法空目标也必须写 manifest，不能以“没有搜索结果”代替成功发布。

## PostgreSQL 向量快照

`qa_index_chunk` 保存完整切片正文、来源定位、`embedding_model`、generation/epoch 目标及 `embedding vector`。该表不建向量索引。发布和恢复流程从这些快照构建 Elasticsearch，模型未变化时无需重新调用 Embedding。

向量仍属于 PostgreSQL 备份与 PITR 范围。快照摘要与 generation 的模型、维度、切片清单共同构成可重建证明。发布事务只有在 PostgreSQL 快照与 Elasticsearch manifest 的条数、摘要和版本目标一致后才推进活动指针。

## 发布协议

批量上传的各个文件形成独立资料；审核生效、发布目标、活动指针、撤下和重试均以单资料为单位。一个版本可产生多条切片和多个派生图像，来源均关联该版本的唯一原件。

代次仍分为全库 `embeddingGeneration` 和单资料 `publicationEpoch`。同一资料的新发布代单调递增，全库换代、资料替换、撤下、修复和空清单沿用既有业务语义。

1. **登记任务。** 审核通过事务登记待发布版本与 `qa_index_job`，记录预期活动版本和源修订，以及目标源修订（预期值加一）。当前活动修订在激活前保持原值；撤下立即推进活动修订并登记清理任务。任务带资料、全库代、发布代、目标版本、提取代、操作、执行代次和当前阶段；业务事务同时写公共 Outbox。重复业务决定沿用原意图，旧 Worker 或旧执行代次不能提交。
2. **分配不可变 attempt。** MQ 执行准入时为新构建分配不可变 `buildAttempt`。同一有效执行代次可重放确定性批次；进入 ES 写入后再次执行必须换新 attempt，不得复用旧 scope。
3. **冻结 PG 快照。** Worker 按 KD-03 的 `readBlocksForPublication` 读取待发布候选（重建当前版时使用其已冻结快照），生成切片并由 Model 完成事件交付向量，写入目标 generation/epoch/attempt 的 `qa_index_chunk` 和图文关系。写入后计算有序切片摘要、正文摘要和向量摘要；合法空目标写零条证明。
4. **写 ES 目标。** 使用包含 attempt 的 deterministic document ID Bulk manifest 和全部 `chunk`。每批检查 HTTP 成功、`errors=false` 和每个 item 的结果；不能只看顶层响应。
5. **刷新与验证。** 使用 `refresh=wait_for`，超时属于结果未知，按相同 attempt ID 重试后再核验。按该 attempt 的 `scope_key` 和 `document_kind` 查询 manifest、文档数、摘要及关键字段；禁止使用一次全局 `_cat/count` 代替目标级核对。
6. **条件激活。** PostgreSQL 事务重新锁定任务，比较当前全库代、资料状态、版本、源修订、提取快照、预期活动发布代、attempt 和当前执行代次，业务版本发布时，在同一提交中把已通过待发布的版本置为 AVAILABLE、原版置为 SUPERSEDED，并更新活动源修订和活动指针指向已验证 attempt。撤下、全库换代或其他写入使前提不符时拒绝激活；待发布版本仍有效且仅全库代变化时，基于新活动代重新构建。事务内不执行 Elasticsearch I/O。
7. **清理。** 只有新 attempt 激活且无在途读取后才按旧 `scope_key` 清理旧投影。清理失败不恢复旧版业务资格；任务可安全重放。

全库换代使用同一协议准备完整候选代。候选 manifest 必须覆盖当时所有可用资料及合法零目标；期间发生生效、撤下或修复时更新候选清单。只有 PG 活动指针切换成功后，新 generation 才成为查询配置。

Bulk 部分失败、连接中断或超时未知时保留当前 attempt 与诊断。重试依赖同一 attempt 内的确定性文档 ID 和目标摘要；验证成功后才能完成。候选构建或核验失败期间旧活动指针仍然有效。冷启动恢复将待发布候选与已激活投影分别对账。已写入但 PG 未激活的 attempt 不进入活动 scope，由后续精确清理处理。

执行代次只能阻止旧 Worker 推进 PG 指针，不能撤销已经发出的网络请求。attempt 隔离因此是必要条件：接管者激活新 attempt 后，旧 Worker 即使迟到 Bulk 成功，也只写入自己的旧 scope，不能修改新活动的 manifest 或切片。查询、验证和清理始终使用 PG 指向的精确 attempt scope。

索引按 PREPARE → EMBEDDING_WAIT → ES_WRITE_VERIFY → ACTIVATE 分段。PREPARE 冻结提取和切片输入并登记 Model 批量向量任务；任务保存阶段版本、目标及所需模型任务 ID 集合。完成事件锁后核对阶段、任务与输入引用，提交最后一批结果时一次性登记 ES 写入。各阶段提交下一意图后 ACK，等待向量不占用索引分片。正常阶段切换可引用本次已冻结的有效快照；若 ES 写入已开始后发生中断，重新执行分配新 build attempt，可复制经核验的 PG 向量快照，旧 Bulk 只影响旧 scope。全库重建按同样阶段为范围内资料分派子任务，检查所有对象与源修订后原子切换全库代。清理以精确旧 scope 为目标，执行时复核活动指针和保留规则。


## 检索与候选一致性

每次提问在 PostgreSQL 一致性快照中取得活动全库代、允许的资料版本及对应 `scope_key`。快照按资料的当前上线课程绑定筛选；上线或最后一个绑定失效通过 PostgreSQL 资格立即体现，无须重建内容投影。该集合是本次检索的唯一资格边界，不缓存为长期结果。

查询使用 Elasticsearch `_msearch`：

- BM25 leg 使用 CJK 分词、`cross_fields` 和注册的字段权重，过滤 `document_kind=chunk`、活动 generation 和 `scope_key` 集合。
- kNN leg 使用同一过滤条件、固定本代维度、cosine 和配置化的 `k`、`num_candidates`。
- 两路返回稳定切片 ID，应用按 RRF 融合；常数、候选数和字段权重进入索引/检索配置版本，便于回放和 A/B 对比。

活动 scope 使用 PG 当前指针指向的已验证 attempt，不使用逻辑目标下的“最新 attempt”或未验证 attempt。活动目标集合超过 Elasticsearch `terms` 上限时，按稳定哈希拆成互斥 cohort；每个 cohort 分别产生 BM25 排名和 kNN 排名，再先把同一路的 cohort 结果按原始分数、distance 和稳定 chunkId 合并为该路全局排名，最后才执行 BM25/kNN RRF。

补召回必须有界且按渠道执行：

- **BM25** 使用 `search_after` 继续翻页，页大小、最大扫描条数和总期限由检索配置限制。
- **kNN** 固定窗口不能靠翻页扩展；按配置阶梯同步增大 `k` 与 `num_candidates`，例如从目标数逐档扩至上限，去重后重新合并。不可只扩大返回数而保持候选池不变。
- 每次扩大后按 PG 当前活动指针复核候选。达到目标数、所有覆盖范围耗尽或触及上限后停止。

如果所有 cohort 和依赖均成功但合格候选确实不足，返回明确的“可用证据不足”；如果任一 ES 请求失败、超时、结果不完整或 PG 资格复核无法完成，则返回依赖失败或可重试错误。

生成向模型发送前、模型完成后再次复核版本与访问资格。撤下事务提交即失去业务资格，不依赖 Elasticsearch refresh 或物理删除。

## Reranker 与图文证据

所有 Web 问答走 `/api/ask`，成功召回后使用配置的百炼 Reranker 对当前候选重排，再按现有前四条证据预算组装文本和图片。Reranker 模型变更只影响新请求，不重建 Elasticsearch 或 PG 向量。

离线 `/api/recall` 和召回基准直接返回混合召回候选，不调用 Reranker。测试分别记录离线候选的 Hit@k 和 Web 最终回答质量。

图片关系保留在 PostgreSQL 冻结提取快照中。Elasticsearch 只携带定位必要字段，不保存图片字节或长期 URL。重排后选图仍复核当前版本、权限、活动发布代和媒体预算。

## 多实例、故障与降级

- 同一 backend-app JAR 可运行多个同构实例，任意实例可处理 HTTP 与 SSE。共享 PG、RabbitMQ、Redis、ES 和 OSS，不要求会话粘滞或本地索引。
- PostgreSQL、RabbitMQ、Redis、Elasticsearch 和 OSS 都是生产运行依赖。材料型问答在 Elasticsearch 不可用、投影未验证或资格快照不可取得时返回依赖不可用；不得把空结果当作“资料不足”。
- 非检索功能不被 Elasticsearch 健康状态无条件拖垮。应用 liveness 只检查进程，readiness 区分通用接入能力、异步投递能力和材料型 RAG 能力；发布后验证分别探测 PG、RabbitMQ、Redis、ES、OSS 和模型 API。
- 共享 MQ 触发索引阶段；channel 关闭后重投未确认阶段，旧执行代次不能推进终态。启动迁移只有一个受控入口。
- `qa_index_job` 采用 `executionEpoch／executionAttemptId` 条件写回，`buildAttempt`、`publicationEpoch` 与 `searchRecoveryEpoch` 继续作为业务代次。已进入 ES 写入的阶段在重投后换执行代次与 build attempt；旧执行者无法激活旧 scope。公共投递、重试和人工补偿见[异步任务与可靠事件](异步任务与可靠事件.md)。
- Elasticsearch 日志不记录正文、问题、完整向量、密码或 Authorization；应用日志仅记录目标键、计数、摘要前缀、状态和请求 ID。

### 依赖故障与降级矩阵

| 依赖 | 受影响能力与用户结果 | 重试与恢复 | 安全约束 |
|---|---|---|---|
| PostgreSQL | 会话历史、问答版本、任务和资料资格不可可靠读写；受保护业务返回 503，不返回伪造空结果 | 数据库恢复后先执行恢复隔离、ledger 对账和迁移校验；按恢复代次从 PG 对账重发有效意图 | 不复用旧任务执行代次或恢复点之前的资格证明 |
| RabbitMQ | 已受理任务保留意图或确认中的消息；材料问答、邮件及投影更新延迟 | 拓扑恢复后补发和重投，节点数据丢失时按 PG 结果和回执对账重建 | 老版本或业务资格失效的消息不能重放生效 |
| Redis | Session 查找、跨实例协调和限额不可用；登录与受保护操作 fail-closed，已有 SSE 在新一轮鉴权失败后停止 | 恢复 Redis 或从权威 Session 状态重建；不自动绕过认证 | #36 的发送前鉴权持续生效，不能用缓存命中替代资格复核 |
| Elasticsearch | 材料型 BM25/kNN 不可用或投影未验证；问答返回可重试 503，不把空候选当成资料不足 | 按查询期限有界重试；节点恢复后逐 scope 校验，必要时从 PG 向量重建 | ES 中的孤立文档不得恢复业务资格 |
| OSS | 原件/配图/附件读取失败；依赖媒体的证据降级并提示缺项，打开原件返回可重试错误；上传/删除/ledger 写入失败时安全关键命令不提交 | 对象读取和签名有界重试；恢复后按对象版本、绑定和 recovery ledger 对账 | 图片字段不得进入日志；ledger 不可用时保持恢复隔离 |
| SMTP | 注册验证、教师邀请和恢复邮件延迟或失败；业务记录保留待发状态 | 后台有界退避重试，超限进入失败/人工处理；恢复后继续未完成投递 | 不把邮件发送成功作为账号资格的唯一事实 |
| Embedding | 新资料向量化等待；查询向量化失败使材料型问答 503，已有索引不能被无查询向量复用 | 按模型配额退避重试；恢复后从待处理切片继续，不生成部分代 | 维度/模型变化继续使用新 generation，不混用旧向量 |
| Rerank | 召回可完成但当前 Web 问答不能进入上下文和生成，终态持久化为可重试失败 | 只有明确可重试且无可见输出时，后台才在原任务、原回答版本内开启新的实际调用；用户手动重试才创建同级回答版本 | 不把召回顺序冒充正式重排结果 |
| LLM | 召回/重排可能完成，生成失败；SSE 发送持久化终态和 failure event，历史保留已接收片段 | 按[模型服务规则](模型服务与异步任务.md)：明确可重试、无已提交可见输出且待提交批次可证明未落盘时，才在原任务/原回答版本内新增实际调用；已有可见输出或供应商受理结果不明时禁止自动重发，用户手动重新生成才创建同级回答版本 | 模型派发前再次鉴权与资格复核；已经出站的调用按冻结输入完成，终态只校验会话及任务写入资格 |

依赖恢复不得一次性自动放开全部流量。先验证活动 generation/scope、PG 恢复隔离、Session 撤销和 OSS/recovery ledger 对账，再按问答、历史、资料打开、材料型 RAG 的顺序恢复。

## 恢复与跨存储一致性

Elasticsearch 备份只用于加速恢复，不能成为版本权威。每次执行器启动、索引恢复、节点替换或回退快照时，在 PostgreSQL 推进单调 `searchRecoveryEpoch`，旧世代的投影验证记录立即失效。

1. 暂停材料型检索和发布。
2. 从 PostgreSQL 读取活动全库代和全部活动发布目标。
3. 逐目标核对 ES manifest、文档数、摘要、generation/epoch、源修订和提取代。
4. 全部匹配才登记新纪元证明并恢复服务。缺失、摘要不符或索引恢复为旧快照时，从 PG 向量快照重建目标；不能先放流量再后台修复。
5. Elasticsearch 中出现但 PG 不认可的 scope 只能进入隔离清理，不能恢复已撤下或旧版资料的检索资格。

### PG 恢复后的删除与撤下证据

仅凭恢复后的 PG 无法证明恢复点之后是否发生过撤下、删除或软删除。因此这些安全关键操作使用 OSS 中独立、仅追加的 `recovery-ledger/v1/` 事实日志，并纳入 OSS 版本化、对象锁和最小权限保护：

1. 撤下资料、删除会话、软删除消息、停用/启用账号等操作在 PG 事务之前，以稳定 `operationId` 和单调序号写入不可变 `PREPARED` 对象，然后以 ETag 条件推进 `registeredHead`。内容包含操作类型、目标 ID、预期 revision/historyRevision、操作时间和前序摘要。`registeredHead` 一旦推进，恢复扫描就必须覆盖到该序号。
2. `registeredHead` 耐久确认后才允许 PostgreSQL 提交业务状态。登记失败则不执行 PG 变更并返回依赖错误。
3. PG 成功提交后追加 `COMMITTED` 对象并推进 `confirmedHead`；PG 明确拒绝或回滚时追加 `ABORTED`。`confirmedHead` 只推进已连续解决的操作，允许落后于 `registeredHead`。每条 `COMMITTED` 还必须记录用于恢复点证明的 `pg_system_identifier`、`pg_timeline_id`、`pg_txid8` 和 `pg_commit_upper_lsn`。创建业务事务时保留其 `txid8`；提交成功且 WAL 耐久后，在同一主节点读取 `pg_current_wal_flush_lsn()` 作为提交上界。该值是覆盖本次提交的 WAL 上界。任一证明字段缺失时仍必须按已提交事实处理安全和业务语义，但标记 `commit_proof_state=UNAVAILABLE`，不得用它推进检查点下界。
4. PG 提交成功但 `COMMITTED` 或 `confirmedHead` 未落盘时，业务状态已经生效，不能向客户端报告“未删除/未撤下”。有响应体的操作返回成功状态并携带 `recoveryConfirmation=PENDING` 与 operationId；保持 204 无响应体的接口使用约定响应头 `X-Recovery-Operation-Id` 和 `X-Recovery-Confirmation: PENDING`。后台以同一 operationId 完成最终记录。若 PG 提交结果本身未知，则返回可恢复的操作状态，不自动重复业务变更。
5. PostgreSQL 备份检查点必须与确定的 `pg_system_identifier`、`pg_timeline_id`、`base_backup_start_lsn`、`recovery_target_lsn` 和备份时间绑定，并记录 `snapshotConfirmedSeq`、`snapshotRegisteredSeq`、两个 head 的 ETag/hash 与检查点证明摘要。检查点另以不可变 manifest 随备份保存，恢复不假设该行一定包含在待恢复 PG 快照中。
6. `snapshotConfirmedSeq` 是当前检查点 `recovery_target_lsn` 下可证明的连续已解决前缀上界，不是检查时读取到的 `confirmedHead`。序号按顺序检查：`ABORTED` 可越过；`COMMITTED` 仅在其证明可验证时越过。有效证明必须同时满足：业务事务与恢复目标具有相同 `pg_system_identifier` 和 `pg_timeline_id`；`pg_commit_upper_lsn <= recovery_target_lsn`；恢复后可按 `pg_txid8` 确认该事务已提交，或以等价的事务级证据证明其业务行位于目标 LSN 内。首个 `PREPARED`、缺失、时间线不匹配、未提交或无法验证的 `COMMITTED` 处立即停止，不能继续到更晚序号。
7. 恢复回放下界固定为 **`snapshotConfirmedSeq + 1`**，上界为恢复时当前 `registeredHead`。不得使用 `snapshotRegisteredSeq + 1`，不得把检查点之后或备份完成后读取到的 `confirmedHead` 回填到 `snapshotConfirmedSeq`，也不得直接使用当前 `confirmedHead + 1`：这些做法都会跳过只存在于 ledger、尚未包含在恢复 PG 点内的操作。
8. 回放严格按 ledger 序号应用状态转换。停用账号后又合法启用的，由后续 `ENABLE` 记录覆盖较早 `DISABLE`；资料撤下后若存在合法的后续新发布版本，则以新 publicationEpoch 为准。序号缺口或无法比较 revision 时保持隔离，禁止用“最后见到一条删除记录”永久压过后续合法状态。

反例必须按以下方式处理：PG 恢复点停在第 101 条软删除提交之前，之后才扫描到第 101 条 `COMMITTED`、`confirmedHead=101`。即使该值当时已经可见，检查点仍只能记录 `snapshotConfirmedSeq=100`，因为第 101 条的 `pg_commit_upper_lsn` 大于 `recovery_target_lsn`。恢复从 101 开始；101 为 `COMMITTED` 时把软删除应用到恢复后的 PG，101 只有 `PREPARED` 时隔离，之后补登 `ABORTED` 才解除。检查点之后读取到的 `confirmedHead` 不能反向推进下界。

恢复准入前必须先确认实际恢复的 PG 已达到目标 system identifier、timeline 和 LSN，再选择与目标匹配且 manifest、head、proof digest 完整的检查点。没有匹配且证明完整的检查点时，回退到同一 system identifier 上较早的可信检查点并幂等重放，不能用当前 `confirmedHead` 缩短扫描范围。随后从选定下界核验到当前 `registeredHead`，不能只到 `confirmedHead`、`snapshotRegisteredSeq` 或最后一条 `COMMITTED`。如果 system identifier 不匹配、head 缺失或落后、对象数/序号/hash 链不一致，或区间内任一 `PREPARED` 未决，则受影响范围保持隔离，直到补登终态或逐对象恢复证据。

### 备份与恢复演练

每次可恢复备份形成同一清单下的 PostgreSQL 基础备份与目标 LSN、Elasticsearch 快照、索引 mapping/设置摘要、ledger head 和上述检查点 manifest。清单至少记录 Java、Spring Boot、Elasticsearch、Java Client 的精确版本，向量维度、similarity、HNSW `m`/`ef_construction`、`num_candidates`、分片与副本配置，以及 PG base backup、目标 LSN、system identifier 和 timeline。

恢复演练在隔离环境执行：先按目标 LSN 恢复 PG 并核对 system identifier/timeline/LSN，再恢复同版本 Elasticsearch 快照，验证 mapping 摘要和集群健康；按检查点证明规则回放 ledger，完成活动 scope/manifest/文档数和摘要对账后才开放只读查询。校验代表性查询的召回集合或预登记结果、生成代与活动指针，确认旧 Session、任务执行代次和 `searchRecoveryEpoch` 验证均失效。记录实际备份与恢复耗时、数据量、索引和快照大小、P95、CPU/内存峰值及所有降级步骤，并据实测确定 RPO 和 RTO。

`experiments/rag-mvp/benchmark/实验记录与结论.md` 中的 256,000 条合成语料结果只证明选型和实现可行性，不替代生产容量验收。正式容量结论必须使用具有代表性的资料、真实切片分布和目标量级，重新记录上述指标。

PostgreSQL 恢复到较早时点也必须生成新的 `recoveryEpoch`，使旧 Session、任务执行代次和检索验证失效。应用将 ES、OSS、recovery ledger 和 PG 交叉对账后再开放材料型问答；先按[公共 MQ 恢复与运维互斥](异步任务与可靠事件.md#故障恢复与运维互斥)隔离旧拓扑并重建有效意图；较新 ES 文档或 OSS 对象不得反向恢复较旧 PG 已撤下的资料。

| 数据 | 权威性与恢复 |
|---|---|
| PostgreSQL 业务表、切片和 `vector` 快照 | 权威；按业务保留策略备份，可 PITR |
| Elasticsearch 索引 | 可重建投影；可按快照加速恢复，但从 PG 校验或重建 |
| OSS 原件与冻结派生图 | 持久对象；按对象绑定和历史访问规则恢复与清理 |
| Redis Session/协调数据 | 临时或可重放；不用于恢复资料资格 |
| 模型调用与问答历史 | 按 PostgreSQL 保留策略恢复，不依赖 ES |

## 部署与安全

首版建议 原生运行单节点 Elasticsearch，数据目录使用持久磁盘。测试起点为 4 vCPU、4 GiB 内存（约 2 GiB heap），不是生产容量承诺；按实际向量规模、段合并峰值、P95 和同机 PG/应用资源竞争调整。

Elasticsearch 仅绑定回环地址或受控内网。应用与 ES 同机时 HTTP 使用回环、启用户认证和最小权限，不分配公网域名，不开放公网 9200/9300，不经 Nginx 暴露。跨主机访问使用 HTTPS，并验证主机身份、私有 CA 和集群 transport 安全。

账号至少区分索引管理、读写和健康检查权限。索引名、应用配置和迁移由单一发布入口管理；启动前完成索引 mapping、模型维度和凭据校验。

## 验证要求

- Bulk 部分失败、逐项错误、refresh 超时未知、PG 激活失败和重复重放不产生半发布或重复文档。
- 新 attempt 激活后再放行旧 Worker 的迟到 Bulk，活动 manifest 和文档不变；全库换代和单资料发布并发时旧执行代次不能覆盖新指针。
- G1 活动、G2 候选、ES 回退到旧快照时，G2 旧验证记录失效；未恢复前不能激活或误召回。
- PG 恢复点早于已提交的撤下、会话删除、消息软删或账号停用时，检查点只能推进到已由 system identifier、timeline、事务 ID 和 WAL 上界证明包含在恢复点内的连续前缀；备份后出现的 `confirmedHead` 不得回填。恢复扫描必须覆盖到当前 `registeredHead`，不能停在 `confirmedHead`；只有 `COMMITTED` 可应用，未决 PREPARED、提交证明不足或 hash 链不完整时不得跳过或错误应用。旧资料和旧历史不能复活，被拒绝或回滚的命令不能变成已删除，停用后合法启用按序号覆盖旧状态。
- 活动目标集合正常、空清单、超大 `terms` cohort、BM25 `search_after`、kNN 分档扩容、一路失败和确实只有少量合格候选分别返回正确结果。
- PG、Redis、ES、OSS、SMTP、Embedding、Rerank 和 LLM 的单依赖失败符合上述矩阵；恢复后不绕过 #36 的发送前鉴权和 #37 的软删/重试语义。
- Web 链路验证 Reranker 确实在召回后执行；离线召回测试明确不调用 Reranker。
- 两个应用实例共享同一检索结果，滚动发布不依赖本地索引或会话粘滞。
- 同机回环 HTTP、公网端口隔离、认证与日志脱敏有可观察证据。

具体测试映射见 [TASK-001 详细设计验证](../../test-cases/TASK-001-详细设计验证.md) 与 [TC-课程与共享资料](../../test-cases/TC-课程与共享资料.md)。
