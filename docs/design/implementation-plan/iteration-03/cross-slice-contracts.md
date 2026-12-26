# I03 跨切片调用与事务契约

下列为共享端口的设计签名（Java record/interface 风格，供实现阶段一次落入共享 contracts 或既有端口；不是已编译产物）。最终共享类型由 K 统一维护，业务切片不各自造同义类型。UUID/Instant/List/Optional/BigDecimal；空与失败区分，禁止生产 stub。仅 backend-app 装配实际实现；QA/Model/Material/Account/Feedback/Statistics 不互相依赖实现包。D1—D7 与 [公共契约](00-public-contract.md) 优先于本节旧描述。

## 唯一写入及锁

01 独占 qa_session、qa_question_version、qa_answer_version 的创建、路径/修订、删除归档、用户附件绑定和提问事实；03 独占 qa_generation、model_task/item/attempt、流批次提交逻辑、QA 原文追加/封存、引用/依据/流事件的生成侧写入。为避免两个作者修改同一状态/水位，01 提供 QaMutationPort（唯一 session/answer 状态及 stream_seq 写入实现）；03 在调用方事务内调用，不直写 session/answer 表。01 的 session/answer 仓储与 03 generation/stream 仓储分别独占，跨模块事务通过端口，不拆成远程调用。01 的受理/路径事件及 03 的 delta/terminal 均经过该端口。03 拥有 qa_stream_event 仓储与 appendEvent 实现；01 的 QaMutationPort.nextStreamSeqInTx(sessionId) 是唯一更新 session.stream_seq 的端口，03 每次 append 调用该端口取号，01 不另写事件表。01 受理时调用 03 的 createGenerationInTx，和消息、槽、上下文、首 Outbox 一次提交；03 terminal 调 01 completeInTx，和终态、引用、槽释放、事件一次提交。SSE HTTP/读流 03；历史快照 01；反馈 QA 证据 01；02 附件/资料授权、04 account/feedback/statistics 各独占本域表。共享事务中不进行 Redis/ES/OSS/模型网络 I/O。统一既有全局锁序：资料/版本（稳定 UUID）→ 课程（如需）→ session → generation → answer/raw message/evidence。涉及额度出站时 policy → 账户状态（按 ID）→ 额度明细 → 业务锁（资料/课程/session/generation）→ model task/attempt。不得从 session/generation 锁反向取 policy 或资料锁；前置探测在事务外，锁内重验指纹，任何与现有 I02 全局锁序冲突先开契约 issue。反馈先 session 再 feedback，证据、唯一性、通知意图和反馈一起提交；读取同一一致性快照，用当前处理资格复核，不回调完整详情。模型、资料、统计和账户只通过公开接口协作；不能为取 objectId 让模型模块查询 QA/Material 私表。按角色各自装配强依赖；角色必需的订阅、端口缺失不得返回成功或无限空转。

## 01 ↔ 03：路径、快照与原文

- 03 GenerationIntake.createInTx(NewGeneration) → GenerationHandle。NewGeneration{generationId,sessionId,actorId,accessLevel,questionVersionId,answerVersionId,requestId,payloadHash,orderedContext:List<MessageRef>,origin,deadline,requestedOptions}；MessageRef{role,versionId}；调用方已锁 session、验证本人、未归档及无槽，事务内固定不可变上下文 ID、写首任务和截止检查 Outbox。相同 generationId 同内容幂等；异内容 invariant conflict；失败整笔回滚。唯一活动生成由 qa_generation 部分唯一约束保证。01 在受理、删除、切换用 hasActiveInTx(sessionId) / intersectsActiveInTx(sessionId,Set<versionId>)，同一 session 锁下读，不调用模型。
- 01 QaReadPort.readFrozenPath(generationId,sessionId,orderedRefs) → FrozenPath{ownerId,origin,historyRevision,orderedMessages,dependencies}；`generationId` 必填非空，生成记录所属会话/所有者必须匹配、`orderedRefs` 与 `qa_generation_context` 冻结引用逐项一致；会话已删除/归档拒绝；失败输出排除；**next-turn 供模只取历史成功回答的 `content` 原文，模型思考 `thinking` 默认不进入下一轮输入**；不依赖前端回传 history。当前路径只读走 QaReadPort.readCurrentPath(sessionId,orderedRefs)：校验未删除会话、根起始连续分支链、版本归属本会话且未重复、角色链合法；已归档会话仍可读用于快照计量，禁止以 null generationId 复用 readFrozenPath。
- 01 [QaReadPort](../../../../backend/qa/src/main/java/io/github/iy88/project2/qa/QaPorts.java) 的 `readOwnedSnapshot` 按指定回答读取至多 20 轮。SSE 首连、重连和缺口恢复须在同一 PG 读视图取得授权与水位。增量模式用 `readStreamCursor(actorId,sessionId)` 取得 `StreamCursor{access,throughSeq}`，兼容模式用 `readConsistentSnapshot` 取得含最近一页的 `ConsistentSnapshot`。每批发送前重新校验身份并由 `authorizeSubscription` 返回 `AccessStamp{ownerId,deleteRevision,historyRevision}`，授权失效或删除版本不符时关闭旧连接。
- 01 `QaPorts.ContentReader.readAnswerContent(answerVersionId)` → `AnswerContent{answerVersionId,thinking:String|null,content:String}`，直接读取回答绑定的唯一 `qa_llm_message`。`content` 始终字符串；`thinking` 缺失 null。SSE、QA-05/06、供模和反馈各自经此权威边界选取允许字段。
- 01 QaMutationPort.lockForGeneration(sessionId,generationId,answerVersionId) → LockedQa{historyRevision,deleteRevision,activeAnswerId}（调用方事务，锁顺序由上文）；validateOwnerAndPath，已删除/过期/失配返回 STALE，依赖未知失败；completeInTx(generationId,answerVersionId,terminalState,failureCode?,endedAt) 仅有效活动任务可执行，原子更新 answer、session revision/lastActivity；重复返回相同终态，不覆盖。01 独占这些 SQL；03 调用后同事务附终态事件并写 generation terminal。
- 03 QaEventPort.appendInTx(sessionId,answerVersionId?,eventType,payload) → seq；调用方已锁 session，调用 01 nextStreamSeqInTx 取得唯一新序号并写事件仓储，不发送 Redis 直到 commit。API 与 Worker 共用 AfterCommitStreamWake + 真实 Redis publisher 在事务提交后唤醒其他实例（回滚不唤醒），Worker 独占 StreamWriter 与生成执行。01 路径切换/受理/归档/整会话删除调用；03 写 sources/delta/terminal/usage；消息软删不新造事件，按删除水位剔除旧流数据。事件 payload 只存对本人可见投影，禁止原始 provider 载荷、旧 parts 字段、签名 URL、对象键或二进制。
- 03 StreamReader.readAfter(sessionId,afterSeq,limit,deleteRevision) → ordered events 或 GAP；只读 PG 已提交数据，有界，删除版本变化时断开旧连接。缺口恢复按订阅模式发送同步水位或最近一页快照。01 不实现另一个 stream store。
- 03 ContextMeter.measure(FrozenPath,modelConfig) → ContextUsage；只读，无外部模型调用，不保证计量时返回 UNAVAILABLE；03 最终请求再次计算；01 只消费展示。03 UsageProjection.readAnswerUsage(answerVersionId) → QueryTokenUsage，从实际 attempt 聚合；01 查询时按同快照读取。04 不另算单答 Token。
- **依据读取**：03 QaAnswerBasisReader.readSentBasis(answerVersionId) → AnswerBasis{answerVersionId, materialVersionIds:[UUID], sentEvidence:[CitationSnapshot], citedCitationIds:[UUID]}。`materialVersionIds` 覆盖实际送入但未被正文引用的证据；供 01/02 续作校验历史依赖和 S（整会话归档）、A/C（来源打开）共用。`citedCitationIds` 是[公共契约](00-public-contract.md)允许的独立行或句末 `[cite:n]` 编号与已发送 ordinal 的交集所对应的引用 ID；稀疏编号合法，非法/越界编号不授权、不进入清单。

## 03 ↔ 04：预算、用量与管理员 A-32

- 04 在既有 ModelBudgetPort 与账户额度服务上补 AccountBudget.precheck(actorId,budgetMode) → ALLOW|EXHAUSTED(retryAfter)|CONCURRENCY_LIMITED|UNAVAILABLE（不开户或占用额度）；authorizeInTx(AttemptAuthorization{callId,actorId,budgetMode,pricingVersion,estimatedCost,providerPermitId,sendBefore,taskId,executionEpoch}) → Authorized{windowIds,epochs,pricingVersion}|EXHAUSTED|CONCURRENCY_LIMITED|STALE；调用方 03 按约定锁序协调同事务 model_attempt 一次性出站授权，04 写预算表，03 写 attempt，任一失败回滚。I02 查询 Embedding 也使用同一端口和账本，保持原归属及缓存不扣规则；不建第二套账。
- 04 AccountBudget.updateInFlightInTx(callId,monotonicTrustedCost) 替换保守占用；settleInTx(callId,actualUsage?,actualCost?,terminalReason) 按原两个窗口、计价版本及 reset epoch 一次释放/结算；可信部分可结算，未知释放，晚到诊断不得补扣。授权先于 reset 的回执只写旧账；reset 先提交则新授权用新代。03 attempt 终态与预算结算同事务。
- 03 ModelUsagePort（现有 course-contracts）扩展 purpose=QA_PLAN/QA_QUERY/QA_RERANK/QA_GENERATION/QA_TITLE（实际 purpose 枚举保持 OpenAPI/生成类型一致）、provider+model、cacheHitInputTokens、sent 事实；保留 I02 原 purpose、provider+model 筛选与日桶、预留恢复后发送未确认的统计口径（已授权无 sentAt 不计 calls/unknown/unknownUsage，单列 authorizedUnsentCount）。03 所有 operation 独占实际调用事实写入；04 只读 summarize/read 同窗一致聚合，不写 model_attempt。
- **A-32 D7 读写端口**（04 内部及 backend-app 映射）：
  ```java
  record SelectedAccount(UUID accountId, long expectedAccountResetEpoch) {}
  record ResetCommand(String scope, List<SelectedAccount> selectedAccounts,
          Long expectedPolicyRevision, Long expectedGlobalResetEpoch,
          String reason, String confirmation) {}
  record ResetReceipt(UUID resetId, String scope, Integer affectedAccounts,
          long globalResetEpoch, Map<UUID, Long> accountResetEpochs, Instant effectiveAt) {}
  record AdminQuotaReadView(UUID accountId, long policyRevision, long globalResetEpoch,
          long accountResetEpoch, AdminQuotaSummary quotaSummary) {}
  ```
  `SELECTED` 校验 1—100 个唯一 accountId 的 `(accountId, expectedAccountResetEpoch)`、`expectedPolicyRevision>=1`、`expectedGlobalResetEpoch>=1`、非空 reason；旧 `accountIds` 请求 422 INPUT_INVALID。A-13/A-14 列表项与详情使用同一 `AdminQuotaReadView` 的 epoch 字段（与 A-29 复用同一投影）；无状态行查询不插行，投影 `accountResetEpoch=1`。幂等指纹为排序后的账号/代次对 + 策略 revision + 全局 epoch + scope + reason（ALL 含 confirmation），先验已提交同键同负载回执，再验新操作；同键异负载 409 IDEMPOTENCY_CONFLICT。锁序 policy(SHARE；ALL UPDATE) → 稳定 accountId 顺序锁账号状态，复核资格/策略/全局/账号 epoch；任一不满足（含删除、不再适用）整批 409 ACCOUNT_SELECTION_STALE 无部分提交。正常消费/窗到期/启停/学生-教师适用转换不改变有效 accountResetEpoch，不误拒绝。禁止以 rowVersion 作基线。
- 01 通过 `QaPorts.QuestionActivityReader.readByEventId(eventId)` 暴露提问事实只读（01 独占 `qa_question_activity` 读取），`backend-app` `QuestionActivityBridgeConfiguration` 在无其他 `QuestionActivityPort` Bean 时装配桥接给 04 `QuestionActivityPort.read(eventId)`；04 `QuestionActivityMessaging`（仅 Worker）消费 `project2.event` 上 `qa.question-accepted.statistics.<shard>`（分片数与 `QA_MQ_SHARD_COUNT` 一致）并同事务写投影与消费回执。04 原 QuestionActivityPort.read/consume 供 04：{eventId,actorId,actorRole,countsAsStudent,sessionId,questionId,questionVersionId,courseId?,sectionId?,materialVersionId?,occurredAt}；首次接受 ASK 新逻辑问题事务一次事实与 Outbox；EDIT/REGENERATE/重放不增。04 只聚合幂等回执；不重复学习访问事实。

## 真实调用追溯、对象引用与 D3—D5 端口

```java
enum QaLlmPurpose { QA_PLAN, QA_GENERATION, QA_TITLE }
enum QaLlmCallState { PREPARED, AUTHORIZED, SENT }
enum QaLlmOutcome { PREPARED, SUCCEEDED, FAILED, UNKNOWN }
enum QaLlmOutputState { NONE, PARTIAL, COMPLETE }
enum QaStreamChannel { CONTENT, THINKING }
enum QaMessageSourceKind {
    SYSTEM_TEMPLATE, APPLICATION_CONTEXT, QUESTION_VERSION, ANSWER_VERSION,
    PLAN_OUTPUT, ASSISTANT_OUTPUT, TITLE_OUTPUT, EFFECTIVE_INPUT
}
enum ObjectRefDomain { QA_ATTACHMENT_ORIGINAL, QA_ATTACHMENT_IMAGE, MATERIAL_EVIDENCE_IMAGE }

record QaLlmUsage(Long inputTokens, Long outputTokens, Long cacheHitInputTokens,
        Long imageInputTokens, Long reasoningTokens, Long totalTokens) {}

record AnswerContent(UUID answerVersionId, String thinking, String content) {}

record QaLlmMessage(UUID messageId, UUID sessionId, String role, String content,
        String thinking, QaMessageSourceKind sourceKind, UUID sourceId,
        Instant createdAt, Instant sealedAt) {}

record QaLlmObjectRef(ObjectRefDomain domain, UUID objectId, UUID attachmentId,
        UUID materialId, UUID materialVersionId, UUID materialFileId,
        String unitRef, int ordinal, String mediaType, Long sizeBytes, String checksum) {}

record QaLlmCall(UUID callId, UUID generationId, UUID answerVersionId,
        QaLlmPurpose purpose, String provider, String model, String stage,
        String pricingVersion, QaLlmCallState outboundState, QaLlmOutcome outcome,
        Instant startedAt, Instant sentAt, Instant endedAt, String providerRequestId,
        String failureCode, UUID retryOfCallId, UUID outputMessageId,
        QaLlmOutputState outputState, List<UUID> inputMessageIds,
        QaLlmUsage usage, List<QaLlmObjectRef> objectRefs) {}

record QaLlmCallDraft(UUID callId, UUID generationId, UUID answerVersionId,
        QaLlmPurpose purpose, String provider, String model, String stage,
        String pricingVersion, List<QaLlmMessage> inputMessages,
        List<QaLlmObjectRef> objectRefs) {}

interface QaLlmTracePort {
    void recordPreparedInTx(QaLlmCallDraft draft);
    void markAuthorizedInTx(UUID callId, Instant authorizedAt);
    void markSentInTx(UUID callId, Instant sentAt);
    void bindOutputInTx(UUID callId, UUID outputMessageId, QaLlmOutputState outputState);
    void finishInTx(UUID callId, QaLlmOutcome outcome, Instant endedAt,
            String failureCode, UUID outputMessageId, QaLlmOutputState outputState,
            QaLlmUsage usage);
}
```

- **实际 callId**：`QaLlmCall.callId` 必须来自真实 `model_attempt.call_id`（Model invocation/attempt ID）。禁止以 generationId、requestId、逻辑 streamAttemptId 代替；真实重试新建 callId 并设置 `retryOfCallId` 指向上一次实际发送调用。只有 `qa_llm_call.call_id` 可作 `model_attempt(call_id)` 外键；`qa_generation.stream_attempt_id` 是逻辑流生产者 UUID、`qa_stream_batch.attempt_id` 与 `model_completion_receipt.attempt_id` 是同口径逻辑流尝试，三者均非实际 callId，绝对禁止外键绑 `model_attempt`。`recordPreparedInTx` 在请求形成后、实际发送前记录有序输入和 objectRefs，不持有业务锁发起网络调用；先确认发送再更新 SENT，未发出/发送不明/结果未知分别保留。关闭 Rewrite 或本地回退未调用供应商时不得产生 QaLlmCall 或伪造用量/输出。
- **输出绑定**：`bindOutputInTx/finishInTx` 的 `outputMessageId` 指向唯一 Assistant 原文消息（`thinking/content`），不在 qa_llm_call 复制正文。`outputState=NONE` 时无输出消息；部分输出/失败前缀为 PARTIAL；只有供应商完成且原文封存后为 COMPLETE。PLAN 输出也使用 QaLlmMessage + `QA_PLAN` call，独立绑定且永不进入学生可见投影或下一轮普通历史。
- **V10 快照边界**：`qa_llm_message.answer_version_id` 通过外键与唯一部分索引绑定每个回答的原文。会话归属经回答或调用关联的生成记录确定。`qa_llm_call_input.ordinal` 为从 0 开始的序号，按升序投影为 `inputMessageIds`。调用及输入元数据存储见 [存储契约](storage-contract.md)。
- **QaMediaPort 与 RagMessage 携带 objectId**：`QaMediaPort.InlineMedia` 与 `RagMessage.ImagePart` 增加 `ObjectRefDomain domain` 和 `UUID objectId`，并保留来源 ID/定位用于授权核验；`objectId` 取自 `qa_attachment.object_id`、`qa_attachment_image.object_id` 或 `MaterialSourcePorts.EvidenceImage.objectId()`，绝不把 `image.id()` 短期清单行 ID 当对象。字节只存在当前调用内存，禁止写入 QaLlmCall/消息/事件/MQ/Redis；对象引用在渲染/调试 toString 不打印字节。已过期/删除对象引用仍保留用于定位，不创建强制存活 FK。
- **D5 清理端口**：`QaStagePayloadCleanup.clearWorkingPayloadInTx(UUID generationId, Instant clearedAt) → int` 仅在该 generation 已终态、completion receipt 已落盘且所有后继消费/恢复判定不再依赖结果时，将 `qa_generation_model_stage.result_payload` 清为 NULL；保留 task/attempt/usage/resultRef/failure 与完成凭证，重复调用幂等，绝不触碰 I02 search_vector_snapshot、qa_answer_basis、qa_citation、反馈绑定或授权记录。
- **SSE 共享类型**：`StreamEvents.Delta` 冻结为 `record Delta(UUID answerVersionId, QaStreamChannel channel, String textAppend)`；`StreamEvents.Sources` 保持 `{answerVersionId,basisChanged,addedVersionIds,removedVersionIds,sourceSummaries}`；`QaViews.AssistantMessageView` 冻结为 `{messageId,parentMessageId,role,status,thinking,content,queryTokenUsage,createdAt,endedAt,failureCode,generationOptions}`（thinking 可空但 JSON 必须存在，content 字符串）。删除新契约中的 PartView/PartKind/markdownAppend/partId/citationIds delta 字段。`GenerationProvider` 的增量类型映射为 `CONTENT/THINKING`；缺思考返回 null，不造空摘要。

## 02 ↔ 01/03：来源、依赖与授权引用

- 02 SourceAccess.verifyOrigin(actorId,OriginInput) → OriginSnapshot；DIRECT 无来源；PRACTICE 由 verifyPractice 核对课程发布身份与题号，取得无答案试卷或单题；COURSE/SECTION/MATERIAL 校验 I02 当前正式资格并冻结真实归属，未知 503。01 调用后在受理事务中按锁序重验；不授予未来访问。
- 02 DependencyAccess.probe(DependencySet) → ProbeStamp；在事务外仅必要 OSS HEAD/轻量存在核验（获取核验写入时间）；lockAndValidate(actorId,sessionId,expectedDependencies,stamp) → VALID|INVALID(reason)|UNAVAILABLE；先按稳定资料/版本 ID 锁，由 01/03 锁 session 后核验绑定及探测指纹（02 不直接访问 session 表；提供 lockSourcesInTx 与 validateLockedDependenciesInTx 两段端口），归档事务不得持 session 后再取资料锁。`DependencySet` 必须包含完整路径的正式来源、目标原问题/原回答依赖、原绑定临时附件（即使编辑清空/替换）以及 `QaAnswerBasisReader` 返回的实际送入依据版本；首次新选附件作为独立输入校验，其失效仅拒绝本次输入，不触发无关历史归档。临时/未知存储故障 503 不归档；确认缺失/替代/撤下/过期（即使对象字节仍在或解析缓存存在）INVALID → 同事务归档。03 出站前使用同一端口重新核验冻结输入，不得送出已替换资料；已准入请求成功终态不再复查来源。
- 02 Attachments.lockConfirmedInTx(actorId,sessionId,List<attachmentId>) → List<AttachmentRef{attachmentId,objectId,filename,mediaType,sizeBytes,expiresAt,available}>，保留输入顺序、拒绝重复/跨会话/过期；调用者 01 独占 `qa_question_attachment` 关联写入。02 确认表只归 02。02 Attachments.readForGeneration(actorId,sessionId,attachmentRefs,budget) → PreparedMedia{textSegments[],mediaRefs[],missing[]}；实际媒体读取在事务外并受控，锁内复核引用/期限；`PreparedMedia.InlineMedia` 必带来源 domain/objectId 和来源版本/文件/定位；短暂异常不伪装缺失。返回文本及图像字节只能供本次请求、不可进 MQ/Redis/调用表。
- 02 SourceMedia.readForEvidence(actorId,List<EvidenceLocator>,mediaBudget) → PreparedMedia；按资料版本/文件/冻结关联读取，不凭页码猜图片；03 按预算及资格选实际发送证据。02 CitationAccess.open(actor,sessionId,answerVersionId,citationId) 调 01 readOwnedCitation（01 校验会话/回答，调用 03 CitationReadPort.readByAnswer(answerVersionId,citationId) 取得不可变引用；03 不接受客户端自报 owner），精确版本/文件/locator 转既有资料打开端口。03 保存本轮真实发送的不可变 citation 关系（含稳定 ordinal，1-based 可稀疏），02 不写 qa_citation；01 提供读取/归属，02 独占 HTTP QA-08。
- 03 RagEvidence{evidenceId,materialId,materialVersionId,materialFileId,chunkKey,scopeKey,modelGeneration,publicationEpoch,sourceRevision,locator,text,mediaRefs[],rank}；固定候选必须与当前 PG 活动 scope 同代，ES hit 仅 ID/score，文本/定位从 PG search_vector_snapshot 读取并核对。03 复用 I02 SearchIndex.bm25/knn，不调用课程聚合搜索 API。正式图像 `mediaRefs` 必须携带 EvidenceImage.objectId 与版本/文件归属，供调用引用。

## 01 ↔ 04：反馈最小投影

- 01 QaFeedbackEvidence.bindInTx(feedbackId,actorId,targetType,targetId) → EvidenceBinding{fingerprint,questionVersionId,answerVersionId,citationIds,relatedMaterialIds}，先 session 锁并校验本人、有效未删未归档、可反馈版本；与 04 feedback insert/unique/通知同事务。`citationIds` 仅绑定目标范围：citation 反馈仅该 citation；answer 反馈只取与正文合法引用交集（无则空），`relatedMaterialIds` 只由绑定引用派生，不包含未引用已发送依据。已存在业务指纹返 FB-4409；失败回滚证据。01 readFeedbackEvidence(feedbackId,viewer) → ReadOnlyEvidence 先由 04 当前 authorizer 校验处理资格（同一 PG 一致性读视图），只返回绑定范围：`{contentAuthorized,evidenceCount,questionVersionId,answerVersionId,citationIds,questionText,answerContent,citations}`；`answerContent` 是唯一原文 `content` 投影、绝不含 `thinking`/规划输出/系统或应用上下文/未绑定引用/完整供模历史；`citations` 只给绑定且授权的 CitationView。软删后已有合法反馈证据可保留；归档/删除先提交则拒绝新反馈；未接手管理员只走摘要，不调用本证据正文接口；无权对象统一 404/403 不泄露存在性。04 不直查 QA 私表。

## 独立替身与测试边界

统一 fixture 中每个 ID 代表稳定业务对象，v3 设计夹具见 [contract-fixtures.json](contract-fixtures.json)。01 用 fake 03 intake/event/context/usage + fake 02 授权 + 04 budget precheck；02 用 fake 01 session/citation reader、03 evidence + 本地 OSS 替身；03 用 fake 01 mutation/read、02 dependency/media、04 budget + fake provider，真实 PG/MQ/ES/Redis 隔离测试；04 用 fake 01 evidence/activity、03 usage、真实本域 PG。各方断言请求、响应、事务回滚及 stale/no-op；替身只在 test source / 浏览器测试 server，不得进入生产接缝；真实外部 N/A（D6 由集成人另行运行）。Mock/fixture 通过不代表真实依赖通过。
