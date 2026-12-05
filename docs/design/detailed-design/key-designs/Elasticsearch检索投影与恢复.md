# Elasticsearch 检索投影、发布一致性与恢复

D0 草案 0.1.0，2026-12-05。依据 [Issue #33](https://github.com/iy88/se-course-project-2/issues/33)、[ADR-03](../../decisions/adr/ADR-03-Spring-AI自实现RAG.md) 和现有 [问答与历史](问答与历史.md) 契约。本文只定义生产设计；MVP 已验证的 Elasticsearch、`cross_fields`、kNN 和 RRF 行为作为实现参考，不直接成为生产状态协议。

## 决策边界

- PostgreSQL 是资料版本、提取快照、检索资格、发布指针、任务租约和问答历史的唯一事实源。Elasticsearch 是可重建的检索投影，不承担业务资格或活动版本判定。
- Elasticsearch 同索引承载中文 BM25 与 dense vector kNN，应用仍通过 Spring AI 和既有问答编排执行召回、资格复核、重排、图文预算和生成。
- PostgreSQL 的 `qa_index_chunk.embedding` 使用 pgvector 的 `vector` 类型保存文档向量，不建立 HNSW、IVFFlat 或其他 pgvector 向量索引。向量快照用于恢复和重建 Elasticsearch，不参与在线 ANN 查询。
- PostgreSQL 的 embedding generation 记录实际模型 ID 和维度。列使用无固定维度的 `vector`，应用在写入和查询时校验维度；模型或维度变化创建新全库代和新 Elasticsearch 索引，不混用向量。
- Redis 继续承担 Session、跨实例协调和短时通知；OSS 继续保存原件和图文派生对象。二者不保存 Elasticsearch 的权威活动指针。
- 首版部署单个 Elasticsearch 节点，不要求搜索集群。应用实例保持同构多实例，共享 PostgreSQL、Redis、Elasticsearch 和 OSS。

Lucene 本地索引、`IndexWriter`、`SearcherManager`、本地索引卷和 pgvector ANN 查询全部退出运行架构。pgvector 扩展只提供向量类型、维度与距离运算校验，不建立向量索引。

## Elasticsearch 索引模型

版本、Java Client 和 Elasticsearch 必须固定为一组经过联调的官方兼容组合。MVP 已验证 Elasticsearch 9.5.x REST 接入；生产版本以目标 JDK、Spring Boot 和官方 Java Client 的兼容矩阵为准。

每个全库 `embeddingGeneration` 使用独立索引，例如 `rag-chunks-g<generation-key>`。索引映射设置 `dynamic: strict`，首版可使用 1 primary shard、0 replica；副本和分片数按容量验证决定。

| 字段 | 类型或配置 | 用途 |
|---|---|---|
| `document_kind` | `keyword` | `chunk` 或 `manifest`，召回只匹配 `chunk` |
| `chunk_id` | `keyword` | 项目稳定切片 ID |
| `scope_key` | `keyword` | `materialId + publicationEpoch` 的精确检索范围 |
| `material_id` | `keyword` | 资格复核和清理 |
| `material_version_id` | `keyword` | 固定资料版本 |
| `material_file_id` | `keyword` | 固定文件身份 |
| `embedding_generation` | `keyword` | 全库 Embedding 代 |
| `publication_epoch` | `long` | 单资料发布代 |
| `source_revision` | `long` | 发布时的源修订 |
| `title`、`section`、`body` | `text`，CJK analyzer | BM25；字段权重由注册的索引配置确定 |
| `embedding` | `dense_vector`，固定本代维度，cosine | kNN；仅在 Elasticsearch 中建立 ANN 索引 |
| `chunk_count`、`chunk_digest` | `integer`、`keyword` | manifest 的可见性、条数和摘要校验 |

文档 ID 使用确定性摘要：

```text
SHA-256(embeddingGeneration + materialId + publicationEpoch + chunkId)
```

相同发布目标重放时覆盖相同文档，不产生重复。每个发布目标另写一条稳定 manifest 文档，记录有序切片 ID 摘要、条数、提取代和源修订。合法空目标也必须写 manifest，不能以“没有搜索结果”代替成功发布。

## PostgreSQL 向量快照

`qa_index_chunk` 保存完整切片正文、来源定位、`embedding_model`、generation/epoch 目标及 `embedding vector`。该表不建向量索引。发布和恢复流程从这些快照构建 Elasticsearch，模型未变化时无需重新调用 Embedding。

向量仍属于 PostgreSQL 备份与 PITR 范围。快照摘要与 generation 的模型、维度、切片清单共同构成可重建证明。发布事务只有在 PostgreSQL 快照与 Elasticsearch manifest 的条数、摘要和版本目标一致后才推进活动指针。

## 发布协议

代次仍分为全库 `embeddingGeneration` 和单资料 `publicationEpoch`。同一资料的新发布代单调递增，全库换代、资料替换、撤下、修复和空清单沿用既有业务语义。

1. **登记任务。** 资料首次生效、替换或撤下事务登记 `sourceRevision` 和 `qa_index_job`。任务带资料、全库代、发布代、目标版本、提取代、操作和租约。重复业务决定沿用原意图，旧 Worker 或旧租约不能提交。
2. **冻结 PG 快照。** Worker 按 KD-03 的 `readBlocks` 读取已获准版本，生成切片与向量，写入目标 generation/epoch 的 `qa_index_chunk` 和图文关系。写入后计算有序切片摘要、正文摘要和向量摘要；合法空目标写零条证明。
3. **写 ES 目标。** 使用 deterministic document ID 向该 generation 的索引 Bulk manifest 和全部 `chunk`。每批检查 HTTP 成功、`errors=false` 和每个 item 的结果；不能只看顶层响应。
4. **刷新与验证。** 使用 `refresh=wait_for`，超时属于结果未知，按相同 ID 重试后再核验。按 `scope_key` 和 `document_kind` 查询 manifest、文档数、摘要及关键字段；禁止使用一次全局 `_cat/count` 代替目标级核对。
5. **条件激活。** PostgreSQL 事务重新锁定任务，比较当前全库代、资料状态、版本、源修订、提取快照、预期活动发布代和租约，再更新该资料活动指针并登记 ES 投影验证结果。事务内不执行 Elasticsearch I/O。
6. **清理。** 只有新目标激活且无在途读取后才按旧 `scope_key` 清理旧投影。清理失败不恢复旧版业务资格；任务可安全重放。

全库换代使用同一协议准备完整候选代。候选 manifest 必须覆盖当时所有可用资料及合法零目标；期间发生生效、撤下或修复时更新候选清单。只有 PG 活动指针切换成功后，新 generation 才成为查询配置。

Bulk 部分失败、连接中断或超时未知时保留任务租约与诊断。重试依赖确定性文档 ID 和目标摘要；验证成功后才能完成。已写入但 PG 未激活的文档不可检索，由后续精确清理或重建处理。

## 检索与候选一致性

每次提问在 PostgreSQL 一致性快照中取得活动全库代、允许的资料版本及对应 `scope_key`。该集合是本次检索的唯一资格边界，不缓存为长期结果。

查询使用 Elasticsearch `_msearch`：

- BM25 leg 使用 CJK 分词、`cross_fields` 和注册的字段权重，过滤 `document_kind=chunk`、活动 generation 和 `scope_key` 集合。
- kNN leg 使用同一过滤条件、固定本代维度、cosine 和配置化的 `k`、`num_candidates`。
- 两路返回稳定切片 ID，应用按 RRF 融合；常数、候选数和字段权重进入索引/检索配置版本，便于回放和 A/B 对比。

活动目标集合超过 Elasticsearch `terms` 上限时，按稳定哈希拆成互斥 cohort 分别查询并融合，不依赖 TopK 后过滤。返回候选仍需按 PostgreSQL 当前活动指针复核；有效候选不足时继续分页补召回，直到达到目标数、范围耗尽或满足明确的拒绝条件。禁止把失效候选补成虚假成功。

生成向模型发送前、模型完成后再次复核版本与访问资格。撤下事务提交即失去业务资格，不依赖 Elasticsearch refresh 或物理删除。

## Reranker 与图文证据

所有 Web 问答走 `/api/ask`，成功召回后使用配置的百炼 Reranker 对当前候选重排，再按现有前四条证据预算组装文本和图片。Reranker 模型变更只影响新请求，不重建 Elasticsearch 或 PG 向量。

离线 `/api/recall` 和召回基准直接返回混合召回候选，不调用 Reranker。该差异必须在测试和报告中保持明确，不能把无重排的 Hit@k 与 Web 最终回答质量混为一谈。

图片关系保留在 PostgreSQL 冻结提取快照中。Elasticsearch 只携带定位必要字段，不保存图片字节或长期 URL。重排后选图仍复核当前版本、权限、活动发布代和媒体预算。

## 多实例、故障与降级

- 同一 backend-app JAR 可运行多个同构实例，任意实例可处理 HTTP 与 SSE。共享 PG、Redis、ES 和 OSS，不要求会话粘滞或本地索引。
- PostgreSQL、Redis、Elasticsearch 和 OSS 都是生产运行依赖。材料型问答在 Elasticsearch 不可用、投影未验证或资格快照不可取得时返回依赖不可用；不得把空结果当作“资料不足”。
- 非检索功能不被 Elasticsearch 健康状态无条件拖垮。应用 liveness 只检查进程，readiness 区分通用接入能力和材料型 RAG 能力；发布后验证分别探测 PG、Redis、ES、OSS 和模型 API。
- 后台索引 Worker 使用既有租约与执行代次。实例重启后重领未完成任务；旧 Worker 不能推进终态。启动迁移只有一个受控入口。
- Elasticsearch 日志不记录正文、问题、完整向量、密码或 Authorization；应用日志仅记录目标键、计数、摘要前缀、状态和请求 ID。

## 恢复与跨存储一致性

Elasticsearch 备份只用于加速恢复，不能成为版本权威。每次执行器启动、索引恢复、节点替换或回退快照时，在 PostgreSQL 推进单调 `searchRecoveryEpoch`，旧世代的投影验证记录立即失效。

1. 暂停材料型检索和发布。
2. 从 PostgreSQL 读取活动全库代和全部活动发布目标。
3. 逐目标核对 ES manifest、文档数、摘要、generation/epoch、源修订和提取代。
4. 全部匹配才登记新纪元证明并恢复服务。缺失、摘要不符或索引恢复为旧快照时，从 PG 向量快照重建目标；不能先放流量再后台修复。
5. Elasticsearch 中出现但 PG 不认可的 scope 只能进入隔离清理，不能恢复已撤下或旧版资料的检索资格。

PostgreSQL 恢复到较早时点也必须生成新的 `recoveryEpoch`，使旧 Session、任务租约和检索验证失效。应用将 ES、OSS 和 PG 交叉对账后再开放材料型问答；较新 ES 文档或 OSS 对象不得反向恢复较旧 PG 已撤下的资料。恢复隔离期和人工补偿规则在恢复演练中确认，不承诺未经测试的 RPO/RTO。

| 数据 | 权威性与恢复 |
|---|---|
| PostgreSQL 业务表、切片和 `vector` 快照 | 权威；按业务保留策略备份，可 PITR |
| Elasticsearch 索引 | 可重建投影；可按快照加速恢复，但从 PG 校验或重建 |
| OSS 原件与冻结派生图 | 持久对象；按对象绑定和历史访问规则恢复与清理 |
| Redis Session/协调数据 | 临时或可重放；不用于恢复资料资格 |
| 模型调用与问答历史 | 按 PostgreSQL 保留策略恢复，不依赖 ES |

## 部署与安全

首版建议 Docker Compose 单节点 Elasticsearch，数据目录使用持久卷。测试起点为 4 vCPU、4 GiB 内存（约 2 GiB heap），不是生产容量承诺；按实际向量规模、段合并峰值、P95 和同机 PG/应用资源竞争调整。

Elasticsearch 仅绑定回环地址或受控容器内网。应用与 ES 同机时 HTTP 使用回环、启用户认证和最小权限，不分配公网域名，不开放公网 9200/9300，不经 Nginx 暴露。跨主机或不可信网络必须重新评估 TLS、私有 CA 和集群 transport 安全，不能沿用同机明文决定。

账号至少区分索引管理、读写和健康检查权限。索引名、应用配置和迁移由单一发布入口管理；启动前完成索引 mapping、模型维度和凭据校验。

## 验证要求

- Bulk 部分失败、逐项错误、refresh 超时未知、PG 激活失败和重复重放不产生半发布或重复文档。
- 全库换代与单资料发布并发时，旧 Worker、旧租约和迟到目标不能覆盖新指针。
- G1 活动、G2 候选、ES 回退到旧快照时，G2 旧验证记录失效；未恢复前不能激活或误召回。
- PG 恢复旧快照后，ES/OSS 较新文档与较旧资格隔离，撤下资料不能复活。
- 活动目标集合正常、空清单、超大 `terms` cohort、有效候选不足和 ES 超时具有明确结果。
- Web 链路验证 Reranker 确实在召回后执行；离线召回测试明确不调用 Reranker。
- 两个应用实例共享同一检索结果，滚动发布不依赖本地索引或会话粘滞。
- 同机回环 HTTP、公网端口隔离、认证与日志脱敏有可观察证据。

具体测试映射见 [TASK-001 详细设计验证](../../test-cases/TASK-001-详细设计验证.md) 与 [TC-课程与共享资料](../../test-cases/TC-课程与共享资料.md)。
