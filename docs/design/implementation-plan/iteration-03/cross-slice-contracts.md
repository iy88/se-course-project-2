# I03 跨切片调用与事务契约

下列为共享端口的设计签名（Java record/interface 风格，不是已编译的 API）。最终放入现有公共 contracts 模块或无业务实现的共享模块，03 一次写入。UUID/Instant/List/Optional/BigDecimal；空与失败区分，禁止生产 stub。仅 backend-app 装配实际实现；QA/Model/Material/Account/Feedback/Statistics 不互相依赖实现包。

## 唯一写入及锁

01 独占 qa_session、qa_question_version、qa_answer_version 的创建、路径/修订、删除归档、用户附件绑定和提问事实；03 独占 qa_generation、model_task/item/attempt、流批次提交逻辑、QA 分段/引用/依据/流事件的生成侧写入。为避免两个作者修改同一状态/水位，01 提供 QaMutationPort（唯一 session/answer 状态及 stream_seq 写入实现）；03 在调用方事务内调用，不直写 session/answer 表。01 的 session/answer 仓储与 03 generation/stream 仓储分别独占，跨模块事务通过端口，不拆成远程调用。01 的受理/路径事件及 03 的 delta/terminal 均经过该端口。03 拥有 qa_stream_event 仓储与 appendEvent 实现；01 的 QaMutationPort.nextStreamSeqInTx(sessionId) 是唯一更新 session.stream_seq 的端口，03 每次 append 调用该端口取号，01 不另写事件表。01 受理时调用 03 的 createGenerationInTx，和消息、槽、上下文、首 Outbox 一次提交；03 terminal 调 01 completeInTx，和终态、引用、槽释放、事件一次提交。SSE HTTP/读流 03；历史快照 01；反馈 QA 证据 01；02 附件/资料授权、04 account/feedback/statistics 各独占本域表。共享事务中不进行 Redis/ES/OSS/模型网络 I/O。统一既有全局锁序：资料/版本（稳定 UUID）→ 课程（如需）→ session → generation → answer/parts；涉及额度出站时 policy→ account quota state（按 ID）→ 额度明细→ 业务锁（资料/课程/session/generation）→ model task/attempt。不得从 session/generation 锁反向取 policy 或资料锁；前置探测在事务外，锁内重验指纹，任何与现有 I02 全局锁序冲突先开契约 issue。反馈先 session 再 feedback；反馈读取当前处理资格后用同一一致性快照读取已绑定证据，不持 feedback 锁反向写 session。

## 01 ↔ 03

- 03 GenerationIntake.createInTx(NewGeneration) → GenerationHandle。NewGeneration{generationId,sessionId,actorId,accessLevel,questionVersionId,answerVersionId,requestId,payloadHash,orderedContext:List<MessageRef>,origin,deadline}；MessageRef{role,versionId}；调用方已锁 session、验证本人、未归档及无槽，事务内固定不可变上下文 ID、写首任务和截止检查 Outbox。相同 generationId 同内容幂等；异内容 invariant conflict；失败整笔回滚。唯一活动生成由 qa_generation 部分唯一约束保证。01 在受理、删除、切换用 hasActiveInTx(sessionId) / intersectsActiveInTx(sessionId,Set<versionId>)，同一 session 锁下读，不调用模型。
- 01 QaReadPort.readFrozenPath(generationId,sessionId,orderedRefs) → FrozenPath{ownerId,origin,historyRevision,orderedMessages,dependencies}；必须匹配 generation 固定路径、所有权、当前资格，已删除/归档拒绝；失败输出排除，思考摘要不进入上下文；不依赖前端回传 history。独立 QA 快照 readOwnedSnapshot(actorId,sessionId,answerVersionId?) → SessionSnapshot，事务一致水位；03 SSE 调用。authorizeSubscription(actorId,sessionId,guardRef) → AccessStamp{ownerId,deleteRevision,historyRevision}，每批发送前重跑真实身份及对象授权，非本人/失效关闭。
- 01 QaMutationPort.lockForGeneration(sessionId,generationId,answerVersionId) → LockedQa{historyRevision,deleteRevision,activeAnswerId}（调用方事务，锁顺序由上文）；validateOwnerAndPath，已删除/过期/失配返回 STALE，依赖未知失败；completeInTx(generationId,answerVersionId,terminalState,failureCode?,endedAt) 仅有效活动任务可执行，原子更新 answer、session revision/lastActivity；重复返回相同终态，不覆盖。01 独占这些 SQL；03 调用后同事务附终态事件并写 generation terminal。
- 03 QaEventPort.appendInTx(sessionId,answerVersionId?,eventType,payload) → seq；调用方已锁 session，调用 01 nextStreamSeqInTx 取得唯一新序号并写事件仓储，不发送 Redis 直到 commit。01 路径切换/受理/归档/整会话删除调用；03 写 sources/delta/terminal/usage；消息软删不新造事件，按删除水位剔除旧流数据。事件 payload 只存对本人可见投影，禁止原始 provider 载荷或签名 URL。
- 03 StreamReader.readAfter(sessionId,afterSeq,limit,deleteRevision) → ordered events 或 GAP；只读 PG 已提交数据，有界，旧删除水位必须快照恢复。01 不实现另一个 stream store。
- 03 ContextMeter.measure(FrozenPath,modelConfig) → ContextUsage；只读，无外部模型调用，不保证计量时返回 UNAVAILABLE；03 最终请求再次计算；01 只消费展示。03 UsageProjection.readAnswerUsage(answerVersionId) → QueryTokenUsage，从实际 attempt 聚合；01 查询时按同快照读取。04 不另算单答 Token。

## 02 ↔ 01/03

- 02 SourceAccess.verifyOrigin(actorId,OriginInput) → OriginSnapshot；DIRECT 无来源；COURSE/SECTION/MATERIAL 校验 I02 当前正式资格并冻结真实归属，未知 503。01 调用后在受理事务中按锁序重验；不授予未来访问。
- 02 DependencyAccess.probe(DependencySet) → ProbeStamp；在事务外仅必要 OSS HEAD；lockAndValidate(actorId,sessionId,expectedDependencies,stamp) → VALID|INVALID(reason)|UNAVAILABLE；先按稳定资料/版本 ID 锁，由 01/03 锁 session 后核验绑定及探测指纹（02 不直接访问 session 表；提供 lockSourcesInTx 与 validateLockedDependenciesInTx 两段端口），归档事务不得持 session 后再取资料锁。依赖包含所有本次使用历史源/附件及目标原版本。01 收到 INVALID 在本事务归档；UNAVAILABLE 回滚。03 出站前使用同一端口重新核验冻结输入、不得将已替换资料送出。
- 02 Attachments.lockConfirmedInTx(actorId,sessionId,List<attachmentId>) → List<AttachmentRef{attachmentId,objectRef,mediaType,sizeBytes,expiresAt}>，保留输入顺序、拒绝重复/跨会话/过期；调用者 01 独占 qa_question_attachment 关联写入。02 确认表只归 02。02 Attachments.readForGeneration(actorId,sessionId,attachmentRefs,budget) → PreparedMedia{textSegments[],mediaRefs[],missing[]}; 实际媒体读取在事务外并受控，锁内复核引用/期限。短暂异常不伪装缺失。返回文本及图像字节只能供本次请求、不可进 MQ/Redis。
- 02 SourceMedia.readForEvidence(actorId,List<EvidenceLocator>,mediaBudget) → PreparedMedia；按资料版本/文件/冻结关联读取，不凭页码猜图片；03 按预算及资格选实际发送证据。02 CitationAccess.open(actor,sessionId,answerVersionId,citationId) 调 01 readOwnedCitation（01 校验会话/回答，调用 03 CitationReadPort.readByAnswer(answerVersionId,citationId) 取得不可变引用；03 不接受客户端自报 owner），精确版本/文件/locator 转既有资料打开端口。03 保存本轮真实发送的不可变 citation 关系，02 不写 qa_citation；01 提供读取/归属，02 独占 HTTP QA-08。
- 03 RagEvidence{evidenceId,materialId,materialVersionId,materialFileId,chunkKey,scopeKey,modelGeneration,publicationEpoch,sourceRevision,locator,text,mediaRefs[],rank}；固定候选必须与当前 PG 活动 scope 同代，ES hit 仅 ID/score，文本/定位从 PG search_vector_snapshot 读取并核对。03 复用 I02 SearchIndex.bm25/knn，不调用课程聚合搜索 API。

## 03 ↔ 04

- 04 在既有 ModelBudgetPort 与账户额度服务上补 AccountBudget.precheck(actorId,budgetMode) → ALLOW|EXHAUSTED(retryAfter)|UNAVAILABLE（不开户/占用）；authorizeInTx(AttemptAuthorization{callId,actorId,budgetMode,pricingVersion,estimatedCost,providerPermitId,sendBefore,taskId,executionEpoch}) → Authorized{windowIds,epochs,pricingVersion}|EXHAUSTED|CONCURRENCY_LIMITED|STALE；调用方 03 按约定锁序协调同事务 model_attempt 一次性出站授权，04 写预算表，03 写 attempt，任一失败回滚。I02 查询 Embedding 也使用同一端口和账本，保持原归属及缓存不扣规则；如 #112 的签名不同由共享基线对齐，不建第二套账。
- 04 AccountBudget.updateInFlightInTx(callId,monotonicTrustedCost) 替换保守占用；settleInTx(callId,actualUsage?,actualCost?,terminalReason) 按原两个窗口、计价版本及 reset epoch 一次释放/结算；可信部分可结算，未知释放，晚到诊断不得补扣。授权先于 reset 的回执只写旧账；reset 先提交则新授权用新代。03 attempt 终态与预算结算同事务。
- 03 ModelUsagePort（现有 course-contracts）扩展 purpose=QA_PLAN/QA_QUERY/QA_RERANK/QA_GENERATION（PLANNING 如实际调用）、provider+model、cacheHitInputTokens、sent 事实；保留 I02 原 purpose、provider＋model 筛选与日桶、预留恢复后发送未确认的统计口径。03 所有 operation 独占实际调用事实写入；04 只读 summarize/read 同窗一致聚合，不写 model_attempt。原 EmbeddingService 写入经共享事实 writer 收敛，不为迁移架构增加 #111。
- 01 QuestionActivityPort.read/consume 供 04：{eventId,actorId,actorRole,countsAsStudent,sessionId,questionId,questionVersionId,courseId?,sectionId?,materialVersionId?,occurredAt}；首次接受 ASK 新逻辑问题事务一次事实与 Outbox；EDIT/REGENERATE/重放不增。04 只聚合幂等回执；不重复学习访问事实。
- 01 QaFeedbackEvidence.bindInTx(feedbackId,actorId,targetType,targetId) → EvidenceBinding{fingerprint,questionVersionId,answerVersionId,citationIds,relatedMaterialIds}，先 session 锁并校验本人、有效未删未归档、可反馈版本；与 04 feedback insert/unique/通知同事务。已存在业务指纹返 FB-4409；失败回滚证据。01 readFeedbackEvidence(feedbackId,viewer) → ReadOnlyEvidence（引用内容从 03 CitationReadPort 按绑定 citationIds 批读），04 提供当前授权处理人资格；仅绑定范围、软删后原证据可保留，非授权管理员只看摘要。无跨用户会话查询。04 不直查 QA 私表。

## 独立替身

统一 fixture 中每个 ID 代表稳定业务对象。01 用 fake 03 intake/event/context/usage + fake 02 授权 + 04 budget precheck；02 用 fake 01 session/citation reader、03 evidence + 本地 OSS 替身；03 用 fake 01 mutation/read、02 dependency/media、04 budget + fake provider，真实 PG/MQ/ES/Redis 隔离测试；04 用 fake 01 evidence/activity、03 usage、真实本域 PG。各方断言请求、响应、事务回滚及 stale/no-op；替身只在 test source / 浏览器测试 server，联调时移除生产接缝，不把 05 作为补定义阶段。

## I03-03 生成选项与依据契约调整

- **01 → 03**：ASK、EDIT、REGENERATE 独立提交 `options`。省略 `queryRewriteEnabled` 默认为 `false`，省略 `thinkingLevel` 由服务端按所选模型解析。显式档位需符合所选供应商能力。01 的请求去重计入规范化的调用者选项。03 在受理事务内持久化 requested/effective 选项及模型、模板和配置版本。执行、异步回执与自动重试使用同一快照。编辑和重生成生成新的回答版本，历史版本照原快照恢复。01 承担问答工作区入口、设置、同键重放语义及 QA-05 历史投影。
- **02 → 03**：每轮继续验证冻结范围和历史依赖。03 将来源和可用媒介按用途组装，通过 02 端口取得当前获准的文本与图像。当前主动上传的附件优先。历史附件须匹配冻结路径且在出站前重验。图片缺失时，剔除任何仅能由该图片支持的证据，区分缺失和服务故障。
- **03 → 04**：规划、查询 embedding、重排和回答沿用统一模型用途、账本、供应商准入及尝试记录。独立记录规划是否执行、回退原因及供应商实报用量。Thinking token 保留供应商计量口径，汇总避免重复累计。实际执行选项通过回答版本读取，统计无需接触原始提示词和附件。
- **03 冻结与执行**：Rewrite OFF 直接走原问题，ON 使用有界、范围内的结构化规划。允许回退的规划失败保留轨迹，依赖故障、授权失败和额度不足分别处理。V84 的候选批次恢复与出站复核继续适用。阈值和历史增强沿用应用统一环境配置并参与版本冻结，校准依据见实验记录。
- **03 → 01/02**：Prompt 中的证据编号与 SSE、QA-05 以及历史恢复共享回答版本范围内的 ordinal。发送证据、实际被引用证据和来源变化分别记录。通用内容段不绑定资料引用。引用类型及编号需在流式解码时校验，首正文之前发送依据变化，随后可从同一一致性快照恢复。供应商原始 `reasoning_content` 不进入用户视图。
- **05 与运行角色**：#121 按真实前端、#118、#122、#124 的联合候选版本验收，覆盖 #125 的 API 受理、Worker 执行和 Scheduler 恢复。正式质量对比采用 Q-01 每组至少 30 次有效测量，单报预热和失败。首轮默认路径仍按 p95 ≤ 5 秒验收，开启 Rewrite 或提高 Thinking 的路径分别报告延迟与成本。
