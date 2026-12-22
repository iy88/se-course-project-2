# I03-04 问答反馈、额度管理、统计及通知

负责人：孙含佳 @shjj11。复用 I02 反馈/统计/通知与 #112 账号双窗预算。拥有 A-29–32、本人额度组件、FB/ST 扩展、管理端与问答挂载组件，不写 QA 消息/模型调用事实，不新增通知中心或第二额度账本。

1. 扩 answer_error/citation_issue，目标精确 answerVersionId/citationId，调用 01 bindInTx/readFeedbackEvidence；同会话锁下冻结证据并写既有 feedback，业务指纹跨状态唯一，已存在引导原反馈异议；归档/删除先提交拒绝，先反馈后删除仍可合法读。QA-09 最小投影只含绑定范围的问题原文、回答 `answerContent`（唯一 `content` 原文，强制不含 `thinking`/规划/上下文/未绑定引用）及绑定 CitationView；管理端只读证据复用共同安全 Markdown 渲染，未接手管理员只看摘要。沿 D0 分派：答案/引用反馈由管理员处理，涉及资料修订走已有流程；维护人按实际反馈授权。现有待处理/处理中/已回复、接手/改派/异议/复核及通知 registration 复用，不额外重复提醒。
2. 在 #112 已完成的实际 account 预算 schema/端口上补齐管理与通用模型接入。A-29 管理详情，A-30 策略，A-31 更新策略+全量 epoch reset，A-32 按 D7：SELECTED 请求为 selectedAccounts[{accountId,expectedAccountResetEpoch}] + expectedPolicyRevision + expectedGlobalResetEpoch + reason，拒绝旧 accountIds；ALL 保留 RESET_ALL_USERS 确认词且不遍历用户；同键原结果优先、旧/new 指纹规则、同键异负载 409、策略/全局/账号 epoch 冲突整批 409 ACCOUNT_SELECTION_STALE 无部分提交；正常消费/窗到期/启停/学生-教师转换不误拒绝；不得用 rowVersion 做基线。生产 .env 仅初始化空策略，PG 权威；5h/7d 独立首次授权锚定，已结算耗尽与在途限制分开，原窗口软结算、未知释放、旧 epoch 回执只历史；沿用 CREDIT 与授权时的费率快照。02/03 不写额度表；通过 Fake AttemptAuthorization 测本域事务。管理员及系统豁免但仍共享供应商限额；待批教师受学生额度。
3. A-13/A-14 管理端账户查询/详情扩展额度摘要及同一读视图的策略 revision、全局 reset epoch、每账号有效 accountResetEpoch（与 A-29 同口径，无状态行投影默认 1 且查询不插行），筛选/排序按 D0，统一分页上限；复用 GET /account/llm-quota，由账号设置与问答侧栏共用查询和剩余比例口径，管理员豁免时不请求，刷新在进入/恢复焦点/生成终态/reset 后，非定时轮询。A-32 前端固定首次勾选批次基线与跨页全局基线，后台刷新不静默替换旧选择；409 明确整批未生效并提供刷新，重新确认后用新幂等键，禁止自动续交；成功响应丢失用原键原负载取回。
4. ST-05 消费 01 新逻辑提问事实，首次 ASK 一次，EDIT/REGENERATE 不增；只 STUDENT（非待批教师）计学生汇总；引用展示/提问不计资料访问。ST-06/07 扩真实 QA 模型 purpose/operation/provider+model/缓存 Token（若供应商实报）；读 03 ModelUsagePort，同一窗口全量聚合及稳定分页，北京自然日，前端成功缺日补零，未知独立计数，模型失败不阻断学习统计。统计只读调用元数据与用量（D5），不读取提示词/回答正文。
5. 交付回答/引用反馈组件、我的反馈与管理只读证据（复用 01 renderer 与 `thinking/content` 原文安全解析）、用户额度组件、账户管理/策略（D7 基线与冲突交互）、统计 UI；共享路由和挂载由 03/01 接线。通知深链按既有反馈入口，重复消息不重复入箱、不改读态。

独立验收：Fake QA evidence/activity/model usage；真实 PG 多连接验证反馈-删除顺序（本域替身断言锁交接、05 真链）、业务去重/权限/异议/通知回滚、额度双窗同时和独立到期、reset 与授权并发、旧窗软结算、未知释放、同 attempt 重放、管理员豁免、同 provider+model 筛选、统计 0/unknown、已发送与未发送区别。前端 mock 真实截图与窄屏、失败态、批量确认。05 真模型与真实 QA 接入复验。
