# I03 公共 HTTP、业务与组件契约

[QA-01—14](../../detailed-design/interfaces/问答与历史.md)、[A-29—32](../../detailed-design/interfaces/账号与身份.md#a-29-账户额度详情)、[反馈](../../detailed-design/interfaces/反馈处理.md)和[学习统计](../../detailed-design/interfaces/学习统计.md)共用 I02 的 JSON 错误格式、Session、CSRF、同源和分页规则。D1—D7 规定 I03 的业务字段和处理顺序。

路径相对 `/api/v1`。私有响应设置 `no-store`。匿名访问返回 401，权限不足返回 403，本人范围外或未知对象返回 404，依赖状态无法确认时返回 503。服务端根据会话与业务记录确定操作者、角色、对象键和成本。ID 使用 UUID 字符串，时间采用 RFC 3339，游标与修订号使用十进制字符串。计数取非负值，未知值记为 `null`，空集合记为 `[]`。

## D1—D7 替换的旧约定

| 决定 | 被替换的旧约定 | 现行冻结约定 |
|---|---|---|
| D1 | “续作可跳过失效附件”“成功终态再复核来源”；把新选失效附件也归档，或让清空/替换附件绕过原依赖 | 保持 BR-48 方案 A。到期或确证缺失使临时附件不可用。只有本次续作所用的**历史依赖**（完整路径、目标原问题及原回答的实际送入依据、原绑定附件，包括编辑前的附件）失效时，整会话同事务归档、保留本人历史并返回 409 SESSION_ARCHIVED；首次新选的失效附件只拒绝本次输入，不单独归档无关历史。临时故障 503，不归档。清空或替换附件、残留解析缓存均不能绕过历史校验。已准入请求按 DEC-118 冻结，成功终态不重新判定来源。 |
| D2 | 回答正文以 `parts[]`（REASONING_SUMMARY/MATERIAL/GENERAL/NOTICE）分段持久化；SSE delta 使用 `partId/kind/markdownAppend/citationIds`；“思考摘要”另算一套公开文本 | 正文与模型思考各只保留一份原文并绑定回答版本。Assistant 消息固定字段为 `thinking: string\|null`（缺失为 null，不造空串摘要）与 `content: string`（始终字符串，可空前缀）；delta 固定为 `{answerVersionId, channel:"THINKING"\|"CONTENT", textAppend}`。前端从原文派生 Markdown、引用角标、资料/通用提示、标签与折叠状态，不保存第二套段落/HTML。业务 NOTICE 与模型原文分开，不写入供模历史。 |
| D3 | Query Rewrite 只作可选内部规划，规划/生成调用记录混在同一次生成，失败回退可能虚增调用；重试只记在原调用下 | LLM 回答与实际执行的 Query Rewrite 分开追溯。每次实际调用保留自己的 `callId`（真实 `model_attempt.call_id`）、阶段、有序有效输入消息 ID、输出消息绑定、可用元数据与用量；真实重试是新 attempt，`retryOfCallId` 指向上一次实际调用。关闭改写或本地回退且未发供应商时不得新增调用记录或伪装输出。 |
| D4 | 调用记录以附件 ID、输入类型、摘要或 SDK 请求快照关联，可能存原始字节/Base64/data URI/签名 | 历史调用记录不保存任何二进制附件（含图片、直传文件、PDF/Office 派生图）。只保存有序对象引用：`objectId` 加来源域、版本/文件/定位与内容位置。允许原件和派生物到期后字节不可还原；引用不延长 TTL、不授予读取权。实际送入模型的文本上下文仍随调用保存，系统模板/应用上下文/规划/用户问题边界分开；禁止持久化请求序列化包、图像 data URI 或 OSS 签名/对象键。 |
| D5 | Embedding/Reranker 的 `result_payload`（向量、候选、得分）与调用结果长期混存或随业务留存不清理 | Embedding 与 Reranker 长期仅保留调用元数据（费用、Token、模型、来源用途、时间、状态、attempt、失败原因）。必要向量/候选/得分只在执行与故障恢复需要时保存在工作区，终态确认后继消费与恢复不再需要后以受控事务清理。不得误删 I02 `search_vector_snapshot`、已发送依据或问答授权/反馈所需来源记录。 |
| D6 | 外部依赖验证 | CI 使用测试替身。集成人通过程序受控加载隔离配置，以合成样例验证 OSS 和百炼，按本次对象清单清理并留存脱敏结果。 |
| D7 | A-32 SELECTED 仅传 `accountIds[]`，不能识别期间账号或全局 reset，以通用 rowVersion 猜测冲突 | A-32 SELECTED 改为带基线的 `selectedAccounts[{accountId, expectedAccountResetEpoch}]` + `expectedPolicyRevision` + `expectedGlobalResetEpoch`；管理员列表/详情与 A-29 提供同一读视图的策略 revision、全局 epoch 与有效账号 reset epoch。任一选中账号被重置、全量重置或策略变更使旧选择整批 409 拒绝；正常消费、窗口到期、启停、学生/教师适用角色互转不使选择过期。ALL 与 A-31 原有语义保留。 |

## HTTP 清单（唯一实现归属）

| ID | method/path | owner | 输入 / 成功 |
|---|---|---|---|
| QA-14 | GET /qa/capabilities | 01 | 登录后返回 `{configVersion,generationOptionsCapabilities,attachmentLimits:{maxCount,maxBytes}}`。`configVersion` 是生效的生成选项、附件限制和可选秘密引用版本的 SHA-256 摘要，以 64 个小写十六进制字符返回。读取不创建会话 |
| QA-01 | POST /qa/sessions | 01 | origin + courseId?/sectionId?/materialVersionId?（按入口必填，禁止无关字段）；201 SessionSnapshot；来源服务核验 |
| QA-02 | POST /qa/sessions/{sessionId}/generations | 01 | GenerationRequest → 202 GenerationAccepted。已确认写事务回滚的死锁或序列化冲突最多重试一次；耗尽或等待中断返回 503 `TRANSACTION_RETRY_EXHAUSTED` |
| QA-03 | GET /qa/sessions/{sessionId}/events | 03 | 业务端传 `X-QA-Stream-Mode: incremental`，省略模式时兼容快照订阅。可选 `Last-Event-ID` 为非负十进制序号。成功返回 200 text/event-stream，非法模式或序号返回 400 |
| QA-04 | GET /qa/sessions | 01 | page/size 按公共契约；200 本人非删除且已有提问列表，lastActivityAt/id 降序 |
| QA-05 | GET /qa/sessions/{sessionId} | 01 | answerVersionId?；200 返回至多 20 轮，首问的 parentMessageId 非空时用作上一页的 answerVersionId |
| QA-06 | PUT /qa/sessions/{sessionId}/active-answer | 01 | answerVersionId, expectedHistoryRevision；200 snapshot |
| QA-07 | DELETE /qa/sessions/{sessionId} | 01 | 204 + 既有恢复操作头；活动生成 409 |
| QA-08 | GET /qa/sessions/{sessionId}/answers/{answerVersionId}/citations/{citationId}/open?visitId=… | 02 | 只用冻结 locator 及当前授权；签发成功并提交 MATERIAL 访问事实后返回 302；失效 409 SOURCE_UNAVAILABLE；同键异目标 409 |
| QA-09 | 应用内证据接口 | 01 | 仅当前授权反馈处理方读取最小绑定证据（见下） |
| QA-10 | POST /qa/sessions/{sessionId}/attachments/uploads | 02 | requestId, filename, fileSpec{mediaType,sizeBytes,checksumAlgorithm,checksum}；201 uploadId,putUrl,requiredHeaders,uploadExpiresAt |
| QA-11 | POST /qa/sessions/{sessionId}/attachments/uploads/{uploadId}/confirm | 02 | 复核实际对象；200 AttachmentView；重复同结果 |
| QA-12 | GET /qa/sessions/{sessionId}/attachments/{attachmentId}/open | 02 | 302 短签；410 ATTACHMENT_EXPIRED 或 ATTACHMENT_MISSING；存储未知 503；他人 404 |
| QA-13 | DELETE /qa/sessions/{sessionId}/messages/{messageId} | 01 | expectedHistoryRevision 查询参数；200 snapshot，已删重放不推进修订；恢复字段见快照 |
| A-13／A-14（扩展） | GET /admin/accounts、GET /admin/accounts/{accountId} | 04 | 保留基础账号字段，增加额度摘要及策略 revision、全局 reset epoch、有效账号 reset epoch；A-13 增额度筛选及稳定排序，复用分页上限 |
| A-14 头像 | GET /admin/accounts/{accountId}/avatar | 04 | 管理员读取指定账号的当前头像，返回短期地址及失效时间 |
| A-29 | GET /admin/accounts/{accountId}/llm-quota | 04 | 200 现有 D0 全字段，`accountResetEpoch >= 1` 与 A-13/A-14 同口径 |
| A-30 | GET /admin/llm-quota-policy | 04 | 200 policy/revision/epoch |
| A-31 | PUT /admin/llm-quota-policy | 04 | two limits, expectedRevision, reason；Idempotency-Key；200 `{policy,globalResetEpoch,effectiveAt}`；policy 沿用 A-30，两个 globalResetEpoch 均为本次提交后的代次。pricingVersion 只读，请求含未声明字段返回 400 INVALID_REQUEST |
| A-32 | POST /admin/llm-quota-resets | 04 | SELECTED 按 D7 传 selectedAccounts + expectedPolicyRevision + expectedGlobalResetEpoch + reason；ALL 保留 confirmation=RESET_ALL_USERS + expectedPolicyRevision + reason；Idempotency-Key；200 reset receipt |
| 本人额度（I02 既有） | GET /account/llm-quota | 04 | 200 MyLlmQuotaView，供账号设置与问答工作区复用 |
| FB-01–09 | 沿现有 feedbacks / feedback-inbox 路径 | 04 | 增 answer/citation target；原 I02 类型不变 |
| FB-06 改派候选人 | GET /feedbacks/{feedbackId}/assignment-candidates | 04 | 管理员查询当前合格维护人。问答反馈的管理员候选人由 A-13 提供 |
| ST-05–07 | 沿现有 admin/statistics / admin/llm-calls[/summary] | 04 | 提问事实与真实三种模型操作；按 provider、model、purpose、outcome 筛选。汇总、模型分组和可选日桶均含 `cacheHitInputTokens` 与 `authorizedUnsentCount`；分页和计数规则见 [ST-06/07](../../detailed-design/interfaces/学习统计.md#st-06-llm-调用汇总) |

问答请求由 QA 接口受理，模型与检索在应用内执行。QA-09 为应用内证据读取接口。A-31/A-32 管理员 Session/CSRF，幂等键作用域与 D0 一致。除 A-32 SELECTED 的选中账号不存在/不再适用按 D7 返回 409 ACCOUNT_SELECTION_STALE 外，A-29/A-14 路径对象不存在返回 404。QA-08 沿用 I02 正式打开的 visitId 规则：每次主动打开生成新 ID，同次重试复用，缺省由服务端生成。按账号与 visitId 去重，每次重放重新鉴权，同键异目标 409。拒绝或签发失败不登记；浏览器跟随 Location，不调用 M-20。QA-12 临时附件不计学习资料访问。

## 会话与发送

Origin = DIRECT | COURSE | SECTION | MATERIAL | PRACTICE。练习入口传 courseId、practiceVersionId 及按需提供的 sectionId、questionIndex。按 [Q-11](../../decisions/questions/Q-11-课程与小节练习.md) 核对当前试卷及题目，冻结无答案题面和课程发布身份。DIRECT 无课程限定，其他入口服务端核验并冻结来源快照；后续不允许修改原归属。无题空会话不出历史列表。QA-01 仅在进入工作区实际需要会话 ID（发送或上传）时创建；同一页面并发动作共用创建请求，失败可重试；无题空会话清理策略不作为本轮业务新增。生成版本、原问题与纯附件占位文本分别记录，不对用户原问题做破坏性 trim 或换行归一化；去重哈希规范化与原文分离。

GenerationRequest 为判别联合，各操作可独立携带 `options`：
- ASK {requestId,operation:"ASK",text?,attachmentIds?,base:{tailAnswerVersionId|null,historyRevision}}；文本非空或已确认有效附件至少一项。
- EDIT {requestId,operation:"EDIT",targetMessageId,text,attachmentIds?}；目标为本人用户版本；省略附件继承原集合，[] 清空；原问题已有依赖仍纳入历史校验。
- REGENERATE {requestId,operation:"REGENERATE",targetMessageId}；目标为未删终态回答；手动失败重试走此操作。
- options {queryRewriteEnabled?,thinkingLevel?}。查询改写默认关闭。新请求省略思考强度时，保留 requested.thinkingLevel 为 null，effective.thinkingLevel 为 MEDIUM。可选档位为 OFF、LOW、MEDIUM、HIGH，按 QA-14 公布的能力选择。模型不支持解析后的档位时返回 422 QA_MODEL_OPTION_UNSUPPORTED。选项只影响下一次提问、编辑或重新生成。同键重放使用原请求冻结的选项。新 `requestId` 的重新生成按本次 `options` 解析，目标回答保留自己的选项快照。仅支持当前 v2 格式。
- 202 `{questionVersionId,answerVersionId,historyRevision,requestId,sync:"CURRENT"|"REFRESH_REQUIRED",streamUrl,generationOptions,snapshot?}`。首次受理与同键重放都返回原请求冻结的 `generationOptions`（`requested`、`effective`、`version`）。同会话 requestId + 规范负载 hash 重放返回原 IDs/当前同步视图；异负载 409 REQUEST_ID_REUSED。先去重再判忙；已删除结果不复活（404）。普通 ASK 旧路径/修订仍在服务端当前完整路径后追加并返回 REFRESH_REQUIRED；客户端不得再次发送。引用本人已删 tail 时 409 HISTORY_CHANGED。分支操作返回新路径快照。单活动生成槽覆盖排队、运行和等待重试；冲突 409 GENERATION_IN_PROGRESS。EDIT/REGENERATE 原祖先路径固定；删除只删用户目标及全部后代，不删同级；过期修订 409 HISTORY_CHANGED，助手消息删除 422。
- 续作前先区分首次新选附件与历史依赖：新选附件未确认、他人/跨会话不可见按 404，过期返回 410 ATTACHMENT_EXPIRED、确证缺失返回 410 ATTACHMENT_MISSING，规格非法 422 INVALID_REQUEST，存储未知 503；均不修改会话归档状态、不创建版本/任务/预算。历史依赖（完整路径、目标原问题及原回答，包括编辑前的原附件和实际送入但未被正文引用的依据）任一已被替代、撤下、确证缺失或临时附件过期 → 同事务归档、修订/事件推进，409 SESSION_ARCHIVED + snapshot，无新消息/任务/预算；未知故障 503，不归档。读历史/有效原文继续可用；归档禁止生成/编辑/切换写/新问答反馈，删除整会话仍按保留规则。软删除不撤销先绑定的合法反馈证据。已准入请求按 DEC-118 冻结，不在成功终态复核来源。
- 422 QA_CONTEXT_LIMIT_EXCEEDED（可在受理前确定）；503 QA_CONTEXT_COUNT_UNAVAILABLE；受理后才发现走失败终态。429 MODEL_BUDGET_EXCEEDED（Retry-After 对应耗尽窗）；429 MODEL_BUDGET_CONCURRENCY_LIMITED（非窗口到期承诺）；已受理后走终态失败码。供应商限流与用户额度不可混淆。

## 共享响应与唯一原文字段

SessionSnapshot {sessionId,generatedTitle?,origin:{type,courseId?,sectionId?,materialVersionId?,titleSnapshots},historyRevision,throughSeq,tailAnswerVersionId|null,activeGeneration:{answerVersionId,state}|null,archivedAt|null,archiveReason|null,recoveryOperationId?,recoveryConfirmation?,messages[],sourceSummaries[],contextUsage,siblings[],generationOptionsCapabilities}。messages: User{messageId,parentMessageId|null,role:"USER",text,attachments[],createdAt} 或 Assistant{messageId,parentMessageId,role:"ASSISTANT",status,thinking:string|null,content:string,queryTokenUsage,createdAt,endedAt?,failureCode?,generationOptions}。Assistant **不再有 parts[]**；两套原文字段必须同时存在：`thinking` 缺失为 null，`content` 始终字符串；生成中只返回已提交前缀，失败保留已提交思考与正文。回答 status QUEUED/RUNNING/COMPLETED/FAILED；等待重试仍处理中。siblings{messageId,siblingIds[],selectedIndex} 按版本序升序，仅未删除。列表项 {sessionId,title,origin,lastActivityAt,activeGeneration?,archivedAt?}；title 优先显示仍绑定首题的模型短标题。首轮回答成功时同事务登记标题任务，Worker 经 `QA_TITLE` 独立预占、结算并记录原文。尚无结果、任务失败或原首题失效时回退到当前首题的安全纯文本摘要（最多 60 Unicode 码点，纯附件用首文件名）；不新增改名 API。generationOptions 提供 requested、effective 和 version；快照 generationOptionsCapabilities 提供 Rewrite 默认与已验证 Thinking 档位。

AttachmentView {attachmentId,filename,mediaType,sizeBytes,expiresAt|null,availability:AVAILABLE|EXPIRED|MISSING}。仅使用 OSS 报告的生命周期到期时间，未知时留空。签名异常、空签名和未知存储故障返回 503，可重试。仅到期、撤销或确证缺失返回 410。到期或撤销为 EXPIRED，确证原件缺失为 MISSING 并返回 ATTACHMENT_MISSING，临时存储故障不改写为 EXPIRED。

CitationView {citationId,answerVersionId,materialId,materialVersionId,materialFileId,titleSnapshot,fileNameSnapshot,courseTitleSnapshot?,locators:[{unitRef,start?,end?}],availability:AVAILABLE|UNAVAILABLE|UNKNOWN,ordinal}；`ordinal` 是本轮实际发送证据在模型输入中的 1-based 编号，允许稀疏（例如 1、3），同一回答内唯一且稳定。打开按实际权威资格，不在响应提供长期 URL 或裸对象键。`sourceSummaries` 列出这些已发送依据；证据摘录或图预览如需呈现须按当前资格获取，不能仅靠历史来源快照暴露资料正文。引用面板展示来源文件、定位和可用状态。点击「打开资料」后，系统重新校验资格，再跳转到原件。

**引用位置。** 按 [Q-07](../../decisions/questions/Q-07-问答句末引用位置.md) 和[问答与历史接口](../../detailed-design/interfaces/问答与历史.md)，独立行标记绑定前一段。顶层普通正文行尾的单个标记可放在中英文句号、问号或感叹号前后，如 `正文 [cite:1]。` 和 `正文。[cite:1]`。服务端和双端按完整 Markdown 判断标记归属。引用块和列表续行保留字面标记，脱离这些结构后的普通正文恢复识别。展示保留句末标点，复制与存储保留原文。

**依据与引用分离。** 回答版本持久化三个不同口径：①来源版本集合（实际送入模型的材料版本/依据，含未被正文引用的依据）；②已发送证据清单（`sourceSummaries[]`，含稳定 1-based ordinal、定位与不可变元数据）；③实际正文引用（仅正文中合法 `[cite:n]` 标记与本轮已发送编号的交集）。`finalCitations[]` 只投影③，是已发送证据的真子集/子集，不能覆盖①或②。服务端按原文计算合法编号集合并做归属/授权，不信任客户端自报已引用，不从 URL 授权。管理端、问答历史、只读反馈证据共用同一渲染器与安全 Markdown 路径；思考不属于反馈证据。

```json
{
  "messageId": "30000000-0000-4000-8000-000000000001",
  "parentMessageId": "20000000-0000-4000-8000-000000000001",
  "role": "ASSISTANT",
  "status": "COMPLETED",
  "thinking": "模型本次返回的思考文本",
  "content": "频谱分解见课程讲义。\n[cite:3]\n\n补充说明。",
  "queryTokenUsage": {"inputTokens":30,"outputTokens":12,"cacheHitInputTokens":4,"inputStatus":"KNOWN","outputStatus":"KNOWN","cacheHitStatus":"KNOWN"},
  "createdAt": "2026-12-19T00:00:00Z",
  "endedAt": "2026-12-19T00:00:05Z",
  "failureCode": null,
  "generationOptions": {
    "requested": {"queryRewriteEnabled": false, "thinkingLevel": null},
    "effective": {"queryRewriteEnabled": false, "thinkingLevel": "MEDIUM"},
    "version": "qa-generation-options-v2"
  }
}
```

QueryTokenUsage {inputTokens|null,outputTokens|null,cacheHitInputTokens|null,inputStatus,outputStatus,cacheHitStatus}，每字段 PENDING|KNOWN|PARTIAL|UNKNOWN；缓存命中是输入子集。ContextUsage {usedInputTokens|null,contextLimitTokens|null,effectiveInputLimitTokens|null,nonThinkingInputLimitTokens?|null,remainingInputTokens|null,maxOutputTokens|null,countKind:EXACT|UPPER_BOUND|UNAVAILABLE}。

- 上下文圆环仅在 `countKind=EXACT` 且用量有效时显示 `usedInputTokens / contextLimitTokens`。使用当前分支末端成功回答的唯一生成回执，按生成时的思考设置取 `total_tokens`（关闭）或 `total_tokens - reasoning_tokens`（开启）。切换输入档位不改变历史占比。缺少真实回执时显示用量缺失，不用预估值或零填补。
- `effectiveInputLimitTokens` 与 `nonThinkingInputLimitTokens` 分别用于开启和关闭思考时的发送预算。关闭思考时若缺少 `nonThinkingInputLimitTokens`，仍用 `effectiveInputLimitTokens`。可精确计量时，快照按开启思考的上限计算 `remainingInputTokens = max(0, effectiveInputLimitTokens - usedInputTokens)`。最终请求保留所选路径各轮已发送的依据和有效附件，追加本轮输入，再连同协议开销一起检查上限。输出上限按配置与可用空间收紧。禁止压缩、截断或摘要替代。

**QA-09 最小投影 ReadOnlyEvidence**：{contentAuthorized:boolean,evidenceCount:int,questionVersionId,answerVersionId,citationIds:[UUID],questionText:string,answerContent:string,citations:[CitationView]}。只含提交时绑定范围内的原问题、回答正文（`answerContent`，强制不含 `thinking`）及绑定引用元数据；`citationIds` 与 `citations` 只保留绑定交集，`answerContent` 是原始 Markdown 字符串并由共同渲染器解析。禁止返回思考、规划输出、系统/应用上下文、未绑定引用、完整供模历史或其他分支；未接手管理员只拿阶段/类型/处理摘要，无正文。撤销或改派后按当前处理资格 403/404，不泄露对象存在性。

**A-13／A-14 读视图与 D7 基线**：AdminAccountView（列表项与详情同形）在保留基础账号字段和 `quotaSummary` 外，必须包含顶层 `policyRevision: integer>=1`、`globalResetEpoch: integer>=1`、`accountResetEpoch: integer>=1`（每账号有效 reset 代次）。三字段与 A-29 同一数据库一致性快照、同一投影口径；无 `account_llm_quota_state` 行时不插行、不启动窗口，按初始化语义投影 `accountResetEpoch=1`。列表分页每项来自同一策略/epoch 读视图，跨页勾选固定首次勾选时读到的全局基线与每账号基线；后台刷新不得静默替换已确认选择。

## A-32 SELECTED 基线契约（D7）

`SELECTED` 请求仅允许以下字段，`accountIds` 旧字段不再接受；`ALL` 与 A-31 保持原契约：

```json
{
  "scope": "SELECTED",
  "selectedAccounts": [
    {"accountId": "90000000-0000-4000-8000-000000000002", "expectedAccountResetEpoch": 2},
    {"accountId": "90000000-0000-4000-8000-000000000003", "expectedAccountResetEpoch": 5}
  ],
  "expectedPolicyRevision": 3,
  "expectedGlobalResetEpoch": 8,
  "reason": "教学额度调整"
}
```

- 校验：`scope=SELECTED`；`selectedAccounts` 为 1—100 个对象，`accountId` UUID 不重复，`expectedAccountResetEpoch` 为 >=1 整数；`expectedPolicyRevision`、`expectedGlobalResetEpoch` 均 >=1 整数；`reason` 非空；禁止 `confirmation`、`accountIds` 或未知字段。缺失代次、重复 ID、旧版仅传 `accountIds` 均 422 `INPUT_INVALID`（`details.fields` 指出字段），不执行重置。`ALL` 保留 {scope:"ALL",expectedPolicyRevision,reason,confirmation:"RESET_ALL_USERS"}，缺确认词/原因 422 `QUOTA_RESET_CONFIRMATION_REQUIRED`，不遍历用户、只递增 `globalResetEpoch`。
- 幂等键与指纹：沿用管理员 Session/CSRF、`Idempotency-Key`（actor+operation=RESET+key 作用域，持久保留 24 小时以上并以现有命令表为准）。规范指纹包含按 `accountId` 稳定排序后的 `(accountId, expectedAccountResetEpoch)` 对、`expectedPolicyRevision`、`expectedGlobalResetEpoch`、`scope`、`reason`（ALL 含 confirmation）；鉴权后、事务校验前先查同键同负载的已提交回执并原样返回，不受后续代次变化影响；同键异负载 409 `IDEMPOTENCY_CONFLICT`（沿用账号模块现有码），不得改写原回执。
- 锁与复核：先按现有额度锁序取策略行共享锁（ALL 用排他锁），校验策略 revision；再按稳定 `accountId` 顺序锁定账号额度状态并复核资格与基线。策略 revision 不符 409 `QUOTA_POLICY_REVISION_CONFLICT`（details.currentRevision）。全局 epoch 变化、任一选中账号有效 `accountResetEpoch` 与请求不符、账号消失、账号为 ADMIN/不再适用，均返回 409 `ACCOUNT_SELECTION_STALE`（只给通用提示与刷新入口，不逐账号暴露不存在性），整批无重置、无成功审计、无部分提交。不得用会随消费/开窗变化的 `rowVersion` 作为选择基线。
- 允许变化：正常消费、预留/结算、窗口到期或换窗、账号合法停用/启用、学生与教师间适用角色转换不改变有效 `accountResetEpoch`，不得触发误拒绝。仅另一无关账号 C 变化时，甲对 A、B 的提交在其余基线满足时允许通过。
- 事务与响应：全部通过才在单事务重置所选账号双窗为 0/空/欠额 0，每人 `accountResetEpoch+1`，保留历史与原启停/角色/资格；`globalResetEpoch` 对 SELECTED 不变。200 `{resetId,scope:"SELECTED",affectedAccounts:selectedAccounts.length,globalResetEpoch,accountResetEpochs:{accountId:newEpoch},effectiveAt}`；all 字段为同一提交时刻。ALL 的 `affectedAccounts` 可空，语义同前。审计记录使用同 `resetId`/`batchId`，失败回滚不留成功审计。
- 冲突交互：409 时前端提示“整批未生效”，提供刷新入口；刷新后展示最新列表/策略/代次并要求管理员重新确认且使用**新幂等键**。禁止自动续交。成功响应丢失时用原键和原负载重试取回原回执。同窗/跨窗/策略变更与出站授权并发仍按既有提交顺序语义。

```json
{
  "resetId": "92000000-0000-4000-8000-000000000001",
  "scope": "SELECTED",
  "affectedAccounts": 2,
  "globalResetEpoch": 8,
  "accountResetEpochs": {
    "90000000-0000-4000-8000-000000000002": 3,
    "90000000-0000-4000-8000-000000000003": 6
  },
  "effectiveAt": "2026-12-19T00:00:00Z"
}
```

## 调用追溯、对象引用与反馈投影类型

以下为跨模块冻结形状，具体 Java record/TS 生成类型与端口签名见 [跨切片契约](cross-slice-contracts.md) 与 [存储契约](storage-contract.md)：

- **真实调用与输出绑定**：`QaLlmCall{callId:UUID, generationId:UUID?, answerVersionId:UUID?, purpose:QA_PLAN|QA_GENERATION|QA_TITLE, provider, model, stage, pricingVersion, outboundState:PREPARED|AUTHORIZED|SENT, outcome:PREPARED|SUCCEEDED|FAILED|UNKNOWN, startedAt, sentAt?, endedAt?, providerRequestId?, failureCode?, retryOfCallId?, outputMessageId:UUID?, outputState:NONE|PARTIAL|COMPLETE, inputMessageIds:[UUID], usage:QaLlmUsage?, objectRefs:[QaLlmObjectRef]}`。`callId` 必须等于真实 `model_attempt.call_id`，不得以 generationId/requestId/streamAttemptId 代替；只有 `qa_llm_call.call_id` 可作 `model_attempt(call_id)` 外键，`qa_generation.stream_attempt_id`（逻辑流生产者 UUID）、`qa_stream_batch.attempt_id`、`model_completion_receipt.attempt_id` 均非实际 callId，绝对禁止外键绑 `model_attempt`。`outputMessageId` 是指向唯一原文消息的指针，不复制正文。`NONE` 时 `outputMessageId=null`；`PARTIAL/COMPLETE` 时才绑定。未发起的 Rewrite/回退没有 call 行、没有伪造输出/用量；实际重试是新 `callId` 且 `retryOfCallId` 指向上一次实际发送的调用。`QA_PLAN` 文本输出内部保存并只供后端有界解析，不能透传学生；Embedding/Reranker 长期只有调用元数据与用量，非 LLM 输出不建响应正文。
- **原始消息唯一存储**：V10 的 `qa_llm_message` 保存 `message_id, role, message_status, content, thinking, source, source_version_id, answer_version_id, created_at, updated_at, sealed_at`。回答原文通过 `qa_llm_message.answer_version_id` 关联，每个回答至多一条原文消息。会话归属通过回答或调用对应的生成记录确定。用户问题原文与纯附件占位文本分开追溯。`qa_llm_call_input(call_id, ordinal, message_id)` 的 `ordinal` 从 0 开始，按升序投影有序 `inputMessageIds`。历史输入引用已有消息，调用输出绑定对应的原文消息。详见 [存储契约](storage-contract.md)。
- **对象引用**：`QaLlmObjectRef{domain:QA_ATTACHMENT_ORIGINAL|QA_ATTACHMENT_IMAGE|MATERIAL_EVIDENCE_IMAGE, objectId:UUID, attachmentId?:UUID, materialId?:UUID, materialVersionId?:UUID, materialFileId?:UUID, unitRef?:string, ordinal:int, mediaType, sizeBytes?, checksum?}`。`objectId` 来源固定：临时原件 `qa_attachment.object_id`，临时图片 `qa_attachment_image.object_id`（直传图复用原件、派生图用自身对象），正式资料证据 `MaterialSourcePorts.EvidenceImage.objectId()` 并保留 `materialVersionId/materialFileId`；不得用短期提取行 `image.id()` 代替。表/接口不得含 bytea/blob/Base64/data URI/SDK 请求快照/对象键/签名 URL；引用无强制对象存活 FK，对象物理删除后仍可定位。
- **Embedding/Reranker 留存**：长期仅保留 `model_attempt` 元数据（费用、Token、模型、purpose、时间、状态、attempt、failure）；`qa_generation_model_stage.result_payload` 的向量/候选/得分仅在当前阶段与恢复仍需时存在，终态收口且不再被后继消费后清理为 NULL（保留 resultRef/元数据/失败码）；不可删除 I02 检索快照、已发送依据、引用或授权/反馈来源记录。

## SSE（03 服务端，01 客户端）

业务端发送 `X-QA-Stream-Mode: incremental`。首次、重连与缺口恢复发送 `sync`，ID 为 `throughSeq`，数据只含 `historyRevision`。序号或修订落后时用 QA-05 补取最新页，随后继续处理更大序号的事件。不按账号、会话或 API 实例限制 SSE 连接数。模型并发、用户额度与供应商速率限制仅在实际模型请求链路执行。同一 API 实例按会话合并事件读取，提交后通知主动唤醒，带抖动的低频补查用于恢复丢失的通知。各连接独立复核身份、权限与删除水位，独立维护游标和有界发送队列。业务事件 id 连续递增、十进制字符串；data JSON，心跳注释。增量模式把 `path_changed` 转为同序号的 `sync` 和空对象，兼容模式的 `snapshot` 与 `path_changed` 最多含 20 轮；`sources {answerVersionId,basisChanged,addedVersionIds[],removedVersionIds[],sourceSummaries[]}` 必须在首个 delta（两通道任一）之前给出一次，`sourceSummaries` 为该回答实际发送证据全量（ordinal 稳定 1-based 可稀疏），`addedVersionIds/removedVersionIds` 相对上一完整选中回答的版本变化（替换=旧 ID 进入 removed + 新 ID 进入 added，不新增字段），`basisChanged = added非空 || removed非空`，无上一完整回答时 removed=[]、added=本轮来源版本；`added/removed` 有序去重；重连/切换分支由快照恢复同一来源视图。

```text
id: 41
event: sources
data: {"answerVersionId":"30000000-0000-4000-8000-000000000001","basisChanged":false,"addedVersionIds":[],"removedVersionIds":[],"sourceSummaries":[...]}

id: 42
event: delta
data: {"answerVersionId":"30000000-0000-4000-8000-000000000001","channel":"THINKING","textAppend":"先核对条件"}

id: 43
event: delta
data: {"answerVersionId":"30000000-0000-4000-8000-000000000001","channel":"CONTENT","textAppend":"频谱分解见课程讲义。\n[ci"}

id: 44
event: delta
data: {"answerVersionId":"30000000-0000-4000-8000-000000000001","channel":"CONTENT","textAppend":"te:3]\n\n补充说明。"}

id: 45
event: completed
data: {"answerVersionId":"30000000-0000-4000-8000-000000000001","state":"COMPLETED","historyRevision":"2","finalCitations":[...],"queryTokenUsage":{...},"contextUsage":{...}}
```

- `delta` 仅含 `{answerVersionId,channel:"CONTENT"|"THINKING",textAppend}`；`textAppend` 非空、逐字符保留 CRLF/空格/空行/中文/emoji/代码围栏/跨帧 cite 标记；同一供应商响应块两通道都有值时分别交付（同帧先 THINKING 后 CONTENT，各自保持原顺序）；无思考时 `thinking=null` 且不产生 THINKING delta；正文允许空串前缀。禁止输出 partId/kind/markdownAppend/citationIds。
- `completed/failed {answerVersionId,state,historyRevision,finalCitations[],queryTokenUsage,contextUsage,code?,message?,retryable?}`；`finalCitations` 仅为正文有效引用子集，不覆盖完整已发送依据；失败保留已提交正文/思考前缀，`message` 是用户可读失败提示非模型原文。`query_usage_updated {answerVersionId,queryTokenUsage}` 全量替换；`session_deleted` 带序号，`subscription_closed` 无序号无私有载荷。前端以连接代次和水位排除旧回调/旧 HTTP 快照；遇缺口停止拼接并重连，按同步水位补页。最新页替换对应消息，跨过未知事件时丢弃已加载的旧页。页面退出只断订阅，不取消生成。服务端每批发送前核验 Session、所有权和删除水位；失败即丢弃队列并断流。
- 每次回答仅从 `qa_llm_message` 读取原文。流事件只接受 `channel` 和 `textAppend` 的双通道增量，增量模式的序号缺口通过 `sync` 校对，兼容模式通过最近一页快照恢复。

## 共享 UI 组件接口

01 page owns shell, history, composer and MessageList；02 提供 AttachmentPicker{sessionId,disabled,value,onChange,onBusyChange}（只回传确认 AttachmentView）、AttachmentCard{attachment,onOpen}、CitationPanel{answerVersionId,citations,selectedCitationId,onSelect,onClose,onFeedback}、CitationMark{citationId,onSelect}；04 提供 AnswerFeedbackAction{targetType,targetId,disabled,onSubmitted}、QuotaIndicator{view,onRefresh}、ReadOnlyEvidence 使用 01 的 MessageRenderer{message,readOnly:true,onCitationSelect?}；01 负责挂载所有组件。业务组件不改他人页面；03 统一 shared route/client/types；共同 fixture 见 [contract-fixtures.json](contract-fixtures.json)。UI 从 `thinking`/`content` 原文派生标签、折叠和通用知识提示；`thinking=null` 隐藏折叠区；来源增加/移除/替换在首段前展示；管理端只读证据经同一安全 Markdown 解析器，绝不显示 thinking/规划/上下文。

## 冻结命名与兼容检查清单

- `thinking` 缺失为 `null`，`content` 恒为字符串；`delta` 仅 `answerVersionId/channel/textAppend`；`sources` 先于首 delta、包含完整已发送依据与增删版本；`finalCitations` 仅有效引用子集；`citation.ordinal` 1-based 稳定可稀疏；十进制字符串的 revision/throughSeq 不自造 JSON number；私有响应统一 `Cache-Control: no-store`（含 A-32、QA、SSE）。
- 说明：`docs/design/implementation-plan/iteration-03/contract-fixtures.json` 的 `QA-ASK`、`QA-OPTIONS-*`、`A-31-SUCCESS` 等原有样例保留语义；新增 D1—D7 正反夹具由提供方与消费方共同消费。设计源与生成汇编通过 [拼合清单](../../拼合清单.json) 维护，架构基线版与生成汇编保留，不手改汇编。
