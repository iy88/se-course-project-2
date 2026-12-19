# I03-03 Model、RAG 编排、生成执行及 SSE 服务端

负责人：袁尚峰 @iy88。拥有 model、QA generation executor、流持久化和 QA-03、共享契约/装配；不做 #111。以 #114 合入后的 I02 Embedding／索引为基线：当前 search_vector_snapshot 有文本/locator，SearchIndex 返回 hit ID/score，课程 search API 聚合课程。因此只补内部细粒度 evidence 读取/复核，不再建 RAG 检索系统。复用现有 model_attempt、ModelBudgetPort 与费用计算。Embedding／Rerank 按输入费率处理供应商实报用量；生成按 (输入 − 缓存命中) × 输入费率 + 输出 × 输出费率 + 缓存命中 × 命中费率结算。费率以每百万 Token 的 credits 表示，使用授权快照；总量缺失保留未知，缓存命中不重复收费。

1. 在最终 I02 SHA 封板共享接口、OpenAPI/TS、schema/fixtures、路由/props、MQ/env；先提供 Fake provider/QA/attachment/budget 合同测试，不等待其他实现。
2. 统一 ModelProvider（现有 adapter-llm SDK 能力）GENERATION/RERANK/EMBEDDING，按模型配置/能力，任务/子项/attempt、受理去重、执行代次、提交后事件、超时/失败/真实用量；沿用 Embedding 共享准入及 #112 预算，不重复出站/统计。新增模型供应商限流和出站一次授权，事务外取许可、事务内原子预算及 attempt、提交确认后期限内实际调用；送达不明不自动重发。
3. QA 多阶段编排。读 01 固定路径，使用既有检索（必要的多轮指代/拆问沿 D0；简单题直接原问题，规划失败可退原问题，依赖失败不当空命中）。BM25+kNN 对 PG 活动 scope 查询，按 chunkKey/scope 去重，资格复核，PG 快照取正文/locator，真实 Reranker 选择前四证据并按证据覆盖/图文预算组织。02 提供获准媒体、附件解析；无证据明确通用知识/不足，引用只能绑定本轮实际发送证据。不得使用课程聚合排名或搜索分页缓存作为证据。最终请求 messages = [systemPrompt, ...有效历史用户/成功回答, currentUser(原问题 + 检索证据 + 有效附件/图像)]，不传 OSS URL/key，不自动截断历史。检索规划如需模型则走同一 Model/预算。
4. 模型出站前精确计数或经验证保守上界，系统、协议、历史、证据、附件全计；输入 <= inputLimit 且输入+maxOutput<=contextLimit，发送 max output 参数；计数不可用失败关闭。提供当前路径 ContextMeter 与单答 Token 投影，未知/缓存子集。
5. 按 [运行时](runtime-dependencies-contract.md) 实现 sources→delta→terminal 的 PG 批次、水位、不可变完成凭证、Redis 提交后唤醒、SSE 快照/每批鉴权/背压/重连/跨实例。01 mutation/read 端口负责 session/answer 状态，不跨表直写。SSE 连接关闭不取消任务，软删水位阻止旧数据泄露。模型失败保留已提交片段，自动重试仅安全窗口；手动重生成由 01 受理。
6. 提供统一 ModelUsagePort（实际调用事实）给 04，区分 prepared、已授权未确认发送、实际发送未知、真实重试、已知/未知用量；不把调用输入正文进入统计。模型调用 trace 仅受限元数据/必要追溯。配置/消息注册、生产凭据不进 Git。
 
独立验收：真实隔离 PG/MQ/Redis/ES + Fake 01/02/04/provider，证明提交后投递（停恢复扫描）、阶段重复/迟到无副作用、授权/reset/cancel/sendBefore 边界、失败/重试、空证据/依赖故障、最终图文 Token 上限、同批重放/缺口/提交未知、完成凭证跨实例恢复、SSE 订阅/重连/撤权/删除水位/慢客户端；真实百炼测试隔离运行，核对生成/重排/查询 Embedding、实际 Token/缓存、原文引用与模型请求。纯后端 PR 无 UI；05 验真实协作链。不得以 mock 成功宣称模型已上线。
