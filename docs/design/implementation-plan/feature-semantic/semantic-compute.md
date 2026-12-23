<!--
Version: 0.1.2
Version-Datetime: 2026-12-23T19:52:00+08:00
-->

# 统一语义计算与异步投影

## 1. 架构及选型

课程发布、撤下、活动 Embedding 代次和真实学习访问为事实；语义领域为可重建投影。API 只读已发布的推荐和邻接关系，允许对结果做当前资格过滤、固定顺序截取、关系组装；禁止请求链路内 Embedding、聚合、EMA、Cosine、kNN、推荐评分、补算、构图或投递“点击即算”任务。

```mermaid
flowchart TD
  C[课程发布与活动向量变化] --> O[现有事务 Outbox]
  L[学习确认事实] --> O
  O --> M[RabbitMQ]
  M --> D[持久 Dirty State 与到期意图]
  D --> W[现有 Worker 有界批处理]
  S[PG search vector snapshot] --> W
  W --> V[PG 聚合向量与用户 EMA]
  V --> Q[pgvector 精确 Cosine 近邻]
  Q <--> R[Redis 临时 Query Cache]
  Q --> G[PG 语义邻接投影]
  Q --> P[PG 推荐榜单投影]
  G --> A[只读 API 与资格核验]
  P --> A
  A --> F[Dashboard 与 Cytoscape.js]
```

| 组件 | 职责 |
| --- | --- |
| PostgreSQL + pgvector | 持久原始/聚合/兴趣向量、精确余弦查询、结果及任务水位 |
| Elasticsearch | 继续现有 BM25/kNN 切片检索与 RAG；不额外写一套语义索引 |
| Redis | 有 TTL/容量预算的临时查询缓存，故障只损失复用效率 |
| RabbitMQ + Spring AMQP + PG Outbox | 事件登记、合并后到期派发、可靠重试/恢复 |
| Spring Data JPA | 常规持久化；AVG、l2_normalize、<=>、LATERAL 与批量排名使用参数绑定原生 SQL，按 ADR-08 说明和实测 |
| React/TS + TanStack Query/Router + Cytoscape.js | 现有页面接入；Cytoscape 内置 CoSE、compound nodes、图交互，按路由懒加载 |

参考：[pgvector](https://github.com/pgvector/pgvector) 支持精确 kNN、AVG、l2_normalize 和 cosine distance；[Cytoscape.js](https://js.cytoscape.org/) 支持复合节点和 CoSE；[Redis 内存策略](https://redis.io/docs/latest/develop/reference/eviction/)；不引入新服务、图数据库、Quartz、Spark 或自研图布局。依赖版本在封板时按现有 lockfile、目标 PG 扩展和许可证验证并固定。

## 2. 向量定义与复用

输入只取当前成功上线、活动 search scope、当前模型代次的 COURSE 向量快照。对每节取 SECTION_BODY 切片，按 locator.sectionId 分组，OUTLINE 仅作为无正文切片时的已有向量回退。没有可用非零有限向量则节点仍可作为结构节点但不参与相似度计算。资料及问答、个人输入不纳入课程向量，防止重复绑定、泄露、污染。零向量/非有限数/维度错误排除并登记，禁止使用随机或虚假向量。

每次 VECTOR_PROJECT 首次读取通过 [冻结来源契约](contracts.md#11-冻结向量来源) 固定 contentId、publicationEpoch、modelGeneration、精确 manifestId/digest/count，先持久化再分页。跨页、重试、Worker 重启只能继续同一 manifest；同一来源暂不可读时按本批次剩余次数与总期限重试，耗尽后停止派发并等待有效事件或恢复重扫。确认来源换代后丢弃整轮候选与部分聚合 checkpoint，从新活动版本重新登记任务，不可混入新版页。最终发布前核对完整性与当前资格。

- 节 s = normalize(avg(normalize(v_i)))。
- 章仅为分组和聚合中间量，不另建语义节点；章向量由有效节向量等权聚合，课程 c = normalize(avg(有效章向量))。空课程可使用既有课程公开摘要向量（若实际存在且同代）；否则暂不推荐、不构造语义边。
- 固定算法版本、输入类型（DOCUMENT）、模型 ID、模型代次、维度及预处理规则。相似度以同代 DOCUMENT 向量之间比较；不混用 QUERY 向量。模型对 DOCUMENT-DOCUMENT 的聚类能力须在真实语料验证；失败不通过质量准入，不临时调用 LLM。
- 原始 Embedding 的复用身份包含实际模型、代次、维度、输入类型、有效输入字节的 SHA-256 及请求参数；仅通过 search 提供的已验证持久快照/只读端口消费。不因业务投影缺失重新调用供应商，不从不相容的历史代次借用。保留现有快照与索引重建语义；跨版本/跨对象是否已有字节级复用由 search 自身契约负责，本功能不另建供应商缓存或改变 QA/搜索。可新增只读按指纹查询能力，但不允许访问他域私表。
- 聚合身份：nodeType + algorithmVersion + modelGeneration + 规范化、有序源向量指纹及分组结构摘要。源向量指纹用确定性 IEEE float32 字节表示和维度计算，规范化规则/参数纳入算法版本。相同语义输入跨课程版本复用计算产物，当前内容/课程 ID 映射和权限仍各自独立。
- PG 存可重复读取的聚合结果和源摘要，必要时在构建中用批量 AVG/归一化。未变节直接关联既有向量；只重新聚合变更节和受影响章/课程，不保存两份切片 Embedding。

## 3. 推荐：后台 EMA + 课程近邻

学习事实使用已提交的本人节访问确认，不使用预加载、课程首页、资料访问、问答或管理操作。所有有学生能力的登录角色均可在本人学习空间获得推荐，与学生统计计数资格分离。原事实保持不变。用稳定 visitId 去重；同账号、同节、固定 UTC 30 分钟桶保留首条有效访问（按 occurredAt、visitId 稳定排序），最近 100 条有效信号，按时间升序回放，忽略当前不可访问、已删除或无有效同代向量的节；读取有界分页的学习事实，不将历史访问视为掌握。使用当前节版本向量重解释历史访问，明确不保存旧私有文本。

u_1 = s_1；u_t = (1-alpha) u_(t-1) + alpha s_t，alpha 初值 0.2。存未反复归一化的 EMA，查询用归一化结果；零模/无有效信号为冷启动。每个合并批次只回放一次有界窗口，消除重投、迟到、窗口滑动和代次换版导致的顺序差异；后续仅当可证明输入窗口完全等价时才使用增量 EMA。保留输入指纹、profileRevision、使用的 corpusRevision。课程/源节更新与模型换代均可触发重放，不直接把旧模型兴趣向量相加。

基于归一化 EMA 对活动课程聚合向量做精确 cosine kNN；过滤本人已访问课程与无资格候选，再按相似度降序、courseId 升序选 Top-20（Dashboard 4）。推荐原因：从本轮有效近期节中选择与候选课程相似度最高者，平分用最近时间及 ID；后台计算并持久化真实 reasonCourseId、reasonSectionId、reasonContentId。不调用生成模型，不展示匹配百分比。后台结果可能重复于发现课程，不改变发现排序。API 仅在已计算 Top-20 里按固定顺序复核、补位，不足实际返回，不临时 kNN。

初期无有效信号隐藏推荐；有旧榜单且仍有效时可读旧榜。用户全部学习信号失效/账户删除时必须失效投影。课程集合变化合并为一个 corpus dirty revision 后，以持久游标按 accountId 分页后台刷新已有用户画像及尚有合格学习事实的用户；不为每次课程发布同步遍历用户，不要求登录触发；个人近期访问产生的刷新可优先调度，但全局账号扫描仍保持稳定 accountId 顺序与独立公平配额，保证非活跃账号不会饿死。按 [账号发现契约](contracts.md#12-全局推荐账号发现) 使用 statistics 的独立账号发现 Port 与 semantic 本域画像扫描，各自冻结上界、保存 keyset 游标；两路按 (generation, corpusRevision, accountId) 去重，每页登记与游标推进同事务，重启续接。扫描期间新进入或恢复资格账号由独立访问/资格事件登记当前语料版本，扫描后语料再变更由下一全局窗口补齐，不要求重新登录。个人任务与全局刷新按账号合并 desiredCorpusRevision；全局分页完成不等于个人榜单全部完成。

## 4. 跨课程语义网络

节点为 Course(courseId) 与 Section(courseId,sectionId)；所属章用于展示分组。语义边无向、非因果、非先修；Course-Section 归属来自实时可见 TOC，单独的结构边不带相似度。

| 近邻族 | 源 | 目标范围（排除自身） | 初始 K |
| --- | --- | --- | ---: |
| COURSE | Course | 全部其他已发布课程 | 10 |
| SECTION_LOCAL | Section | 当前课程内其他节 | 5 |
| SECTION_CROSS | Section | 其他课程的节 | 5 |

w(a,b)=1-(a <=> b)。各族独立 Top-K，排序 similarity DESC、稳定节点 ID ASC，保留 score >= 0.65 的邻居；阈值待语料校准。课程内大量近邻不会挤出跨课程邻居。PG 持久化有向 ranked 邻接；展示时 union 两方向为无向边，固定端点顺序去重，返回同一分数和边类型。无向边可能超过 K 度，不能假称每节点最多 K 条边。孤立节点保留，不能伪造边。节点名/归属从当前业务 Port 获取，不重复存正文。

初次构图和模型换代在后台构建完整代次。采用 pgvector 精确距离（无 ANN），有界批量 SQL/Worker 并发，按课程集合、同课程节、全站跨课节分别查询；不持久化 N² 矩阵。对称距离可在批量 SQL 中一次处理规范端点对、同时服务两个方向；不要求每一对都远程查 Redis。

增量精确更新：冻结新旧向量集合，按稳定节点身份比较 vectorDigest、资格与归属。变更/新增节点重新计算其三类适用近邻；删除节点、旧邻接包含变更节点的源节点重新计算。对未变源与新增/修改候选批量比较距离：若新候选可超越原第 K 名（含稳定 ID 平分规则），或原不足 K 且满足阈值，则将该源纳入刷新；必要时重新取完整 Top-K 补位。仅反查旧边是不完整的。跨课程移动按旧/新范围分别删除和新增。以全量精确计算为 oracle 验证增量结果；首版允许在规模小或变更占比过高时在后台批量完整重建，优先正确性。无候选变化的近邻族可以复用已完成邻接；不要因全局版本号推进就盲目重查所有 local 查询。

复杂度：全量课程对 O(C²d)、全量跨节对最坏 O(S²d)，增量变更 m 个节时比较 O(mSd) 并加受影响源完整 top-K 重查；持久邻接 O(C Kc + S(Kl+Kg))，向量 O((C+S+U)d)。例 100 门×50 节 = 5000 节，1024 维 float32 原始聚合向量约 19.9 MiB（不含用户、行/索引），有向节邻接最多 50,000 条，课程最多 1000 条；全量节对约 1249.75 万，不是免费的操作。限制 PG 并发、批次、statement_timeout，测量业务读写争用；超过预算时分批完成，禁止移到 API。ANN/HNSW 仅在压测证明必要后另议（过滤、代次、召回误差验证）。

## 5. 查询复用与 Redis

持久层：search 原始向量、semantic 聚合向量、用户 EMA、最终有向邻接/榜单、任务水位均为 PG 可恢复数据。Redis 仅缓存后台可丢弃的中间 kNN 查询结果，非事实源；不持久化全相似度矩阵，不为每个向量对建立 Redis key。相似度通过批量 SQL 及邻接结果复用；只有 profiling 证明有效才增加规范端点对的有界短 TTL cache。

Query 指后台向量近邻检索，不是用户搜索词或 LLM rewrite。Key = SHA-256(canonical schema version, modelGeneration, sourceVectorDigest, targetScopeType + scopeId, frozenCandidateRevision, candidateFilterFingerprint, metric, K, threshold, exact/ANN params, algorithmVersion)。目标范围精确区分 COURSE、SECTION_LOCAL(courseId)、SECTION_CROSS(courseId)、USER_COURSE(过滤集合摘要)。仅同输入/候选/排序语义可复用；可从同条件更大 K 的完整结果截取较小 K；新候选版本失效，不能把旧缓存冒充新榜单。缓存值只含受限 ID、rank、score、targetVectorDigest；用户查询加账号隔离且不存原始向量、文本、个人历史。

使用现有 Redis 客户端和序列化、版本化 key namespace；TTL 初值 3600s，不滑动续命；每值最多 64 条/32KiB，专属预算初值 10,000 keys/64MiB，写入必须原子准入、过期登记清理，预算耗尽直接跳过写；不修改全局 maxmemory/淘汰策略或清理其他模块 key。预算具体落地可用现有原子 Lua/有界索引与 TTL，不依赖 KEYS/全库扫。Redis 不可用/OOM/反序列化失败视为 miss，Worker 直接精确计算并持久发布；API 不读缓存缺失来触发计算。相同执行任务由 PG 单一领取/执行 fencing 合并，跨实例相同 query 允许偶发重复纯计算，不能把 Redis 锁当正确性前提。保留 cache hit/miss、跳过写及 query 数量指标。

## 6. 后台合并、节流与运行恢复

Worker 首次启动、重新启动或进入新恢复代次时，闸门开放后立即登记全量核对。核对产生的课程向量、图谱、全局账号扫描和个人推荐任务在依赖就绪后立即派发。启动时已批准但仍在等待索引的首发课程，在正式发布后立即加入计算。每页仍经过持久队列、并发限制、源版本核对和故障退避。立即派发不保证所有结果在服务就绪时已经可读。

下表的等待时间适用于日常变更。消费业务提交事件只在短事务更新 dirty 水位并登记一个到期 Outbox；不调用向量运算。按 scopeKey 合并，使用数据库时钟。固定首次变脏时间 f、最近变化 l、静默窗口 w、硬期限 h，due=min(l+w,f+h)。后续事件更新 l、revision，允许重设更晚 due，但不得超过硬期限。已有延迟投递可在到达时核对新 due 并仅重新登记唯一下一唤醒；旧 dispatch/token 到达无效果，禁止每个事件派发一个执行任务。连续更新无法无限延迟。执行期间新事件登记独立 pendingBatchId 与 pendingFrom/ToRevision、first/last/hardDue，活动批次的捕获范围、截止及 checkpoint 不改变。完成、失败或废弃时只收口活动批次，并按保留的 pending 时间登记下一 Outbox；已到期立即派发，不重新起算最大等待。

| 任务 | 合并范围 | 静默窗口 / 最大等候（初值） |
| --- | --- | --- |
| VECTOR_PROJECT | courseId | 2 / 10 min |
| NETWORK_REFRESH | modelGeneration + corpus family | 10 / 30 min |
| PERSONAL_REFRESH | accountId | 5 / 15 min |
| CORPUS_RECOMMEND_REFRESH | modelGeneration | 15 / 60 min |

窗口是正常情况下最迟开始派发的目标，非故障下完成 SLA；依赖未就绪/队列拥塞/退避另计并观测。先完成课程聚合向量的可用代次再派生 graph/recommend dirty，不在业务发布链路等待。初次部署和模型切换按后台全量任务有界分页；无定期轮询常规任务，不引入定时服务。现有 Outbox available_at 到期唤醒，采用 RabbitMQ 手动 ACK、稳定任务 ID、重复投递回执、模块专用执行适配；现有低频对账仅恢复遗漏/异常，不作为正常计算触发。当前 API/Worker/Scheduler 角色按既有部署装配，不以 #111 为依赖。

语义任务各分片共享 SEMANTIC_WORKER_CONCURRENCY 个活动名额。计算在独立线程运行，执行线程数最多为活动名额的两倍。到期后监听线程释放活动名额，未退出的计算仍占一个执行名额，迟到结果不能写回。全部执行名额占满时，未领取的投递延迟一秒再退回队列。恢复事件在事务内锁定运行状态，只有闸门开放且事件代次等于当前恢复代次才登记补扫。Worker 启动仍独立核对停用期间的变化。

任务按 [持久执行协议](contracts.md#31-持久执行协议) 分 scope 合并行和独立 batch 执行行；冻结 captured revision、稳定 batchId、executionAttemptId、dispatchNo、executionEpoch、attemptDeadlineAt/taskDeadlineAt，pending 窗口单独持久。行锁领用、计算事务外，原 SAC channel 持未 ACK 投递；GuardedWork 到期后由监听线程关闭 channel，经 broker 重投才可接手。锁后 fencing 校验覆盖每页 checkpoint、结果与终态。成功提交结果、推进捕获水位、回执与下一窗口 Outbox 同事务后 ACK；重试不重置 pending 首次/末次时间或硬期限，耗尽失败不伪推进水位。网络失败按 5/30/120s 有界重试（初始值）；失败耗尽登记脱敏错误与现有死信，保留仍合法的上一结果；恢复按既有维护入口补投。禁止无界重试。设置计算并发、批次、查询超时、内存/DB 负载上限和队列背压，不能占满 API 连接池或阻断 I03 问答。

## 7. 一致性与版本

向量 corpusRevision 仅在活动资格/聚合向量映射实际变化时推进，local scopeRevision 单独按课变更；每次计算冻结候选集、模型代次、算法版与输入摘要。使用候选投影和 ready manifest 检查节点/邻接/榜单完整性、端点版本、排序和数量，短事务原子切换活动指针，旧 worker 不得覆盖已发布较新代次。并发更新允许发布较旧但完整的同代快照（不可回退指针）；后续 dirty revision 保证再算，当前权限/版本即时过滤。模型换代不混用旧/新向量，当前活动代次无结果则显示更新/空态。新课程发布不等待语义构图，旧内容不可作为当前节语义边输出；对未变节点可通过已确认相同内容/向量摘要映射复用。撤下、账号删除、权限变化立即不可见。旧投影/孤儿向量按引用和保留窗口后台清理，任务失败不删除最后有效结果。

推荐及图谱可延迟，权限与发布资格不可延迟。全站图任何边两端均校验；不可访问的课程/节、内部标题、旧内容版本、评分、边数量均不得泄露；无权限邻接在服务端剔除，不交前端过滤。Redis 不提供授权缓存。读取失败保持现有 HTTP 错误口径，不同步补算。 
