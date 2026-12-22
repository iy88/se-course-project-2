# I03 公共 HTTP、业务与组件契约

本稿以 [QA-01—13](../../detailed-design/interfaces/问答与历史.md)、[A-29—32](../../detailed-design/interfaces/账号与身份.md#a-29-账户额度详情)、[FB](../../detailed-design/interfaces/反馈处理.md)、[ST](../../detailed-design/interfaces/学习统计.md) 为规范输入。下列补充为 I03 评审决定；不一致须在共享基线 PR 同步源设计。公共 JSON 错误、Session、CSRF、同源、分页沿用 I02。所有私有响应 no-store；本人对象不属于调用者/未知统一 404；匿名 401，已登录能力不足 403，依赖无法确认 503。不接收 actor/角色/对象键/成本由客户端自报。ID 为 UUID 字符串，时间 RFC3339，游标与修订以十进制字符串传输；计数非负，未知 null，空集合 []，不得伪造 0。路径以下均相对 /api/v1，OpenAPI 真实 server 前缀沿现状。

## HTTP 清单（唯一实现归属）

| ID | method/path | owner | 输入 / 成功 |
|---|---|---|---|
| QA-01 | POST /qa/sessions | 01 | origin + courseId?/sectionId?/materialVersionId?（按入口必填，禁止无关字段）；201 SessionSnapshot；来源服务核验 |
| QA-02 | POST /qa/sessions/{sessionId}/generations | 01 | GenerationRequest → 202 GenerationAccepted |
| QA-03 | GET /qa/sessions/{sessionId}/events | 03 | Last-Event-ID 可选；200 text/event-stream |
| QA-04 | GET /qa/sessions | 01 | page/size 按公共契约；200 本人非删除且已有提问列表，lastActivityAt/id 降序 |
| QA-05 | GET /qa/sessions/{sessionId} | 01 | answerVersionId?；200 SessionSnapshot + sibling navigation |
| QA-06 | PUT /qa/sessions/{sessionId}/active-answer | 01 | answerVersionId, expectedHistoryRevision；200 snapshot |
| QA-07 | DELETE /qa/sessions/{sessionId} | 01 | 204 + 既有恢复操作头；活动生成 409 |
| QA-08 | GET /qa/sessions/{sessionId}/answers/{answerVersionId}/citations/{citationId}/open?visitId=… | 02 | 只用冻结 locator 及当前授权；签发成功并提交 MATERIAL 访问事实后返回 302；失效 409 SOURCE_UNAVAILABLE |
| QA-09 | 应用内证据接口 | 01 | 仅授权反馈处理（见跨切片） |
| QA-10 | POST /qa/sessions/{sessionId}/attachments/uploads | 02 | requestId, filename, fileSpec{mediaType,sizeBytes,checksumAlgorithm,checksum}；201 uploadId,putUrl,requiredHeaders,uploadExpiresAt |
| QA-11 | POST /qa/sessions/{sessionId}/attachments/uploads/{uploadId}/confirm | 02 | 复核实际对象；200 AttachmentView；重复同结果 |
| QA-12 | GET /qa/sessions/{sessionId}/attachments/{attachmentId}/open | 02 | 302 短签；410 ATTACHMENT_EXPIRED；存储未知 503 |
| QA-13 | DELETE /qa/sessions/{sessionId}/messages/{messageId} | 01 | expectedHistoryRevision 查询参数；200 snapshot，已删重放不推进修订 |
| A-13／A-14（扩展） | GET /admin/accounts、GET /admin/accounts/{accountId} | 04 | 保留基础账号字段，增加额度摘要；A-13 增额度筛选及稳定排序，复用分页上限 |
| A-29 | GET /admin/accounts/{accountId}/llm-quota | 04 | 200 现有 D0 全字段 |
| A-30 | GET /admin/llm-quota-policy | 04 | 200 policy/revision/epoch |
| A-31 | PUT /admin/llm-quota-policy | 04 | two limits, pricingVersion, expectedRevision, reason；Idempotency-Key；200 `{policy,globalResetEpoch,effectiveAt}`；policy 沿用 A-30，两个 globalResetEpoch 均为本次提交后的代次 |
| A-32 | POST /admin/llm-quota-resets | 04 | SELECTED(accountIds 1–100) / ALL(confirmation=RESET_ALL_USERS), expectedPolicyRevision, reason；Idempotency-Key；200 reset receipt |
| 本人额度（I02 既有） | GET /account/llm-quota | 04 | 200 MyLlmQuotaView，供账号设置与问答工作区复用 |
| FB-01–09 | 沿现有 feedbacks / feedback-inbox 路径 | 04 | 增 answer/citation target；原 I02 类型不变 |
| ST-05–07 | 沿现有 admin/statistics / admin/llm-calls[/summary] | 04 | 提问事实与真实三种模型操作；provider+model 联合筛选 |

不增加公开 Model/RAG 执行 API；问答入口为上述 QA API，不把实验 /api/ask、/api/recall 搬到生产。QA-09 非 HTTP。A-31/A-32 管理员 Session/CSRF，幂等键作用域与 D0 一致；不存在的账户 404。QA-08 沿用 I02 正式打开的 visitId 规则：每次主动打开生成新 ID，同次重试复用，缺省由服务端生成。按账号与 visitId 去重，每次重放重新鉴权，同键异目标 409。拒绝或签发失败不登记；浏览器跟随 Location，不调用 M-20。QA-12 临时附件不计学习资料访问。

## 会话与发送

Origin = DIRECT | COURSE | SECTION | MATERIAL。DIRECT 无课程限定，其他入口服务端核验并冻结来源快照；后续不允许修改原归属。无题空会话不出历史列表。QA-01 仅在进入工作区实际需要会话 ID（发送或上传）时创建；同一页面并发动作共用创建请求，失败可重试；无题空会话清理策略不作为本轮业务新增。

GenerationRequest 为判别联合，各操作可独立携带 `options`：
- ASK {requestId,operation:"ASK",text?,attachmentIds?,base:{tailAnswerVersionId|null,historyRevision}}；文本非空或已确认有效附件至少一项。
- EDIT {requestId,operation:"EDIT",targetMessageId,text,attachmentIds?}；目标为本人用户版本；省略附件继承原集合，[] 清空。
- REGENERATE {requestId,operation:"REGENERATE",targetMessageId}；目标为未删终态回答；手动失败重试走此操作。
- options {queryRewriteEnabled?,thinkingLevel?}。Rewrite 默认关闭，Thinking 省略时沿用供应商默认。显式档位取 OFF、LOW、MEDIUM、HIGH，按服务端公布的能力选择。qwen3.8-flash 映射为 false 或 true 加 256／512／1024 Token 预算。当前选项调整只用于下一次新的受理，同键重放使用冻结值。
- 202 {questionVersionId,answerVersionId,historyRevision,requestId,sync:"CURRENT"|"REFRESH_REQUIRED",streamUrl,snapshot?}。同会话 requestId + 规范负载 hash 重放返回原 IDs/当前同步视图；异负载 409 REQUEST_ID_REUSED。先去重再判忙；已删除结果不复活（404）。普通 ASK 旧路径/修订仍在服务端当前完整路径后追加并返回 REFRESH_REQUIRED；客户端不得再次发送。引用本人已删 tail 时 409 HISTORY_CHANGED。分支操作返回新路径快照。单活动生成槽覆盖排队、运行和等待重试；冲突 409 GENERATION_IN_PROGRESS。EDIT/REGENERATE 原祖先路径固定；删除只删用户目标及全部后代，不删同级；过期修订 409 HISTORY_CHANGED，助手消息删除 422。
- 续作前校验所用祖先、目标原问题及原回答全部历史依赖（即使编辑清空附件）。已替换、撤下、确证缺失或过期 → 同事务归档、修订/事件推进，409 SESSION_ARCHIVED + snapshot，无新消息/任务/预算；未知故障 503，不归档。读历史/有效原文继续可用；归档禁止生成/编辑/切换写/新问答反馈，删除整会话仍按保留规则。软删除不撤销先绑定的合法反馈证据。
- 422 QA_CONTEXT_LIMIT_EXCEEDED（可在受理前确定）；503 QA_CONTEXT_COUNT_UNAVAILABLE；受理后才发现走失败终态。429 MODEL_BUDGET_EXCEEDED（Retry-After 对应耗尽窗）；429 MODEL_BUDGET_CONCURRENCY_LIMITED（非窗口到期承诺）；已受理后走终态失败码。供应商限流与用户额度不可混淆。

## 共享响应

SessionSnapshot {sessionId,origin:{type,courseId?,sectionId?,materialVersionId?,titleSnapshots},historyRevision,throughSeq,tailAnswerVersionId|null,activeGeneration:{answerVersionId,state}|null,archivedAt|null,archiveReason|null,messages[],sourceSummaries[],contextUsage,siblings[]}。messages: User{messageId,parentMessageId|null,role:"USER",text,attachments[],createdAt} 或 Assistant{messageId,parentMessageId,role:"ASSISTANT",status,parts[],queryTokenUsage,createdAt,endedAt?,failureCode?,generationOptions?}。generationOptions 提供 requested、effective 和 version；快照 generationOptionsCapabilities 提供 Rewrite 默认与已验证 Thinking 档位。回答 status QUEUED/RUNNING/COMPLETED/FAILED；等待重试仍处理中；parts{partId,kind:REASONING_SUMMARY|MATERIAL|GENERAL|NOTICE,markdown,citationIds[]}。siblings{messageId,siblingIds[],selectedIndex} 按版本序升序，仅未删除。列表项 {sessionId,title,origin,lastActivityAt,activeGeneration?,archivedAt?}；title 首个逻辑问题的安全纯文本截取（最多 60 Unicode 码点，附件-only 用首文件名；不调用模型起名）；不新增改名 API。
AttachmentView {attachmentId,filename,mediaType,sizeBytes,expiresAt,availability:AVAILABLE|EXPIRED}。CitationView {citationId,answerVersionId,materialId,materialVersionId,materialFileId,titleSnapshot,fileNameSnapshot,courseTitleSnapshot?,locators:[{unitRef,start?,end?}],availability:AVAILABLE|UNAVAILABLE|UNKNOWN,ordinal?}；ordinal 为本轮证据在模型输入中的 1-based 引用号，历史缺失时按旧序列回退。打开按实际权威资格，不在响应提供长期 URL 或裸对象键。原设计 sourceSummaries 表达这些引用/依据；证据摘录或图预览如需呈现须按当前资格获取，不能仅靠历史来源快照暴露资料正文。首版引用面板只保证名称、定位、状态和打开，不保证额外缩略图 API。
QueryTokenUsage {inputTokens|null,outputTokens|null,cacheHitInputTokens|null,inputStatus,outputStatus,cacheHitStatus}，每字段 PENDING|KNOWN|PARTIAL|UNKNOWN；缓存命中是输入子集。ContextUsage {usedInputTokens|null,contextLimitTokens|null,remainingInputTokens|null,maxOutputTokens|null,countKind:EXACT|UPPER_BOUND|UNAVAILABLE}；contextLimitTokens 表示模型总上下文，实际有效输入上限 = min(模型输入上限,总上下文-maxOutputTokens)，需新增 effectiveInputLimitTokens|null 至响应，百分比按有效输入上限算。未计量不显示零。当前路径仅系统+历史有效消息；发送前再计本轮证据、附件、问题和协议开销。无压缩、截断或摘要替代。
MyLlmQuotaView 沿用 I02 OpenAPI：`accountId, quotaMode, costUnit, sevenDay, fiveHour`，其中 `costUnit=CREDIT`。窗口返回 `limit, settledCost, remainingCost, windowStartedAt, windowEndsAt, quotaWindowState`。客户端用 `remainingCost / limit` 显示剩余百分比。活动窗余额为 0 时提示暂被占用；已结算耗尽时显示重置时间。管理员按既有豁免处理，不请求该接口；学生及教师沿用 Session 和 401／403／503 契约。

## SSE（03 服务端，01 客户端）

首次/重连总发 snapshot，id=throughSeq；仅发送更大序号。业务事件 id 连续递增、十进制字符串；data JSON，心跳注释。path_changed 为完整快照；sources {answerVersionId,basisChanged,addedVersionIds[],removedVersionIds[],sourceSummaries[]} 首正文前；delta {answerVersionId,partId,kind,markdownAppend,citationIds[]}；completed/failed {answerVersionId,state,historyRevision,finalCitations[],queryTokenUsage,contextUsage,code?,message?,retryable?}；query_usage_updated {answerVersionId,queryTokenUsage} 全量替换；session_deleted 带序号，subscription_closed 无序号无私有载荷。前端以连接代次和水位排除旧回调/旧 HTTP 快照；遇缺口停止拼接重连；快照替换而非追加。页面退出只断订阅，不取消生成。服务端每批发送前核验 Session、所有权、删除水位和连接许可；失败即丢弃队列并断流。详见运行时契约。

## 共享 UI 组件接口（由 03 一次登记类型）

01 page owns shell, history, composer and MessageList；02 提供 AttachmentPicker{sessionId,disabled,value,onChange,onBusyChange}（只回传确认 AttachmentView）、AttachmentCard{attachment,onOpen}、CitationPanel{answerVersionId,citations,selectedCitationId,onSelect,onClose,onFeedback}、CitationMark{citationId,onSelect}；04 提供 AnswerFeedbackAction{targetType,targetId,disabled,onSubmitted}、QuotaIndicator{view,onRefresh}、ReadOnlyEvidence 使用 01 的 MessageRenderer{message,readOnly:true,onCitationSelect?}；01 负责挂载所有组件。业务组件不改他人页面；03 统一 shared route/client/types；共同 fixture 见 contract-fixtures.json。
