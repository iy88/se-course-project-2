# ADR-03 应用内 RAG 编排与模型服务适配

| 字段 | 内容 |
|---|---|
| 状态 | 已确认。2026-12-05，DB-01 确定 Elasticsearch 混合检索路线。2026-12-24，按 [Q-08](../questions/Q-08-RAG编排实现与架构决定.md) 修订编排方式，问答、检索和模型模块在应用内协作，百炼适配器直接调用 DashScope Java SDK。 |
| 关联 | [Issue #11](https://github.com/iy88/se-course-project-2/issues/11)、[Issue #33](https://github.com/iy88/se-course-project-2/issues/33)、[TASK-001](../../tasks/TASK-001-问答与技术验证及发布存储.md)、[Q-01](../questions/Q-01-LLM与RAG选型.md) |
| 生效范围 | 项目后端自行编排索引、召回、重排、多模态上下文和回答生成。百炼提供模型推理 API。项目 OSS 保存原始文件与资料模块生成的派生图。 |

## 技术决定

- **问答编排** 问答模块校验会话与历史依赖，组织问题、上下文、资料片段和附件。Worker 按任务阶段推进查询改写、召回、重排和生成，将回答增量与引用写入对应消息版本。API 通过 SSE 发送快照、增量和终态。
- **证据检索** 检索模块根据已开放课程及其节的有效绑定筛选资料，按当前可用版本和索引代次复核命中结果。Elasticsearch 承担 BM25 与 kNN 混合召回，PostgreSQL 保存业务状态、活动发布指针及向量快照。
- **模型调用** 模型模块处理生成和重排任务的出站授权、超时、调用记录及额度结算。检索模块通过向量化接口取得文档与查询向量。百炼适配器处理请求参数、流式响应、错误及用量明细。
- **图文上下文** 按 DEC-111 支持 PDF 和 Office 嵌图、必要的 PDF 矢量页图及独立图片。资料模块负责提取与来源关联，问答模块在候选重排后读取当前授权图片，通过应用授权读取图片，将文本和内联图片字节分别送入多模态模型。索引关系绑定版本、文件、定位和代次，引用打开原文件。
- **会话附件** 支持上传图片和文档，存入独立私有 OSS Bucket。应用同步 OSS 提供的预计到期时间，缺失时不推算，已确认附件到期由 OSS 生命周期清理；读取/重签/追问/调用引用不延长 TTL（D1/D4）。历史保留问题和回答唯一原文及模型思考（`thinking:string|null`、`content:string`），并显示已过期附件。任何新生成只以仍有效附件为输入；历史依赖失效才归档，临时故障 503 不归档。调用记录只保存有序 domain+objectId 引用，不保存任何附件/派生图字节、Base64、data URI 或对象签名；Embedding/Reranker 长期仅留调用元数据，临时工作结果终态后清理（D5）。

## 首版召回与部署

- Elasticsearch 在同一索引中执行中文 BM25 和 `dense_vector` kNN 检索。应用按稳定标识合并候选，通过 RRF 融合排序，再对符合资格的证据进行重排。
- PostgreSQL 使用 pgvector `vector` 类型保存文档向量，但不建立 HNSW、IVFFlat 或其他 pgvector 向量索引。Elasticsearch 是唯一在线 ANN 检索路径；PostgreSQL 向量快照用于校验、备份和无需重新调用 Embedding 的重建。
- API、Worker 和 Scheduler 使用同一 `backend-app` JAR，按角色装配。各实例共享 PostgreSQL、Redis、RabbitMQ、Elasticsearch 与 OSS，API 实例可根据持久化快照和事件续接会话。
- PostgreSQL 的全库 `embeddingGeneration`、单资料 `publicationEpoch`、`sourceRevision`、任务执行代次和条件更新仍是发布一致性协议。Elasticsearch Bulk、`refresh=wait_for`、manifest 校验和 PG 原子指针切换共同完成发布；撤下提交即取消业务资格，物理清理异步执行。详见[Elasticsearch 检索投影、发布一致性与恢复](../../detailed-design/key-designs/Elasticsearch检索投影与恢复.md)。当前原型对照见 [混合召回实验](../../../../experiments/rag-mvp/benchmark/实验记录与结论.md)。

## 模型配置与切换

[模型适配器](../../../../backend/adapter-llm/pom.xml)使用 `com.alibaba:dashscope-sdk-java` 2.23.8。`DashScopeGenerationProvider` 实现 `GenerationProvider`，调用 `MultiModalConversation.streamCall` 进行多模态流式生成，通过 `TextReRank.call` 重排候选。`DashScopeTextEmbeddingModel` 实现 `TextEmbeddingModel`，区分文档和查询两种向量化请求。

供应商请求类型和流生命周期由适配器管理。业务模块通过项目接口取得结果，按调用标识关联实际输入、输出、模型及可计量用量。中断和到期恢复按 [Q-02](../questions/Q-02-LLM业务预算范围与额度.md) 结算。

[模型服务与异步任务](../../detailed-design/key-designs/模型服务与异步任务.md)说明任务状态、执行代次、重试条件和完成回执。

模型调度按供应商和实际模型 ID 分配并发额度。模型服务配置与浏览器 SSE 连接分别管理。

| 配置项 | 用途 | 切换影响 |
|---|---|---|
| `DASHSCOPE_GENERAL_MODEL` | 问答生成，模型须支持设计所需的图文输入和流式输出 | 只改变新发起的生成调用，沿用会话、索引和 SSE 契约 |
| `DASHSCOPE_EMBEDDING_MODEL` | 资料切片与检索问题的向量化 | 模型 ID 或向量维度变化时构建新全库 Embedding 代和新 Elasticsearch 索引，整代校验后一起切换 |
| `DASHSCOPE_RERANKER_MODEL` | 对已召回的切片重排 | 只改变新检索请求的重排，无需重建向量索引 |

每个全库 Embedding 代记录模型 ID 与向量维度。查询使用活动全库代的配置；单份资料修复仅切该资料发布代。调用记录保留实际使用的模型 ID，便于核对配置切换前后的行为。

## SDK 连接复用

Worker 通过 `ConnectionOptions` 为生成和重排客户端设置连接、读取与写入超时。向量化适配器独立配置请求超时。下表各配置项的单位均为毫秒。

| 配置项 | 作用 |
|---|---|
| `MODEL_CONNECT_TIMEOUT_MS` | 生成与重排的连接超时 |
| `MODEL_CALL_TIMEOUT_MS` | 模型调用时限、生成写入及重排读写超时 |
| `MODEL_FIRST_RESPONSE_TIMEOUT_MS`、`MODEL_STREAM_IDLE_TIMEOUT_MS` | 生成首段响应与后续流式输出的空闲时限，SDK 读取超时取两者较大值 |
| `EMBEDDING_CALL_TIMEOUT_MS` | 向量化请求的连接、读取与写入超时 |

同一适配器复用已构建的 SDK 客户端。浏览器连接的断线恢复和事件续接见[问答与历史接口](../../detailed-design/interfaces/问答与历史.md)。

## 备选与取舍

**编排方式。** 每轮生成都要核对资料资格、固定实际输入，并将流式输出、完成回执和费用关联到同一次调用。项目将这些步骤放在现有任务流程中，复用执行代次和事务边界。接入 Spring AI 的通用编排组件还需适配这些规则，并验证两套重试与流式处理机制的交互。当前采用项目模块编排，团队负责维护阶段衔接、供应商适配和恢复测试。后续若多个业务需要复用相同流程，或接入多家供应商，可按重复实现量与适配成本重新评估。

**索引管理。** 项目自行维护 Elasticsearch 索引，使检索范围随课程绑定和资料版本生效，并支持多个实例共享检索结果。团队负责索引发布、容量规划和故障恢复。检索服务不可用时，依赖资料的请求返回依赖不可用错误。

[Spring AI RAG](https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html) · [Elasticsearch Java Client](https://www.elastic.co/docs/reference/elasticsearch/clients/java) · [官方 DashScope SDK](https://help.aliyun.com/zh/model-studio/install-sdk) · [多模态流式输出](https://help.aliyun.com/zh/model-studio/stream) · [文本向量化](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api) · [重排序](https://help.aliyun.com/zh/model-studio/text-rerank-api) · [OSS 生命周期](https://help.aliyun.com/zh/oss/user-guide/overview-54/)
