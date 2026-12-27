# Elasticsearch 检索投影、发布一致性与恢复

依据 [Issue #33](https://github.com/iy88/se-course-project-2/issues/33)、[Issue #32](https://github.com/iy88/se-course-project-2/issues/32)、[ADR-03](../../decisions/adr/ADR-03-应用内RAG编排与模型服务适配.md) 和现有 [问答与历史](问答与历史.md) 契约。本文只定义生产设计；MVP 已验证的 Elasticsearch、`cross_fields`、kNN 和 RRF 行为作为实现参考，不直接成为生产状态协议。

## 决策边界

- PostgreSQL 是资料版本、提取快照、检索资格、发布指针、任务执行代次和问答历史的唯一事实源。Elasticsearch 是可重建的检索投影，不承担业务资格或活动版本判定。
- Elasticsearch 同索引承载中文 BM25 与 dense vector kNN，问答、检索和模型模块协作完成召回、资格复核、重排、图文预算和生成。
- PostgreSQL 的 `search_vector_snapshot.embedding` 使用 pgvector 的 `vector` 类型保存文档向量。快照用于恢复和重建 Elasticsearch。[语义网络及推荐](学习推荐与知识网络.md)通过冻结来源端口复用课程同代向量。网络在 Worker 内以 EJML 分块计算，超预算时分批加载向量，个人推荐使用 pgvector 精确距离。
- PostgreSQL 的 embedding generation 记录实际模型 ID 和维度。列使用无固定维度的 `vector`，应用在写入和查询时校验维度；模型或维度变化创建新全库代和新 Elasticsearch 索引，不混用向量。
- Redis 继续承担 Session、跨实例协调和短时通知；OSS 继续保存原件和图文派生对象。二者不保存 Elasticsearch 的权威活动指针。
- 首版部署单个 Elasticsearch 节点，不要求搜索集群。应用实例保持同构多实例，共享 PostgreSQL、RabbitMQ、Redis、Elasticsearch 和 OSS。

Lucene 本地索引、`IndexWriter`、`SearcherManager`、本地索引卷和 pgvector ANN 查询全部退出运行架构。pgvector 扩展只提供向量类型、维度与距离运算校验，不建立向量索引。

## Elasticsearch 索引模型

当前可复现基线为 Java 27、Spring Boot 4.1.2、Elasticsearch 9.5.7 和官方 `co.elastic.clients:elasticsearch-rest5-client:9.5.0`，依赖与启动方式见 [Elasticsearch MVP 实验台](../../../../experiments/rag-mvp-elasticsearch/README.md)。这组版本已在 MVP 中跑通索引创建、Bulk、BM25 与 kNN。升级任一组件前必须重新验证官方兼容矩阵、mapping、客户端 API 和恢复流程，不能只按主版本号替换依赖。

每个全库 `embeddingGeneration` 使用独立索引，名称为 `ELASTICSEARCH_INDEX_PREFIX + embeddingGeneration`，例如部署前缀 `rag-chunks-gdev-` 与代次键 `g<generation-key>` 组成 `rag-chunks-gdev-g<generation-key>`。索引映射设置 `dynamic: strict`，首版可使用 1 primary shard、0 replica。

空库还没有可加行锁的代次。多个 Worker 首次[登记向量代次](../../../../backend/search/src/main/java/io/github/iy88/project2/search/index/IndexGenerationStore.java)时，在写入前取得 `search_embedding_generation` 的 `SHARE ROW EXCLUSIVE` 表锁。登记后重新读取活动代次，仅在仍无活动代次时激活当前配置。并发登记的不同代次保持待切换状态。部署目标登记和修复也先取得同一把锁，锁随事务结束释放，事务内不访问 Elasticsearch。已生效的配置只读活动代次并核对索引前缀。

| 字段 | 类型或配置 | 用途 |
|---|---|---|
| `document_kind` | `keyword` | `COURSE_METADATA`、`COURSE_OUTLINE`、`SECTION_BODY`、`MATERIAL` 或 `manifest`；召回按查询场景限定文档种类 |
| `chunk_id`, `scope_key`, `build_attempt` | `keyword` | 稳定切片标识、精确投影范围及构建标识 |
| `model_generation`, `subject_id`, `candidate_id` | `keyword` | 模型代、课程或资料主体及候选 |
| `course_id`, `content_id`, `chapter_id`, `section_id` | `keyword` | 课程内容定位 |
| `material_id`, `material_version_id`, `file_id` | `keyword` | 资料、版本及原件定位 |
| `source_kind`, `source_locator` | `keyword` | 证据来源类型及定位 |
| `publication_epoch` | `long` | 对象发布代 |
| `title`、`section`、`body` | `text`，CJK analyzer | BM25 |
| `embedding` | `dense_vector`，本代维度，cosine | Elasticsearch HNSW kNN |
| `chunk_count`, `chunk_digest`, `document_digest` | `integer`、`keyword`、`keyword` | manifest 数量和投影摘要核对 |

生产索引设置 1 primary shard、0 replica，HNSW 使用 `m=16`、`ef_construction=100`。运行时召回数与候选窗口由具体调用配置。文档 ID 由精确索引 scope 和稳定切片 ID 确定；每个 scope 另有一个标识同范围的 manifest。合法空目标也写零条 manifest，读取时核对范围、条数和摘要。

## PostgreSQL 向量快照

`search_vector_snapshot` 按对象类型、主体、候选、发布代、模型代及切片键唯一保存向量、标题、文本、来源定位及投影文档，记录输入摘要、模型 ID 和维度。PostgreSQL 校验实际维度；快照包含在 PG 备份和恢复范围内。同模型代可从完整冻结快照恢复 ES 投影，模型换代才重新构建目标向量。语义计算通过共享只读端口消费课程向量。

## 发布协议

课程和资料各自决定对象的候选、发布修订及业务指针。Search 使用 `search_index_attempt` 记录候选与尝试、输入摘要、模型代、预期与实际文档数、核验摘要和失败/重试信息。`search_active_scope` 登记核验过的活动投影范围，`search_scope_retirement` 和 `search_index_cleanup` 登记按精确范围清理的意图。业务可见性以领域当前指针为准。

1. 课程送审时冻结候选，联合审核同时冻结随附资料版本。仅练习更新沿用上线版的其他内容和绑定。批准时复核冻结输入，登记发布任务、索引意图和公共 Outbox。详见 [KD-01](KD-01-课程组织审核与上线.md#锁顺序与事务边界)。
2. Worker 收到信号后领取仍有效的尝试，从领域端口取得冻结输入。分批生成切片并复用匹配的 PG 向量，缺失向量按配置调用 Embedding，检查输入摘要与维度后保存。
3. 生成精确 scope 后通过 Elasticsearch Bulk 写切片和 manifest。请求使用 `refresh=wait_for`，逐 item 核查状态，随后核对指定 scope 的 manifest、文档数与文档摘要。部分失败、未知写入结果、缺清单及验证不一致均不发成功回执。
4. 落库时复核当前尝试、执行归属和候选资格。课程或资料收到验证结果后，在业务事务中复核候选发布代并切换当前指针；联合发布等待双方最新证明，在同一个提交中激活。失败或迟到的候选留在不可见状态，依赖恢复后由有效重试或代次核对续作。
5. 撤下、替换和退休即时更新业务资格，再按精确 scope 异步清理。旧执行者已发出的 Bulk 若迟到完成，只能写自己的 scope。清理失败经有界重试修复，旧投影仍无读取资格。
6. 全库换代构建独立目标索引，逐范围核验与探测可查询性，复核 PostgreSQL 发布集合后切换模型代和索引名；索引版本变化使课程排名缓存重建。恢复同模型快照时先校验还原结果，缺少的投影由 PG 快照重建。

## 检索与候选一致性

材料型问答先从 PostgreSQL 取得活动向量代和符合上下文的资料版本与精确索引 scope。绑定是否仍有效由课程和资料模块核对；已上线范围的变化在领域事务提交时生效。无合格范围时返回空召回通道。

BM25 和 kNN 分别请求 Elasticsearch `_search`，禁止部分分片结果。两路均过滤 `MATERIAL`、活动模型代和 scope；BM25 使用 CJK 分词、`cross_fields`、`title^2,section,body`，kNN 使用同代查询向量和 cosine。单路窗口为 `max(limit × 4, 20)`，kNN 候选池为 `max(窗口 × 2, 40)`。ES 返回切片身份与得分，搜索服务依据同一 scope 从 PG 冻结快照读证据正文、定位和媒体关系，每路按稳定证据身份去重后保留请求数。scope 错配、快照缺失和分片异常均按依赖错误处理。正式问答在自己的证据流水线融合通道、重排并复核选中材料。对课程搜索的按窗口补候选及按课程融合见[课程与关联资料混合检索](课程与关联资料混合检索.md)。

最终向模型发证据前按当前版本和资格复核。撤下事务提交即失去业务资格，无需等待 Elasticsearch refresh 或物理删除。

## Reranker 与图文证据

正式 Web 问答通过 `POST /api/v1/qa/sessions/{sessionId}/generations` 登记生成，通过 `GET /api/v1/qa/sessions/{sessionId}/events` 读取会话 SSE。在可用候选非空时调用配置的 Reranker；生成模块按配置、媒体限制和上下文预算选取证据并组装文本和图片。Reranker 模型变更只影响新请求，无需重建 Elasticsearch 或 PG 向量。

召回基准直接读取混合召回候选，通过 Hit@k 等指标衡量；实验台的 `/api/recall` 和 `/api/ask` 仅供实验。正式 Web 问答分别验证依赖故障、材料资格、重排、图文注入及最终回答。

图片关系保留在 PostgreSQL 冻结提取快照中。Elasticsearch 只携带定位必要字段，不保存图片字节或长期 URL。重排后选图仍复核当前版本、权限、活动发布代和媒体预算。

## 多实例、故障与降级

- 同一 backend-app JAR 可运行多个同构实例，任意实例可处理 HTTP 与 SSE。共享 PG、RabbitMQ、Redis、ES 和 OSS，不要求会话粘滞或本地索引。
- PostgreSQL、RabbitMQ、Redis、Elasticsearch 和 OSS 都是生产运行依赖。材料型问答在 Elasticsearch 不可用、投影未验证或资格快照不可取得时返回依赖不可用；不得把空结果当作“资料不足”。
- Elasticsearch 不参与 `/readyz` 的直接检查。该探针报告实例整体就绪状态，检查项见[进程准入与消息拓扑](../interfaces/公共运行时.md#进程准入与消息拓扑)。发布后分别核对 PostgreSQL、RabbitMQ、Redis、Elasticsearch、OSS 与模型 API，并验证基础访问、异步投递及基于资料的检索问答。
- 共享 MQ 触发索引阶段；channel 关闭后重投未确认阶段，旧执行代次不能推进终态。启动迁移只有一个受控入口。
- 索引尝试按恢复代次、领取归属、发布代、索引 scope 和候选资格核对后写回。独立 scope 隔离可能迟到的 Elasticsearch 写入。公共投递、重试和人工补偿见[异步任务与可靠事件](异步任务与可靠事件.md)。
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

Elasticsearch 备份用于加速恢复。执行器启动、恢复或节点替换时对照 PostgreSQL 的活动模型代、投影范围及当前恢复闸门检查。需要重建时以恢复代次限制候选写入和激活，旧运行代的任务不能提交恢复结果。

1. 暂停材料型检索和发布。
2. 从 PostgreSQL 读取活动全库代和全部活动发布目标。
3. 逐目标核对 ES manifest、文档数、摘要、generation/epoch、源修订和提取代。
4. 全部匹配才登记新纪元证明并恢复服务。缺失、摘要不符或索引恢复为旧快照时，从 PG 向量快照重建目标；不能先放流量再后台修复。
5. Elasticsearch 中出现但 PG 不认可的 scope 只能进入隔离清理，不能恢复已撤下或旧版资料的检索资格。

### PG 恢复后的删除与撤下证据

会话删除、用户消息软删、资料撤下和账号停启通过同步事件登记到 `OSS_PREFIX/recovery-ledger/v1/`。对象存储使用资料桶，运行账号需要在该前缀列举、读取和创建对象的权限。部署时应确保该前缀具有独立的留存策略和防覆盖保护。

1. `RecoveryJournal` 在写事务内取得 PostgreSQL 事务级咨询锁，读取当前事务号、实例标识、时间线和 WAL 位置。`registered/` 保存操作与前序摘要，`heads/` 保存对应登记摘要，两者均以倒序序号命名，按键排序的首项给出登记上界。写入采用禁止覆盖的条件请求。登记失败时业务事务回滚。
2. PG 在同一事务写入回执。事务结束后，`resolved/` 按序号记录提交或回滚。提交证明包含登记摘要与提交后读取的 WAL 刷盘上界。提交结果未知时保留未决登记。问答删除通过响应头或快照字段报告确认状态，确认延迟时仍返回业务成功。调度器从已提交的回执补写终态。
3. 内部服务 `RecoveryRestore.checkpoint` 接收实例标识、时间线、备份起点和目标 LSN。扫描从第一条登记开始。回滚记录可跨过，提交记录需匹配回执中的事务号和摘要，且提交上界与备份同源、同时间线、早于或等于目标 LSN。连续满足条件的序号构成 `snapshotConfirmedSeq`，清单将它和登记上界分别保存为 `confirmed` 和 `registered`。备份方保存方法返回的清单摘要。
4. 恢复期间保持业务入口隔离，异步运行门置为 `FENCED`。`RecoveryRestore.replay` 以备份方保存的摘要读取清单，校验实例、时间线、目标位置、登记头、序号链和已证明前缀，从 `confirmed + 1` 按序应用至当前登记上界。已存在的相同回执可重复核对。未决登记、对象读取失败、摘要冲突、无法比较的修订号或回放中上界变化都会中止事务。恢复服务保留隔离状态，业务放行另行核验。
5. 已提交但证明不足的记录参与回放。资料按版本和发布修订号核对，账号按修订号依次停用、启用。第 101 条删除提交晚于备份目标时，即使终态已经可见，已证明前缀也停在 100，回放仍从 101 开始。

[本地回放和检查点测试](../../test-cases/reports/九项本地定向复验.md)记录 PostgreSQL 克隆库、对象存储替身和领域状态的验证结果。

### 备份与恢复条件

每次可恢复备份形成同一清单下的 PostgreSQL 基础备份与目标 LSN、Elasticsearch 快照、索引 mapping/设置摘要、ledger head 和上述检查点 manifest。清单至少记录 Java、Spring Boot、Elasticsearch、Java Client 的精确版本，向量维度、similarity、HNSW `m`/`ef_construction`、`num_candidates`、分片与副本配置，以及 PG base backup、目标 LSN、system identifier 和 timeline。

恢复时核对 PostgreSQL 实例、时间线、目标 LSN 与 Elasticsearch 快照的版本和映射摘要。系统按检查点回放变更，完成活动索引代次、文档数和摘要对账后开放查询。

[混合召回实验](../../../../experiments/rag-mvp/benchmark/实验记录与结论.md)使用 256,000 条合成语料比较检索方案。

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
- 多个 API 实例共享同一检索投影。维护窗口内切换应用版本无需复制本地索引，也不依赖会话粘滞。
- 同机回环 HTTP、公网端口隔离、认证与日志脱敏有可观察证据。

具体测试映射见 [TASK-001 详细设计验证](../../test-cases/TASK-001-详细设计验证.md) 与 [TC-课程与共享资料](../../test-cases/TC-课程与共享资料.md)。
