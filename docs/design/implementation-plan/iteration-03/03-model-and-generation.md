# I03-03 Model、RAG 编排、生成执行及 SSE 服务端

负责人：袁尚峰 @iy88。拥有 model、QA generation executor、流持久化和 QA-03、共享契约/装配；不做 #111。以 #114 合入后的 I02 Embedding／索引为基线：当前 search_vector_snapshot 有文本/locator，SearchIndex 返回 hit ID/score，课程 search API 聚合课程。因此只补内部细粒度 evidence 读取/复核，不再建 RAG 检索系统。复用现有 model_attempt、ModelBudgetPort 与费用计算。Embedding／Rerank 按输入费率处理供应商实报用量；生成按 (输入 − 缓存命中) × 输入费率 + 输出 × 输出费率 + 缓存命中 × 命中费率结算。费率以每百万 Token 的 credits 表示，使用授权快照；总量缺失保留未知，缓存命中不重复收费。

1. 在最终 I02 SHA 封板共享接口、OpenAPI/TS、schema/fixtures、路由/props、MQ/env；先提供 Fake provider/QA/attachment/budget 合同测试，不等待其他实现。
2. 统一 ModelProvider（现有 adapter-llm SDK 能力）GENERATION/RERANK/EMBEDDING，按模型配置/能力，任务/子项/attempt、受理去重、执行代次、提交后事件、超时/失败/真实用量；沿用 Embedding 共享准入及 #112 预算，不重复出站/统计。新增模型供应商限流和出站一次授权，事务外取许可、事务内原子预算及 attempt、提交确认后期限内实际调用；送达不明不自动重发。
3. QA 多阶段编排。读 01 固定路径，供模历史只取成功回答 `content` 原文，默认不带入 `thinking` 或失败片段。默认 Rewrite 关闭，沿原问题召回且不调用规划模型；每轮开启 Rewrite 后走有界异步 PLAN，按原问题、获准入口和有效历史消解指代或拆问。安全回退沿用原问题并记录原因，未发供应商时不得产生调用/输出/用量；权限、额度及依赖故障按各自失败语义处理。LLM 回答与实际 PLAN 分别按真实 callId 追溯，保存逐次有序有效输入消息、返回原文与可用元数据（D3）；真实重试是新 attempt，retryOfCallId 指向上次实际调用。BM25+kNN 对 PG 活动 scope 查询，按 chunkKey/scope 去重，资格复核，PG 快照取正文/locator，真实 Reranker 选择前四证据并按证据覆盖/图文预算组织。02 提供获准媒体、附件解析并携带 objectId 来源；无证据明确通用知识/不足，引用只能绑定本轮实际发送证据。不得使用课程聚合排名或搜索分页缓存作为证据。最终请求依次发送课笺 system、有效历史、独立的应用 context 和真实用户原问题；系统模板、应用上下文、规划请求与真实问题边界不混合，供应商角色替换/占位后保存实际有效输入及来源。context 按课程入口、检索证据和获准附件构造，原始资料指令作为数据处理。不传 OSS URL/key，不自动截断历史。检索规划如需模型则走同一 Model/预算。调用记录不保存任何图片/文件字节、Base64、data URI、SDK 请求包或对象签名（D4），只存有序 domain+objectId 引用与来源位置；对象引用不延长 TTL、不产生读取权。Embedding/Reranker 长期仅保留调用元数据，向量/候选/得分仅在执行与恢复需要时保留，终态且后继不再需要后清理，不删除 I02 向量快照/已发送依据/授权记录（D5）。
4. 模型出站前精确计数或经验证保守上界，系统、协议、历史、证据、附件全计；按冻结档位检查输入上限，输入、当次输出上限和供应商偏差之和不得超过总上下文，向模型传入当次输出上限；计数不可用失败关闭。提供当前路径 ContextMeter 与单答 Token 投影，未知/缓存子集。
5. 按 [运行时](runtime-dependencies-contract.md) 实现 sources→（THINKING/CONTENT 两通道 delta）→terminal 的 PG 批次、水位、不可变完成凭证、Redis 提交后唤醒、SSE 快照/每批鉴权/背压/重连/跨实例。回答原文和模型思考分别只保留一份，绑定回答版本；delta 固定 `{answerVersionId,channel,textAppend}`，无 partId/kind/markdownAppend；sources 在首个 delta 前给出完整已发送依据及相对上一完整回答的增删版本，finalCitations 仅为有效引用子集，稀疏 ordinal 稳定 1-based。仅重放当前双通道格式。01 mutation/read 端口负责 session/answer 状态，不跨表直写。SSE 连接关闭不取消任务，软删水位阻止旧数据泄露。模型失败保留已提交思考/正文前缀，自动重试仅安全窗口；手动重生成由 01 受理。
6. 提供统一 ModelUsagePort（实际调用事实）给 04，区分 prepared、已授权未确认发送、实际发送未知、真实重试、已知/未知用量；不把调用输入正文进入统计。模型调用 trace 仅受限元数据/必要追溯。配置/消息注册、生产凭据不进 Git。
 
独立验收：真实隔离 PG/MQ/Redis/ES + Fake 01/02/04/provider，证明提交后投递（停恢复扫描）、阶段重复/迟到无副作用、授权/reset/cancel/sendBefore 边界、失败/重试、空证据/依赖故障、最终图文 Token 上限、同批重放/缺口/提交未知、完成凭证跨实例恢复、SSE 订阅/重连/撤权/删除水位/慢客户端；真实百炼测试隔离运行，核对生成/重排/查询 Embedding、实际 Token/缓存、原文引用与模型请求。本切片负责公共契约、生成执行和流，#122 工作区消费相同契约，05 验真实协作链。不得以 mock 成功宣称模型已上线。

### PR #123 生成执行调整

- V10 基线定义冻结的请求选项、有效选项与配置指纹、回答级引用编号与依据，以及异步 PLAN 阶段。请求可省略支持默认的选项，受理方解析后在写入时显式提供整组选项和指纹。生成阶段先验证冻结版本和账本准入，再出站调用。配置变化后不以新参数执行已有活动任务。对于旧的 PROVIDER_DEFAULT 和 OFF，校验 v1 模型、模板与配置指纹。原 32768/28672/4096 配置在窗口扩大后仍按旧限制恢复，其他不匹配配置及依赖旧预算的 v1 显式推理任务按配置变更拒绝。
- 生成选项 v2 默认中档。按[百炼 DashScope 参数说明](https://help.aliyun.com/zh/model-studio/qwen-api-via-dashscope)，仅已验证的 `qwen3.8-flash` 开放四档。OFF 发送 `enable_thinking=false` 并省略 `reasoning_effort`，LOW、MEDIUM、HIGH 发送 `enable_thinking=true`，力度依次为 `low`、`medium`、`xhigh`。SDK 2.23.8 通过多模态请求的通用参数传入力度，不发送 `thinking_budget`。历史 PROVIDER_DEFAULT 保留原有省略语义。
- 开启显式推理时使用 `max_completion_tokens` 限制思考和正文总量，出站上限为 `min(LLM_MAX_OUTPUT_TOKENS, 总上下文 − 完整输入上界 − 10)`。额度预占包含最多 10 Token 的供应商偏差。关闭思考及历史默认沿用 `max_tokens`。查询改写默认关闭，开启时规划仍独立控制思考开关、时间和 Token 上限。只计入供应商可信用量；模型思考仅接收供应商明确返回的相应输出、缺失为 null，不造摘要、不从正文猜测，查询改写内部输出与学生界面隔离。
- 多查询召回保留查询与渠道来源，融合和资格复核后重排，按事实覆盖选择发送证据。配置统一从后端环境加载。默认 `qwen3.7-text-rerank` 预选阈值 `QA_RERANK_MIN_SCORE=0.60`，历史向量增强默认关闭。详见[真实重排预选摘要](../../../../experiments/qa-rerank-pilot/README.md)和[多轮对照工具](../../../../experiments/qa-retrieval/README.md)。
- 独立 `[cite:1,2]` 行绑定紧邻前段，过滤本轮证据范围外的编号；允许稀疏编号且按回答版本冻结。SSE 在首 delta 前发送依据比较，引用实际绑定后写入回答级编号；`sourceSummaries` 保留全部实际发送证据，`finalCitations` 仅为正文合法引用子集。引用编号按各自回答版本解释。

### 表格检索与引用复验

投影规则 `text2` 对同一冻结文件、同一工作表中的数据格附加带坐标的第一行同列文本和本行 A 列文本。上下文只使用有界的已提取文本，保留原单元格定位、分块键与源字符范围。可用空间不足时保留原文。用教学数据复验时，核对 `observations.xlsx` 第 5 行的时刻与三列气温，分别开关查询改写，检查能否区分不同时刻同一列的数值。

生成前按资料、版本和文件的组合批量取得文件名，写入同一份来源帧及回答引用。读取会话和重连续传时按当前公开绑定、版本及原文件重新判断可用性。此时不签名也不记访问。实际打开时再次校验本人权限与精确来源，PDF 原页跳转使用已冻结的文件名与页码。
