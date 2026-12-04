# ADR-03 Spring AI 自实现 RAG

| 字段 | 内容 |
|---|---|
| 状态 | 袁尚峰于 2026-12-03 确认技术路线，纳入 D0 设计讨论稿。集成参数与环境兼容性按 Q-01 验证。 |
| 关联 | [Issue #11](https://github.com/iy88/se-course-project-2/issues/11)、[TASK-001](../../tasks/TASK-001-问答与技术验证及发布存储.md)、[Q-01](../questions/Q-01-LLM与RAG选型.md) |
| 生效范围 | 项目后端自行编排索引、召回、重排、多模态上下文和回答生成。百炼提供模型推理 API。项目 OSS 保存原始文件与资料模块生成的派生图。 |

## 技术决定

- **RAG** 使用 Spring AI 作为应用内集成框架。Project2 管理解析、切片、索引、版本资格、召回、重排、引用及上下文拼装。首选 PostgreSQL 及 pgvector 保存和检索向量，具体扩展版本与部署兼容性待验证。
- **模型推理** 使用阿里云百炼的通用多模态 LLM、Embedding 和 Reranker API。三个模型 ID 均为必填的后端环境配置项，可以分别覆盖，无需修改源码。部署时校验必填项，调用时使用各入口对应的 ID。
- **图文上下文** 按 DEC-111 支持 PDF 和 Office 嵌图、必要的 PDF 矢量页图及独立图片。资料模块负责提取与来源关联，问答模块在候选重排后读取当前授权图片，通过应用授权读取图片，将文本和内联图片字节分别送入多模态模型。索引关系绑定版本、文件、定位和代次，引用打开原文件。
- **会话附件** 支持上传图片和文档，存入独立私有 OSS Bucket。应用维护附件到期时间，OSS 生命周期用于清理对象。历史保留问题和回答文本，并显示已过期附件。任何新生成均以执行时仍有效的附件为输入。

## 首版召回与部署

- 关键词召回选用 **Lucene BM25**，向量召回使用 **PostgreSQL / pgvector**。PostgreSQL 管理切片和版本资格。支持复合问题拆问，按切片去重并保留各子查询和渠道，复核资格后重排，按实际可用证据和预算覆盖各项事实。候选数、模型和预算按 Q-01 验证。
- 首版部署单 PostgreSQL 实例和单 Lucene 实例。API、LLM 服务与其他业务服务均允许独立部署多个实例，共用 PostgreSQL 和 Lucene。
- 每个 Lucene 实例以本地持久卷保存一个索引目录，由单一执行器独占 `IndexWriter`。关键词与向量索引分别准备，由 PostgreSQL 按全库 Embedding 代和单资料发布代原子发布两路共同的资料版本。撤下先取消资格，再异步清理索引。落盘、读取刷新、发布和重放见[关键词与向量索引发布](../../detailed-design/key-designs/问答与历史.md#关键词与向量索引发布)。压测数据、更新流程和验证范围见 [Lucene 选型与首版部署](../../../../experiments/rag-mvp/benchmark/实验记录与结论.md#七lucene-选型与首版部署)。

## 模型配置与切换

后端适配器直接依赖并调用阿里云百炼官方 DashScope Java SDK（`com.alibaba:dashscope-sdk-java`）。Spring AI 负责项目内 RAG 编排。Spring AI Alibaba 及其 Starter 已从候选中排除。问答使用 `MultiModalConversation.streamCall`，文本向量化使用 `TextEmbedding.call`。Reranker 的目标模型和 SDK 入口在实现阶段联调确认。SDK 版本在目标 Java／Spring Boot 环境验证后固定。

模型适配器封装供应商请求、响应、超时、错误和可取得的用量。问答适配器把上游增量交给应用后台生成任务，再由应用持久化并通过 QA SSE 发布。SDK 类型与流生命周期留在后端适配层。

模型调用集中在同进程的[独立模型模块](../../detailed-design/key-designs/模型服务与异步任务.md)。`ModelProvider` 抽象类由具体供应商实现。问答和索引通过异步任务接入，完成后由模型模块回调业务。

调度容量以实际模型 ID 为单位独立设置。同一百炼主账号下对同一模型的调用统一计入其额度。SDK 连接池的进程级上限另行配置。 [百炼限流规则](https://help.aliyun.com/zh/model-studio/rate-limit)

| 配置项 | 用途 | 切换影响 |
|---|---|---|
| `project2.ai.chat.model-id` | 问答生成，模型须支持设计所需的图文输入和流式输出 | 只改变新发起的生成调用，沿用会话、索引和 SSE 契约 |
| `project2.ai.embedding.model-id` | 资料切片与检索问题的向量化 | 模型 ID 或向量维度变化时构建新全库 Embedding 代，整代就绪后将查询向量化配置和索引一起切换 |
| `project2.ai.reranker.model-id` | 对已召回的切片重排 | 只改变新检索请求的重排，无需重建向量索引 |

每个全库 Embedding 代记录模型 ID 与向量维度。查询使用活动全库代的配置；单份资料修复仅切该资料发布代。调用记录保留实际使用的模型 ID，便于核对配置切换前后的行为。

## SDK 连接复用

实现必须使用 DashScope Java SDK 的内置连接池。每个后端进程在初始化 SDK 客户端和发出首个请求前，从环境配置读取连接参数，以 `ConnectionConfigurations.builder()` 构建并一次性设置 `Constants.connectionConfigurations`。运行期间复用 SDK 的连接池，应用按请求构建模型输入。

| 参数 | 开发配置 |
|---|---|
| `connectTimeout`、`readTimeout`、`writeTimeout` | 分别配置建连、读取和写入超时，单位为秒。按多模态上传和流式读取的联调结果确定取值 |
| `connectionIdleTimeout` | 配置空闲连接保留时间，单位为秒 |
| `connectionPoolSize`、`maximumAsyncRequests`、`maximumAsyncRequestsPerHost` | 依据实例并发和百炼配额配置，遵循官方建议 `maximumAsyncRequestsPerHost ≤ maximumAsyncRequests ≤ connectionPoolSize` |

参数按环境覆盖并在启动时校验。生产取值以目标环境限流、连接复用、流式耗时及并发验证结果为准。模型侧连接参数由后端生成任务使用，浏览器 SSE 的连接配额和断线恢复按问答接口独立处理。 [百炼 DashScope SDK 连接复用配置](https://docs.bailian.console.aliyun.com/zh/model-studio/connection-multiplexing-configuration)

## 备选与取舍

百炼 Knowledge 实验验证了同名文件可共存、重复导入和版本过滤，也观察到开启类目同步时删除源文件可传导至索引。选择自持索引，主要为了让版本资格、切片与图片的关系、临时附件边界和多模态上下文都由项目定义。百炼托管知识库、知识检索／问答服务和 Agent 编排不作为本路线的运行依赖。自持方案由项目承担索引重建、检索回归和运行维护成本。

[Spring AI RAG](https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html) · [官方 DashScope SDK](https://help.aliyun.com/zh/model-studio/install-sdk) · [多模态流式输出](https://help.aliyun.com/zh/model-studio/stream) · [文本向量化](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api) · [重排序](https://help.aliyun.com/zh/model-studio/text-rerank-api) · [OSS 生命周期](https://help.aliyun.com/zh/oss/user-guide/overview-54/)
