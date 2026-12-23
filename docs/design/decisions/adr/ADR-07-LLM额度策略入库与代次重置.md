<!--
Version: 0.1.2
Version-Datetime: 2026-12-05T17:00:00+08:00
-->

# ADR-07 LLM 额度策略入库与代次重置

| 字段 | 内容 |
|---|---|
| 编号／标题 | ADR-07／LLM 额度策略入库与代次重置 |
| 协作入口 | [Issue #32](https://github.com/iy88/se-course-project-2/issues/32)、[Q-02](../questions/Q-02-LLM业务预算范围与额度.md) |
| 背景 | 生产 `.env` 提供初始额度，学生和教师均受限，管理员需要在线调整并对部分或全部受额度约束账号 reset；应用可多实例滚动启动，不能因重启覆盖在线策略，也不能同步逐个更新大量用户 |
| 比较 | A. 每次启动以 `.env` 覆盖数据库并重置全量；B. 每次策略/reset 遍历更新全部用户；C. `.env` 只在策略表为空时原子初始化，数据库策略为运行时事实，全局 reset 用单调 epoch，部分 reset 用账号 epoch |
| 决定 | 采用 C。`account` 模块拥有策略、账户额度状态、预留和 reset；`model` 按模型的输入、输出及缓存命中费率折算 credit 并通过应用接口预留／结算；每次 attempt 保留 `pricingVersion`，预留保存授权时的费率快照。计价版本由后端和费率一起配置，A-31 拒绝客户端传入计价版本。管理员只调整单例策略的两个额度并推进 `configRevision`／`globalResetEpoch`；全量 reset 只推进全局 epoch；部分 reset 按 D7 请求的 `selectedAccounts[{accountId,expectedAccountResetEpoch}]`、`expectedPolicyRevision`、`expectedGlobalResetEpoch` 基线，在同一锁序内复核策略/全局/每账号有效 reset epoch 后按 account ID 锁定整批提交，任一失效整批 409 `ACCOUNT_SELECTION_STALE` 或策略冲突，不部分提交。A-13/A-14/A-29 同一读视图提供三 epoch，无状态行投影有效账号 epoch=1 且查询不插行；不得以消费变化的 rowVersion 替代 reset epoch。ALL 与 A-31 原语义不变；幂等指纹包含排序账号代次对、策略版本、全局代次、范围和理由，先重放已提交同键同负载，异负载 409 冲突。 |
| 出站与 reset 的分界 | 采用 PostgreSQL 原子出站授权提交，与 reset 遵循同一锁序。reset 先提交时未授权尝试须按当前窗口重新判断；授权先提交时保留旧代次在途资格。锁外发送。依据 [PR #39 评审](https://github.com/iy88/se-course-project-2/pull/39#issuecomment-7434441959) |
| 理由 | 保护管理员在线调整不被重启覆盖；全量 reset 是 O(1) 原子提交；旧预留不再参与新代次准入，已授权调用可独立收口；单账号查询可按 account ID 分页，避免全表批量写 |
| 代价 | 准入与授权均读取策略行和账号状态；按原窗口 ID 保留未结预留和历史，以支持普通换窗、reset 后回执与未知调用对账 |
| 验证 | 以 [TC-QM](../../test-cases/LLM额度管理.md) 验证多进程初始化、在线调整后重启、双窗软结算、部分／全量 reset 的两个授权时序、授权后崩溃和未知回执 |
| 确认 | 2026-12-05 用户确认生产单 `.env`、在线调整入库、即时全量 reset、定向与全量 reset、首次出站授权启动双窗口；已确认，纳入 DB-01 |
| 重新评估条件 | 额度改为多租户或按套餐配置、数据库策略读取成为显著热点、或 reset 需要暂停/取消已在途任务 |
| 替代关系 | 细化 ADR-06 的模型预算部分；不改 ADR-03 的供应商选型和 ADR-04 的通知 outbox |
