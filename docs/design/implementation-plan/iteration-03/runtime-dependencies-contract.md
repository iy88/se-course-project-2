# I03 运行时与可靠消息

角色重构由 [#111](../09-运行角色隔离.md) 交付，部署验证归 [I03-05](05-release.md#生产发布与发布后验证)。沿用同一应用、现有 Outbox、MessageEnvelope、PG LISTEN/NOTIFY 提交后唤醒、RabbitMQ Spring AMQP、恢复扫描仅兜底。参照 [I02 runtime](../iteration-02/runtime-dependencies-contract.md)、[ADR-05](../../decisions/adr/ADR-05-问答增量持久化与分发.md)、[ADR-06](../../decisions/adr/ADR-06-公共运行时与模块专用执行适配.md)。现有 exchange project2.task Direct、project2.event Topic、project2.dead Direct。任务 queueGroup.shard，事件 eventType.subscriber.shard，按 I02 UUID SHA-256 前四字节取模；登记时固定路由。信封原字段及 payloadRef，载荷由 PG 冻结引用读，不发正文、图片、向量、签名、凭据或收件名单。以下新逻辑路由待共享基线编解码和 .env 拓扑一次注册。

| 逻辑路由（后接 shard） | 生产→消费 | payloadRef 所指记录/校验 |
|---|---|---|
| qa.generation | 01 intake(经03) / 03 → 03 | generationId,stageRevision,dispatchNo；阶段及执行代次 |
| qa.deadline | 03 → 03 | generationId,deadline；延迟检查，终态 no-op |
| model.query-embedding | 03 → 03 | taskId,itemId,dispatchNo；QUERY |
| model.rerank | 03 → 03 | taskId,itemId,dispatchNo |
| model.generate | 03 → 03 | taskId,itemId,dispatchNo（规划若用 LLM 同组独立 purpose） |
| model.completed.qa | 03 → 03 | taskId,businessRef,state,resultRef；当前阶段/任务 |
| qa.question-accepted.statistics | 01 → 04 | eventId 指向 qa_question_activity；去重 |
| qa.attachment.cleanup（无分片） | 02 → 02 | payloadRef 为 `attachment:<attachmentId>`／`upload:<uploadId>`／`object:<objectId>`；覆盖票据过期、附件到期后的提取缓存回收、会话撤销与孤儿派生对象清理。已确认附件自然到期时，OSS 生命周期负责删除原件和派生对象，已缺失对象幂等成功 |
| notification.inbox（已有） | 04 → 现有通知模块 | intent ID；原事件键/接收快照 |

索引及 I02 Embedding 队列不重复创建。每阶段提交业务状态/结果/下一 Outbox/消费回执后 ACK；重复/过时确认不再发调用，失败按既有重投/死信机制；等待下游不占 delivery。生成 QUEUED→RUNNING→COMPLETED/FAILED，stage ACCEPTED→PLAN（必要时）→QUERY_EMBEDDING→RETRIEVAL→RERANK→PREPARE→GENERATE→TERMINAL；无合格证据可走标注通用知识/资料不足分支，依赖故障不能伪装空命中。每阶段 CAS stageRevision+activeModelTaskId，以当前进度截止时间为准，超时复核完成凭证后成功或失败，不复活；后台自动重试仅明确可重试、未提交且能证明未落盘可见输出、供应商受理非未知；同 answer 新 attempt；迟到旧代次丢弃，显式重试新回答。Model 状态沿 D0 QUEUED/RUNNING/RETRY_WAIT/SUCCEEDED/PARTIAL_FAILED/FAILED。

## 流与 Redis

03 在当前实际 attempt（`model_attempt.call_id`）下按固定 batchNo 合并模型思考/正文两通道原文：sources 在首个 delta（任一通道）之前提交，首可见批立即提交，后续按时间/字节/条数任一阈值冲刷；固定 hash，PG 同事务追加唯一原文 `thinking/content`、stream event（delta 仅 answerVersionId/channel/textAppend）、seq、水位；同批同 hash no-op，异 hash/缺口拒绝；仅重放当前双通道格式。最终封存 finalBatchNo，Model 成功凭证与任务终态同事务，QA 验证实际 attempt、原 producer epoch 与水位后提交终态，不用恢复时当前水位猜终批。失败保留已提交思考/正文前缀；不保存二进制、对象键、签名或 SDK 序列化包。提交后 Redis 唤醒其他实例，消息不携带正文，PG 为唯一事实源。D3 查询改写与回答分别记录实际 callId；关闭改写/本地回退无调用；真实重试是新 attempt 且 retryOfCallId 指向上次实际调用。D5 终态且完成凭证/后继消费不再需要后清理模型阶段 result_payload 的向量/候选/得分，不删调用元数据、用量、依据或 I02 向量快照。

| Redis 资源（P=REDIS_NAMESPACE） | 内容/原子性 | 故障 |
|---|---|---|
| P:qa:stream:wake:v1（Pub/Sub channel） | sessionId,throughSeq；无持久 TTL；提交后提示 | 唤醒丢失有界 PG 补查/快照；不靠 Redis 恢复正文 |
| P:{qa:sse:<accountId>}:connections 及会话/重连租约 | 账号与会话跨实例额度租约：ZSET connectionId→expiry ms，唯一 leaseToken，Lua 原子清理/上限/续租/释放，TTL ≥ 最后有效许可；每连接独立续租账号与会话额度且令牌/未过期必须匹配；实例本地额度与重连频率（窗口计数）在关闭后释放/按退避恢复；初始值由部署验证（测试至少允许 2 页同会话订阅）；具体键名由 K 与消费测试一次锁定，不在本稿猜未验证键 | 续租失败/超时/结果不明或任一租约不匹配即停私有发送、清队列并关闭；不发新许可；旧连接核验失败停止私有数据并关闭；重连按退避，鉴权失败停连 |
| P:{model:<quotaGroup>}:budget / inflight | 同槽 Hash+ZSET；Redis TIME 请求/token 预算与并发原子准入，按 provider+model 有效共享配额组，许可 ID=callId，sendBefore/expiresAt，沿 I02 continuity guard | 断连、重启、部分键丢失连续性不明停发，完整计数窗+最长许可生命周期恢复；实际调用前再次核验发送期限；不能用本地计数绕过 |

Embedding 沿现有 P:{embedding:<group>} 键与 #112 修复，同模型共享一个准入组，不为 QA 另造配额。账号 5h/7d 权威 PG，不新增 Redis 账号预算账本。SSE 心跳、授权复核及补查有界，不作为生成轮询；账号退出、停用、删会话或续租失败即断流；慢订阅有界队列/背压关闭，不取消生成。代理 no buffering、no-store，断线 snapshot 恢复。流事件保留及裁剪只移连续前缀，不能回退 seq。

## 配置交接（新增键为设计候选，03 一次同步 dev/prod/example/校验）

现有 EMBEDDING_*、APP_LLM_QUOTA_*、REDIS_NAMESPACE、MQ 配置继续。QA_GENERATION_DEADLINE_MS、QA_STREAM_BATCH_MAX_MS/BYTES/ITEMS、QA_STREAM_EVENT_RETENTION_SECONDS、QA_SSE_HEARTBEAT_SECONDS、QA_SSE_LEASE_SECONDS、QA_SSE_MAX_CONNECTIONS_PER_ACCOUNT、QA_SSE_MAX_CONNECTIONS_PER_SESSION（候选）、QA_SSE_RECONNECT_LIMIT_PER_ACCOUNT（候选）、QA_SSE_MAX_PENDING_BYTES、QA_SSE_CATCHUP_LIMIT、QA_ATTACHMENT_UPLOAD_WINDOW_SECONDS、QA_ATTACHMENT_UPLOAD_URL_TTL_SECONDS、QA_ATTACHMENT_READ_URL_TTL_SECONDS、QA_ATTACHMENT_MAX_BYTES/COUNT、QA_MEDIA_MAX_BYTES/COUNT、LLM_MODEL_ID、LLM_CONTEXT_LIMIT_TOKENS、LLM_INPUT_LIMIT_TOKENS、LLM_THINKING_INPUT_LIMIT_TOKENS、LLM_MAX_OUTPUT_TOKENS、RERANK_MODEL_ID、MODEL_QUOTA_GROUP/REQUESTS_PER_MINUTE/TOKENS_PER_MINUTE/MAX_INFLIGHT、MODEL_CALL_TIMEOUT_MS、MODEL_MAX_ATTEMPTS；每种模型可独立配置且共享组一致。模型/限制/容量由最终真实环境与 Q-01 定标，必填生产项不以测试值替代；测试用可控时钟小限额。附件独立 bucket、endpoint、凭证复用现有 adapter 配置命名（核对现有实际 key 再登记，不硬造同义变量）。模型配置、网络 I/O 与业务事务隔离。指标低基数，只输出阶段/结果/耗时/水位/积压，不记录正文、思考、对象键、签名或凭据。**D6**：后续仅集成人可由程序受控加载 `backend/.env.dev` 做最小真实 OSS/百炼验证，隔离合成样例且只清理本次对象；不得把凭据交给代理、CI 或测试替身；本轮无真实外部调用。D7 A-32 选择基线/读视图不新增外部依赖。

开发与生产样例以 [qwen3.8-flash 模型规格](https://help.aliyun.com/zh/model-studio/qwen3-8-flash) 为基准。上下文总量为 1,000,000 Token，关闭思考时可输入 991,808 Token，低、中、高档可输入 983,616 Token。旧配置未指定 `LLM_THINKING_INPUT_LIMIT_TOKENS` 时沿用基础输入上限。输出最多 131,072 Token。达到对应输入上限时，关闭档还可请求 8,192 Token，开启档扣除偏差后可请求 16,374 Token。输入按含历史、证据与附件的完整请求保守计量，单条提问仍受检索模型与业务规则约束。

当前共享组按北京地域等级 1 配置 `MODEL_TOKENS_PER_MINUTE=5000000`。这是本地每分钟限流，和单次调用上限、个人 credits 额度分开计算。部署时对照[百炼账号与业务空间限流](https://help.aliyun.com/zh/model-studio/rate-limit)复核。

## 单机开发配置与复验

`backend/.env.dev.example` 以 16 GiB、20 vCPU 的 Ubuntu 主机为起点。两个 API 进程、两个 Worker 进程和一个 Scheduler 的应用连接池上限合计为 62，另给维护命令、运维和 PostgreSQL 保留连接。单分片下每个 Worker 的每个问答生成阶段有两个消费者，每个消费者预取一条。模型调用仍受共享并发、每分钟请求数和 Token 预算约束。Embedding 同时在途上限为 16。资料提取保持每个 Worker 一条，避免大文档解析同时挤占堆内存。

规划输入与输出上限分别为 4096 和 512 Token。规划仍有独立的阶段限制，开发样例为 30 秒，生产样例为 15 秒。

## 超时、续租与恢复

连接和读写超时用于发现网络阻塞。工作租约决定哪一次执行可以提交。业务进展决定是否继续续租，凭证有效期、上传票据有效期和模型发送窗口仍单独校验。后台任务共用 `WorkLease`，默认续租间隔取租期三分之一与 15 秒中较短者，续租失败后停止。进度停滞会停止续租，持久化租约到期后才能由恢复流程处理。清理和结果提交均需校验当前执行身份。

| 路径 | 默认时间与进度 | 异常处理 |
| --- | --- | --- |
| DashScope 流 | `MODEL_CONNECT_TIMEOUT_MS` 15 秒，`MODEL_FIRST_RESPONSE_TIMEOUT_MS` 120 秒，`MODEL_STREAM_IDLE_TIMEOUT_MS` 90 秒。首段及后续进度只认非空思考或正文增量 | 首段缺失和流中停滞分开记录。已发送且结果不明时禁止自动重发。`MODEL_CALL_TIMEOUT_MS` 仍约束写入及重排读写 |
| QA 生成 | `QA_GENERATION_DEADLINE_MS` 默认 180 秒，限制排队及无进展时间。新阶段或新提交的流批次可以推进期限 | 重复批次和连接心跳不续期。到期消息在锁内核对预约，若已有进展则在同一事务按生成 ID 和最新截止毫秒登记下一条消息。旧预约重投无效，提前到达延后处理，扫描只补漏。过期或终态不可续活 |
| 模型并发与结算 | `MODEL_EXECUTION_LEASE_MS` 默认 60 秒。确认出站后同时维护 Redis 并发名额及 PostgreSQL 尝试租约 | 保留原 1 秒发送窗口、60 秒计数窗、预占及结算身份。续租不重新计费或获取发送资格。过期按原发送状态处理，旧尝试无租约时沿用原恢复宽限 |
| OSS | 后端 `OSS_CONNECT_TIMEOUT_MS` 10 秒，`OSS_READ_WRITE_TIMEOUT_MS` 30 秒。前端直传默认 45 秒无新增字节或最终响应才中止，业务确认 180 秒 | 结果不明时用原票据确认。头像、封面、正式资料与问答附件采用相同策略 |
| 邮件 | SMTP 建连、读、写各 10 秒。投递租约 60 秒，受验证码或邀请有效期限制 | 收到 354 后、发送正文前先持久化 SENDING。明确未发出或临时拒绝且剩余有效期超过 30 秒时，间隔 30 秒重试，含首次最多 3 次。永久拒绝、已受理或结果未知均不自动重发 |
| 正式资料与 QA 附件 | 默认认领 120 秒，提取无进展 5 分钟停止续租 | 短事务认领和提交，事务外读取解析。正式资料在认领、续租、派生图写入授权及提交时锁内核对原恢复代次和 OPEN 闸门。无进展时关闭原消费通道，由 RabbitMQ 回收未确认投递。暂存图清理避开活跃执行，迟到结果不得覆盖新代次 |
| 搜索索引 | 构建及清理租期和无进展窗口各 15 分钟 | 构建与清理分别校验尝试号。每实例最多两个执行槽，单个执行阻塞后可用另一槽恢复。失联执行实际退出前保留原槽，全部占用时延后认领 |

新库第一次启动时，向量、生成、重排分别使用 V6 的一次性初始化记录。同一类别的实例串行完成首次检查。只有三个 Redis 键全部为空且拿到新库授权时，才能免等待建立连续性。正常重启保留预算、并发和原有隔离截止。已有库更换命名空间、Redis 重启、缺键或损坏时，启动检查或首次请求会建立完整隔离期。默认向量为 71 秒，生成与重排各为 121 秒，重新启动应用不会缩短或重置仍有效的隔离期。部署前用实际数据测量各进程 RSS、数据库连接等待、队列积压和模型限流，按供应商实际配额填写生产配置。
