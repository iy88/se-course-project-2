# I03 运行时与可靠消息

角色重构见 [#111](../09-运行角色隔离.md)，部署验证见 [I03-05](05-release.md#生产发布与发布后验证)。API 和 Worker 的业务事务登记 Outbox，由 Scheduler 发布，Worker 消费并提交回执。任务走 `project2.task` Direct，业务事件走 `project2.event` Topic，死信走 `project2.dead` Direct。分片依据业务 UUID 的 SHA-256 前四个字节确定，登记时固定路由。信封和 `payloadRef` 只携带标识、版本、派发号、冻结配置或结果引用；问答正文、图像和向量从 PostgreSQL 与已授权的对象读取。相关边界见 [I02 runtime](../iteration-02/runtime-dependencies-contract.md)、[ADR-05](../../decisions/adr/ADR-05-问答增量持久化与分发.md)和[ADR-06](../../decisions/adr/ADR-06-公共运行时与模块专用执行适配.md)。

| 逻辑路由（后接 shard） | 生产→消费 | payloadRef 所指记录/校验 |
|---|---|---|
| qa.generation | 01 intake(经03) / 03 → 03 | generationId,stageRevision,dispatchNo；阶段及执行代次 |
| qa.deadline | 03 → 03 | generationId,deadline；延迟检查，终态 no-op |
| model.query-embedding | 03 → 03 | taskId,itemId,dispatchNo；QUERY |
| model.rerank | 03 → 03 | taskId,itemId,dispatchNo |
| model.generate | 03 → 03 | 规划和流式生成读取 `taskId,itemId,dispatchNo` 与冻结选项。兼容升级前已投递的旧标题 |
| qa.title | 03 → 03 | `qa_title` 只携带标题任务 ID，信封携带分派号与恢复代次。独立消费者，单分片每 Worker 并发 1、预取 1 |
| model.completed.qa | 03 → 03 | taskId,businessRef,state,resultRef；当前阶段/任务 |
| qa.question-accepted.statistics | 01 → 04 | eventId 指向 qa_question_activity；去重 |
| qa.attachment.cleanup（无分片） | 02 → 02 | payloadRef 为 `attachment:<attachmentId>`／`upload:<uploadId>`／`object:<objectId>`；覆盖票据过期、附件到期后的提取缓存回收、会话撤销与孤儿派生对象清理。已确认附件自然到期时，OSS 生命周期负责删除原件和派生对象，已缺失对象幂等成功 |
| notification.inbox（已有） | 04 → 现有通知模块 | intent ID；原事件键/接收快照 |

Worker 提交阶段结果、业务状态、后续 Outbox 和消费回执后 ACK。生成状态为 `QUEUED → RUNNING → COMPLETED / FAILED`。阶段为 `ACCEPTED → PLAN`（开启查询改写）`→ QUERY_EMBEDDING → RERANK → GENERATE → TERMINAL`，关闭改写时从 `ACCEPTED` 直接进入 `QUERY_EMBEDDING`。ES 召回和资格复核在 `RERANK` 中执行，候选非空时调用供应商；候选恢复和供模输入组装在 `GENERATE` 中执行。实际无合格证据时显示通用知识或资料不足，依赖故障交付相应失败码。Worker 按 `stageRevision`、`activeModelTaskId`、分派号和执行代次校验，过期时复核完成凭证再收口。明确可重试、可证明可见输出未落盘且供应商受理结果明确时，原回答可登记新调用尝试；显式重生成创建同级回答。Model 任务状态为 `QUEUED`、`RUNNING`、`RETRY_WAIT`、`SUCCEEDED`、`PARTIAL_FAILED`、`FAILED`。

## 流与 Redis

03 在当前实际 attempt（`model_attempt.call_id`）下按固定 batchNo 合并模型思考/正文两通道原文：sources 在首个 delta（任一通道）之前提交，首可见批立即提交，后续按时间/字节/条数任一阈值冲刷；固定 hash，PG 同事务追加唯一原文 `thinking/content`、stream event（delta 仅 answerVersionId/channel/textAppend）、seq、水位；同批同 hash no-op，异 hash/缺口拒绝；仅重放当前双通道格式。最终封存 finalBatchNo，Model 成功凭证与任务终态同事务，QA 验证实际 attempt、原 producer epoch 与水位后提交终态，不用恢复时当前水位猜终批。失败保留已提交思考/正文前缀；不保存二进制、对象键、签名或 SDK 序列化包。提交后 Redis 唤醒其他实例，消息不携带正文，PG 为唯一事实源。D3 查询改写与回答分别记录实际 callId；关闭改写/本地回退无调用；真实重试是新 attempt 且 retryOfCallId 指向上次实际调用。D5 终态且完成凭证/后继消费不再需要后清理模型阶段 result_payload 的向量/候选/得分，不删调用元数据、用量、依据或 I02 向量快照。

| Redis 资源（P=REDIS_NAMESPACE） | 内容/原子性 | 故障 |
|---|---|---|
| P:qa:stream:wake:v1（Pub/Sub channel） | sessionId,throughSeq；无持久 TTL；提交后提示 | 唤醒丢失有界 PG 补查/快照；不靠 Redis 恢复正文 |
| `P:{model:<effectiveGroup>}:budget`、`:inflight`、`:continuity` | 供应商组、provider 和 model 组成有效共享配额组，以 Redis TIME 在同槽执行 Token 预算与并发准入。重排另执行请求计数和平滑发送，生成不计次。许可按 callId 标识并包含发送期限与失效时间 | 断连、重启或部分键丢失导致连续性不明时暂停新出站，待完整计数窗和最长许可生命周期后恢复。实际发送前复核期限 |

同一模型还使用上述 `budget` 键的 `:foreground`、`:titles`、`:waiters` 后缀保存等待次序与短租约，`:estimates` 只保存当分钟的调用预扣量，到分钟边界过期。等待键不代表出站授权，丢失预扣明细时保留预算中已扣的数量。规则见[问答模型准入](../../detailed-design/key-designs/模型服务与异步任务.md#问答模型准入)。

Embedding 沿现有 P:{embedding:<group>} 键与 #112 修复，同模型共享一个准入组，不为 QA 另造配额。账号 5h/7d 权威 PG，不新增 Redis 账号预算账本。不按账号、会话或 API 实例限制 SSE 连接数。模型并发、用户额度与供应商速率限制仅在实际模型请求链路执行。同一 API 实例按会话合并事件读取，提交后通知主动唤醒，带抖动的低频补查用于恢复丢失的通知。各连接独立复核身份、权限与删除水位，独立维护游标和有界发送队列。账号退出、停用或删除会话即断流。慢订阅有界队列/背压关闭，不取消生成。代理 no buffering、no-store，断线后增量订阅用 `sync` 核对水位，落后时取 QA-05 最新页，兼容订阅从最近一页快照恢复。流事件保留及裁剪只移连续前缀，不能回退 seq。

## 生效配置

| 能力 | 应用读取的配置与约束 |
| --- | --- |
| MQ 与执行 | `QA_MQ_SHARD_COUNT`、`QA_GENERATION_DEADLINE_MS`、`QA_GENERATION_MQ_CONSUMER_CONCURRENCY`、`QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY`（规划与正文队列独立必填）、`QA_GENERATION_MQ_CONSUMER_PREFETCH`、`QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS`、`QA_GENERATION_RECOVERY_SCAN_LIMIT`。不同角色按运行配置装配。 |
| 流写入及 SSE | `QA_STREAM_BATCH_MAX_MS`、`QA_STREAM_BATCH_MAX_BYTES`、`QA_STREAM_BATCH_MAX_ITEMS`、`QA_STREAM_EVENT_RETENTION_SECONDS` 控制批次与事件保留。`QA_SSE_HEARTBEAT_SECONDS`、`QA_SSE_MAX_PENDING_BYTES`、`QA_SSE_CATCHUP_LIMIT` 控制心跳、队列和单页读取量。`QA_SSE_MAX_CONCURRENT_READS` 限制每实例同时执行的订阅读取，样例值为 2，必须为正数且最多为 API 生效连接池容量减 2，为普通 HTTP 和应急操作各留一个连接。`API_DATABASE_POOL_MAX_SIZE` 和 `QA_SSE_MAX_CONCURRENT_READS` 均必填。配置越界时 API 启动失败，其他角色不装配此许可。 |
| 附件与媒体 | `QA_ATTACHMENT_UPLOAD_WINDOW_SECONDS`、`QA_ATTACHMENT_UPLOAD_URL_TTL_SECONDS`、`QA_ATTACHMENT_READ_URL_TTL_SECONDS`、`QA_ATTACHMENT_MAX_BYTES`、`QA_ATTACHMENT_MAX_COUNT` 控制上传、确认和打开。独立 `OSS_QA_BUCKET` 使用 `OSS_QA_REGION` 与 `OSS_QA_ENDPOINT`，后两项同时未配置时采用公共 `OSS_REGION` 与 `OSS_ENDPOINT`。生成供模媒体预算由 `RagPipeline.Budget.defaults()` 提供。 |
| 模型与计量 | `DASHSCOPE_GENERAL_MODEL`、`DASHSCOPE_RERANKER_MODEL`、`DASHSCOPE_EMBEDDING_MODEL` 选择供应商模型。`LLM_CONTEXT_LIMIT_TOKENS`、`LLM_INPUT_LIMIT_TOKENS`、`LLM_THINKING_INPUT_LIMIT_TOKENS`、`LLM_MAX_OUTPUT_TOKENS` 控制生成上下文；`QA_PLAN_*`、`QA_RERANK_MIN_SCORE`、`QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED`、`QA_HISTORY_VECTOR_WEIGHT` 控制检索规划、重排与历史召回。 |
| 生成准入 | `MODEL_QUOTA_GROUP` 和生成模型确定共享组。规划、正文和标题共享 `MODEL_TOKENS_PER_MINUTE` 与 `MODEL_MAX_INFLIGHT`，收到 429 共享退避。 |
| 重排准入 | `RERANK_REQUESTS_PER_MINUTE`、`RERANK_TOKENS_PER_MINUTE` 和 `RERANK_MAX_INFLIGHT` 独立约束重排。重排与生成须配置不同模型。 |
| 向量准入 | `EMBEDDING_QUOTA_GROUP`、`EMBEDDING_REQUESTS_PER_MINUTE`、`EMBEDDING_INPUT_UNITS_PER_MINUTE`、`EMBEDDING_MAX_IN_FLIGHT` 及 `EMBEDDING_CALL_TIMEOUT_MS` 由查询和索引共享。输入按 UTF-8 字节计。 |
| 发送窗口 | `MODEL_SEND_WINDOW_MS`、`RERANK_SEND_WINDOW_MS`、`EMBEDDING_SEND_WINDOW_MS` 分别管理生成、重排与向量。样例均为 5,000 毫秒。 |
| 尝试与结算 | `MODEL_CALL_TIMEOUT_MS`、`MODEL_MAX_ATTEMPTS` 与执行租约约束出站。PostgreSQL 独立记录账号额度，`APP_LLM_QUOTA_*` 指定初始化额度与计价。 |

真实 OSS 与百炼验收按 D6 使用隔离环境和合成样例，操作范围限于本次对象；已执行场景见 [接口验收表](05-api-acceptance.md)。指标只记录阶段、结果、耗时、水位和积压等批准字段。

开发与生产样例以 [qwen3.8-flash 模型规格](https://help.aliyun.com/zh/model-studio/qwen3-8-flash) 为基准。上下文总量为 1,000,000 Token，关闭思考时可输入 991,808 Token，低、中、高档可输入 983,616 Token。两项输入上限分别使用 `LLM_INPUT_LIMIT_TOKENS` 与 `LLM_THINKING_INPUT_LIMIT_TOKENS` 显式配置。输出最多 131,072 Token。达到对应输入上限时，关闭档还可请求 8,192 Token，开启档扣除偏差后可请求 16,374 Token。输入按含历史、证据与附件的完整请求保守计量，单条提问仍受检索模型与业务规则约束。

样例为生成配置 `MODEL_TOKENS_PER_MINUTE=5000000`。这是本地每分钟限流，和单次调用上限、个人 credits 额度分开计算。部署时对照[百炼账号与业务空间限流](https://help.aliyun.com/zh/model-studio/rate-limit)复核。

## 单机开发配置与复验

[应用样例与验收配置](../../evidence/loadtest/测试报告.md#单机参数对照)使用两个 API、两个 Worker 和一个 Scheduler，单实例连接池上限分别为 16、22、8，合计 84。每路 Outbox 每批最多 40 条，每个 API 最多并发读取两批 SSE 事件。每 Worker 每分片配置 8 个规划与正文消费者、1 个标题消费者，5 条通用问答队列各 2 个消费者，问题受理统计独立配置 1 个，均预取 1 条。资料提取保持每个 Worker 一条。生产启动配置见[生产部署指南](../../../生产部署指南.md)。

规划阶段独立设置输入、输出和超时。开发样例为 4,096 Token、512 Token 和 30 秒，生产样例为 2,048 Token、256 Token 和 15 秒。

## 超时、续租与恢复

连接和读写超时用于发现网络阻塞。工作租约决定哪一次执行可以提交。业务进展决定是否继续续租，凭证有效期、上传票据有效期和模型发送窗口仍单独校验。后台任务共用 `WorkLease`，默认续租间隔取租期三分之一与 15 秒中较短者，续租失败后停止。进度停滞会停止续租，持久化租约到期后才能由恢复流程处理。清理和结果提交均需校验当前执行身份。

| 路径 | 默认时间与进度 | 异常处理 |
| --- | --- | --- |
| DashScope 流 | `MODEL_CONNECT_TIMEOUT_MS` 15 秒，`MODEL_FIRST_RESPONSE_TIMEOUT_MS` 120 秒，`MODEL_STREAM_IDLE_TIMEOUT_MS` 90 秒。首段及后续进度只认非空思考或正文增量 | 首段缺失和流中停滞分开记录。已发送且结果不明时禁止自动重发。`MODEL_CALL_TIMEOUT_MS` 仍约束写入及重排读写 |
| QA 生成 | `QA_GENERATION_DEADLINE_MS` 样例为 180 秒，限制排队及无进展时间。新阶段或新提交的流批次可以推进期限 | 重复批次和连接心跳不续期。到期消息在锁内核对预约，若已有进展则在同一事务按生成 ID 和最新截止毫秒登记下一条消息。旧预约重投无效，提前到达延后处理，扫描只补漏。过期或终态不可续活 |
| 模型并发与结算 | `MODEL_EXECUTION_LEASE_MS` 样例为 60 秒。确认出站后同时维护 Redis 并发名额及 PostgreSQL 尝试租约 | 许可发出后按模型用途计算发送截止，样例为 5 秒，预算窗口为 60 秒。续租不重新计费或获取发送资格。租约到期后核对调用发送状态和回执，出站结果不明时禁止自动重发 |
| OSS | 后端 `OSS_CONNECT_TIMEOUT_MS` 10 秒，`OSS_READ_WRITE_TIMEOUT_MS` 30 秒。前端直传默认 45 秒无新增字节或最终响应才中止，业务确认 180 秒 | 结果不明时用原票据确认。头像、封面、正式资料与问答附件采用相同策略 |
| 邮件 | SMTP 建连、读、写各 10 秒。投递租约 60 秒，受验证码或邀请有效期限制 | 收到 354 后、发送正文前先持久化 SENDING。明确未发出或临时拒绝且剩余有效期超过 30 秒时，间隔 30 秒重试，含首次最多 3 次。永久拒绝、已受理或结果未知均不自动重发 |
| 正式资料与 QA 附件 | 默认认领 120 秒，提取无进展 5 分钟停止续租 | 短事务认领和提交，事务外读取解析。正式资料在认领、续租、派生图写入授权及提交时锁内核对原恢复代次和 OPEN 闸门。无进展时关闭原消费通道，由 RabbitMQ 回收未确认投递。暂存图清理避开活跃执行，迟到结果不得覆盖新代次 |
| 搜索索引 | 构建及清理租期和无进展窗口各 15 分钟 | 构建与清理分别校验尝试号。每实例最多两个执行槽，单个执行阻塞后可用另一槽恢复。失联执行实际退出前保留原槽，全部占用时延后认领 |

新库第一次启动时，向量、生成、重排分别使用 V6 的一次性初始化记录。同一类别的实例串行完成首次检查。只有三个 Redis 键全部为空且拿到新库授权时，才能免等待建立连续性。正常重启保留预算、并发和原有隔离截止。已有库更换命名空间、Redis 重启、缺键或损坏时，启动检查或首次请求会建立完整隔离期。按样例向量为 75 秒，生成与重排各为 125 秒，重新启动应用不会缩短或重置仍有效的隔离期。部署前用实际数据测量各进程 RSS、数据库连接等待、队列积压和模型限流，按供应商实际配额填写生产配置。
