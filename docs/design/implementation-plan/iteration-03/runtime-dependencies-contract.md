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
| qa.attachment.cleanup（无分片） | 02 → 02 | payloadRef 为 `attachment:<attachmentId>`／`upload:<uploadId>`／`object:<objectId>`；覆盖票据过期、附件 TTL、会话撤销与孤儿派生对象清理，已缺失对象幂等成功 |
| notification.inbox（已有） | 04 → 现有通知模块 | intent ID；原事件键/接收快照 |

索引及 I02 Embedding 队列不重复创建。每阶段提交业务状态/结果/下一 Outbox/消费回执后 ACK；重复/过时确认不再发调用，失败按既有重投/死信机制；等待下游不占 delivery。生成 QUEUED→RUNNING→COMPLETED/FAILED，stage ACCEPTED→PLAN（必要时）→QUERY_EMBEDDING→RETRIEVAL→RERANK→PREPARE→GENERATE→TERMINAL；无合格证据可走标注通用知识/资料不足分支，依赖故障不能伪装空命中。每阶段 CAS stageRevision+activeModelTaskId，固定总期限，超时复核完成凭证后成功或失败，不复活；后台自动重试仅明确可重试、未提交且能证明未落盘可见输出、供应商受理非未知；同 answer 新 attempt；迟到旧代次丢弃，显式重试新回答。Model 状态沿 D0 QUEUED/RUNNING/RETRY_WAIT/SUCCEEDED/PARTIAL_FAILED/FAILED。

## 流与 Redis

03 在当前实际 attempt（`model_attempt.call_id`）下按固定 batchNo 合并模型思考/正文两通道原文：sources 在首个 delta（任一通道）之前提交，首可见批立即提交，后续按时间/字节/条数任一阈值冲刷；固定 hash，PG 同事务追加唯一原文 `thinking/content`、stream event（delta 仅 answerVersionId/channel/textAppend）、seq、水位；同批同 hash no-op，异 hash/缺口拒绝；仅重放当前双通道格式。最终封存 finalBatchNo，Model 成功凭证与任务终态同事务，QA 验证实际 attempt、原 producer epoch 与水位后提交终态，不用恢复时当前水位猜终批。失败保留已提交思考/正文前缀；不保存二进制、对象键、签名或 SDK 序列化包。提交后 Redis 唤醒其他实例，消息不携带正文，PG 为唯一事实源。D3 查询改写与回答分别记录实际 callId；关闭改写/本地回退无调用；真实重试是新 attempt 且 retryOfCallId 指向上次实际调用。D5 终态且完成凭证/后继消费不再需要后清理模型阶段 result_payload 的向量/候选/得分，不删调用元数据、用量、依据或 I02 向量快照。

| Redis 资源（P=REDIS_NAMESPACE） | 内容/原子性 | 故障 |
|---|---|---|
| P:qa:stream:wake:v1（Pub/Sub channel） | sessionId,throughSeq；无持久 TTL；提交后提示 | 唤醒丢失有界 PG 补查/快照；不靠 Redis 恢复正文 |
| P:{qa:sse:<accountId>}:connections 及会话/重连租约 | 账号与会话跨实例额度租约：ZSET connectionId→expiry ms，唯一 leaseToken，Lua 原子清理/上限/续租/释放，TTL ≥ 最后有效许可；每连接独立续租账号与会话额度且令牌/未过期必须匹配；实例本地额度与重连频率（窗口计数）在关闭后释放/按退避恢复；初始值由部署验证（测试至少允许 2 页同会话订阅）；具体键名由 K 与消费测试一次锁定，不在本稿猜未验证键 | 续租失败/超时/结果不明或任一租约不匹配即停私有发送、清队列并关闭；不发新许可；旧连接核验失败停止私有数据并关闭；重连按退避，鉴权失败停连 |
| P:{model:<quotaGroup>}:budget / inflight | 同槽 Hash+ZSET；Redis TIME 请求/token 预算与并发原子准入，按 provider+model 有效共享配额组，许可 ID=callId，sendBefore/expiresAt，沿 I02 continuity guard | 断连、重启、部分键丢失连续性不明停发，完整计数窗+最长许可生命周期恢复；实际调用前再次核验发送期限；不能用本地计数绕过 |

Embedding 沿现有 P:{embedding:<group>} 键与 #112 修复，同模型共享一个准入组，不为 QA 另造配额。账号 5h/7d 权威 PG，不新增 Redis 账号预算账本。SSE 心跳、授权复核及补查有界，不作为生成轮询；账号退出、停用、删会话或续租失败即断流；慢订阅有界队列/背压关闭，不取消生成。代理 no buffering、no-store，断线 snapshot 恢复。流事件保留及裁剪只移连续前缀，不能回退 seq。

## 配置交接（新增键为设计候选，03 一次同步 dev/prod/example/校验）

现有 EMBEDDING_*、APP_LLM_QUOTA_*、REDIS_NAMESPACE、MQ 配置继续。QA_GENERATION_DEADLINE_MS、QA_STREAM_BATCH_MAX_MS/BYTES/ITEMS、QA_STREAM_EVENT_RETENTION_SECONDS、QA_SSE_HEARTBEAT_SECONDS、QA_SSE_LEASE_SECONDS、QA_SSE_MAX_CONNECTIONS_PER_ACCOUNT、QA_SSE_MAX_CONNECTIONS_PER_SESSION（候选）、QA_SSE_RECONNECT_LIMIT_PER_ACCOUNT（候选）、QA_SSE_MAX_PENDING_BYTES、QA_SSE_CATCHUP_LIMIT、QA_ATTACHMENT_TTL_SECONDS、QA_ATTACHMENT_MAX_BYTES/COUNT、QA_MEDIA_MAX_BYTES/COUNT、LLM_MODEL_ID、LLM_CONTEXT_LIMIT_TOKENS、LLM_INPUT_LIMIT_TOKENS、LLM_MAX_OUTPUT_TOKENS、RERANK_MODEL_ID、MODEL_QUOTA_GROUP/REQUESTS_PER_MINUTE/TOKENS_PER_MINUTE/MAX_INFLIGHT、MODEL_CALL_TIMEOUT_MS、MODEL_MAX_ATTEMPTS；每种模型可独立配置且共享组一致。模型/限制/容量由最终真实环境与 Q-01 定标，必填生产项不以测试值替代；测试用可控时钟小限额。附件独立 bucket、endpoint、凭证复用现有 adapter 配置命名（核对现有实际 key 再登记，不硬造同义变量）。模型配置、网络 I/O 与业务事务隔离。指标低基数，只输出阶段/结果/耗时/水位/积压，不记录正文、思考、对象键、签名或凭据。**D6**：后续仅集成人可由程序受控加载 `backend/.env.dev` 做最小真实 OSS/百炼验证，隔离合成样例且只清理本次对象；不得把凭据交给代理、CI 或测试替身；本轮无真实外部调用。D7 A-32 选择基线/读视图不新增外部依赖。

## 单机开发配置与复验

`backend/.env.dev.example` 以 16 GiB、20 vCPU 的 Ubuntu 主机为起点。两个 API 进程、两个 Worker 进程和一个 Scheduler 的应用连接池上限合计为 62，另给维护命令、运维和 PostgreSQL 保留连接。单分片下每个 Worker 的每个问答生成阶段有两个消费者，每个消费者预取一条。模型调用仍受共享并发、每分钟请求数和 Token 预算约束。Embedding 同时在途上限为 16。资料提取保持每个 Worker 一条，避免大文档解析同时挤占堆内存。

规划输入与输出上限分别为 4096 和 512 Token，规划时限 30 秒，单次模型调用时限 90 秒，生成总时限 180 秒。总时限还包括排队、检索和重排。Redis 连续性保护在新命名空间或状态丢失时会暂停发放许可，模型调用的保护期按 60 秒计数窗、1 秒发送窗和单次调用时限计算。复验应分开记录冷启动拒绝与正常问答。部署前用实际数据测量各进程 RSS、数据库连接等待、队列积压和模型限流，按供应商实际配额填写生产配置。
