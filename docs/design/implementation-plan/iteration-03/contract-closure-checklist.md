# I03 共享契约封板门禁

本设计 PR 为评审输入，不是已完成的机器契约。I02 合入基线已核对为 `a9d1ff56`。03 按以下已知差异统一落地机器契约；评审合入同一共享基线后四条业务线独立开始。

- [ ] 根据下表对齐二次增量，冻结各模块可执行契约；D1—D7 优先，统一 [公共契约](00-public-contract.md) 的 `thinking:string|null`、`content:string`、delta `{answerVersionId,channel,textAppend}`、sources 依据分离与 A-32 D7 基线；实测当前索引粒度与派生图关联，缺失部分走既有资料提取与索引代。
- [ ] 实际 OpenAPI 源（backend/backend-app/src/main/resources/static/openapi.json）登记 QA/额度新操作与 A-13／A-14、FB/ST 扩展，x-iteration I03 / planned，生成 TS 及 shared props/routes；HTTP/SSE schema 正反例，原 I02 不破坏。更新 actual D0 源冲突、基线索引。**本轮 Kd 不改生产代码/OpenAPI/生成客户端，须由 K 实现批次完成并复验。**
- [ ] 实际 Java DTO/ports/enum/codec 与 test fixtures（从 cross-slice-contracts 一次落地），无循环依赖/生产 stub；四条线均可在测试源集注入固定契约替身。目标类型见 `cross-slice-contracts.md`：`QaLlmCall/QaLlmMessage/QaLlmObjectRef`、`QaMediaPort.InlineMedia.objectId`、`RagMessage.ImagePart.objectId`、`QaViews.AssistantMessageView(thinking,content)`、`StreamEvents.Delta(channel,textAppend)`、`ReadOnlyEvidence.answerContent`。
- [ ] PostgreSQL 列级约束、实际类型、所有者、迁移号/前置 FK/事务顺序；按 [存储契约](storage-contract.md) 核对空库 V1—V10 共 10 份基线、现行原文/引用/只读一致性检查与业务约束；不保留旧版本/旧数据兼容路径，不猜迁移号、不写空迁移、不删除 seed；本地隔离 PostgreSQL 空库验证通过，发布候选证据待登记。
- [ ] MQ 路由/信封/事件最小 payloadRef、dispatch/epoch/ACK、Redis 键/TTL/故障与 env dev/prod/example、Nginx SSE 不缓冲。
- [ ] fixture 覆盖：受理重放、分支过期、附件失效/未知、引用错误、预算耗尽/在途、原费率快照、变更费率、缓存计价和未知用量、旧 epoch、批次缺口/重复、终态/失败、反馈权限与统计；v3 补空思考、双通道、跨帧 cite、稀疏编号、多轮、失败回放、真实 callId/对象引用、PLAN 未调用、D7 SELECTED/ALL/旧请求/读视图/幂等冲突。提供/消费方用同一 fixture，运行 Maven contract tests + pnpm check:contracts；记录真实命令/结果（设计源测试见 `frontend/packages/contracts/test/i03-design-contract.test.mjs`，生产消费方更新后须重跑）。
- [ ] 每个 owner 独立路径：01 fake 02/03/04；02 fake 01/03；03 fake 01/02/04/provider；04 fake 01/03；05 真实协作。明确共享文件唯一写入者 03；无需要等待其他切片生产代码的测试依赖。
- [ ] 四人评审任务卡与契约；缺口按 SOP 开 issue 暂停受影响部分，公共修订合入后恢复。I03 父/子 issue 待封板创建；本稿不改变 #111 或 I02 状态。

现有基线依据：[I02 README](../iteration-02/README.md)、[I02 封板](../iteration-02/contract-closure-checklist.md)、[D0 QA](../../detailed-design/interfaces/问答与历史.md)、[D0 Model](../../detailed-design/key-designs/模型服务与异步任务.md)、[D0 预算](../../detailed-design/key-designs/账户后台与LLM额度管理.md)、[测试策略](../02-测试策略与依据.md)。所有设计假设、配置名、建议路由与预留编号在共享基线确认后更新，不把本文件勾选当业务交付。


## #114 合并后契约对齐

| 已有基线 | I03 设计必须补齐的增量 |
|---|---|
| 本人额度 `GET /api/v1/account/llm-quota` 已实现，返回 CREDIT 与剩余额度，省略在途金额 | 04 复用本人读取与双窗进度组件，完成 A-13／A-14 扩展及 A-29～A-32；覆盖 reset 并发、审计和旧回执。 |
| 查询 Embedding 已使用 ModelBudgetPort、预算快照和 PostgreSQL 原子结算，过期未确认请求有恢复扫描 | 03／04 复用相同账本，接入生成、重排与问答 Embedding；冻结额度预检、供应商许可、真实出站、结算与恢复的先后关系。 |
| model_attempt 已含预估／实际 credits、授权期限、供应商与模型组合筛选、北京时间聚合 | 03 增加 QA 用途、缓存命中原始计数及发送确认；04 延伸 ST-05～07，保留 I02 聚合与分页语义。 |
| 正式资料打开事实已记录本人 visit、课程／节、引用及实际文件版本；资料纠错校验该证据 | 02、04 保留正式节引用的现有规则，另封板 QA 引用／附件的凭证、只读证据及反馈绑定，不能用页面版本代替打开事实。 |
| 关键词搜索已有共享构建、服务端最长 24 秒与客户端 28 秒期限 | 03 复用现有检索和向量快照，通过内部端口读取细粒度证据；异步问答与 SSE 使用独立任务截止和回放契约。 |
| #76 的目标环境发布验收已移交 | 05 封板维护态、排空、同 SHA seed、重启、核验后切流顺序，保留双方隔离验收及生产实测证据。 |

I03 设计封板以 01～05 的共享接口、权限状态、数据归属、事务与恢复、配置与可观测性、正反例及验收责任均可追踪为出口。文档、OpenAPI、生成类型、编译通过的共享端口与合同测试分开记录。
