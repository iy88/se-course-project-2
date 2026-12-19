# I03 共享契约封板门禁

本设计 PR 为评审输入，不是已完成的机器契约。I02 实际未完成时可评审，但不得用假设 SHA 直接开业务分支。03 在 I02 完成后核对 #76/#112 及实际 schema/ports，统一完成下列项目；评审合入同一共享基线后四条业务线独立开始。

- [ ] 固定 I02 最终 main SHA；核对预算表/一次出站/供应商准入连续性、model_attempt sent 字段、MaterialPorts 冻结图文能力及真实索引粒度；记录差异，不复制旧 D0 索引/账本。
- [ ] 实际 OpenAPI 源（backend/backend-app/src/main/resources/static/openapi.json）登记 QA/额度新操作与 FB/ST 扩展，x-iteration I03 / planned，生成 TS 及 shared props/routes；HTTP/SSE schema 正反例，原 I02 不破坏。更新 actual D0 源冲突、基线索引。
- [ ] 实际 Java DTO/ports/enum/codec 与 test fixtures（从 cross-slice-contracts 一次落地），无循环依赖/生产 stub；四条线均可在测试源集注入固定契约替身。
- [ ] PostgreSQL 列级约束、实际类型、所有者、迁移号/前置 FK/事务顺序；冻结当前表差异；每切片独立空库验证；共享 FK 后置；不写空迁移、不删除 seed。
- [ ] MQ 路由/信封/事件最小 payloadRef、dispatch/epoch/ACK、Redis 键/TTL/故障与 env dev/prod/example、Nginx SSE 不缓冲。
- [ ] fixture 覆盖：受理重放、分支过期、附件失效/未知、引用错误、预算耗尽/在途、旧 epoch、批次缺口/重复、终态/失败、反馈权限与统计。提供/消费方用同一 fixture，运行 Maven contract tests + pnpm check:contracts；记录真实命令/结果。
- [ ] 每个 owner 独立路径：01 fake 02/03/04；02 fake 01/03；03 fake 01/02/04/provider；04 fake 01/03；05 真实协作。明确共享文件唯一写入者 03；无需要等待其他切片生产代码的测试依赖。
- [ ] 四人评审任务卡与契约；缺口按 SOP 开 issue 暂停受影响部分，公共修订合入后恢复。I03 父/子 issue 待封板创建；本稿不改变 #111 或 I02 状态。

现有基线依据：[I02 README](../iteration-02/README.md)、[I02 封板](../iteration-02/contract-closure-checklist.md)、[D0 QA](../../detailed-design/interfaces/问答与历史.md)、[D0 Model](../../detailed-design/key-designs/模型服务与异步任务.md)、[D0 预算](../../detailed-design/key-designs/账户后台与LLM额度管理.md)、[测试策略](../02-测试策略与依据.md)。所有设计假设、配置名、建议路由与预留编号在共享基线确认后更新，不把本文件勾选当业务交付。
