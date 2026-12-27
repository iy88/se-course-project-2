<!--
Version: 0.1.14
Version-Datetime: 2026-12-27T16:30:07+08:00
-->

# 账户后台与 LLM 额度管理

D0 设计，关联 Issue #32 及 TASK-002 的账户启停功能。本文增加学生与教师 LLM 额度的数据库策略、滚动窗口、管理员在线调整、定向／全量 reset、每用户用量和后台账户管理页。账号业务额度归 `account` 模块，模型调用与供应商配额见[模型服务与异步任务](模型服务与异步任务.md)，公共预算类型见[公共运行时接口](../interfaces/公共运行时.md#模型用量与预算接口)。

架构取舍见 [ADR-07](../../decisions/adr/ADR-07-LLM额度策略入库与代次重置.md)。

| 归属 | 职责 |
|---|---|
| `account` | 账户检索、启停、额度策略／窗口／reset、管理员管理接口和每用户额度用量 |
| `model` | 按出站授权的费率计算 credit，提交预留／结算／释放，保存 attempt、供应商用量和系统 credit／用量观测；不直接修改 account 额度表 |
| `backend-app` | 装配管理员 HTTP 接口、Session／CSRF、异常映射和执行器 |
| `database-migrations` | `account` 迁移前缀下的策略、状态、预留、reset 与变更表 |

## 范围与角色

- 学生、待批教师和获批教师发起的模型调用使用账号额度。
- 管理员发起的调用不消耗账号额度，但仍记录 Token、credit 和调用结果。
- 资料定时索引、恢复、对账和模型探测等系统调用不消耗账号额度，但仍进入全站用量和 credit 观测。
- 新增账户、启用／停用、角色或教师资格变化不自动 reset 额度。额度 reset 是独立管理动作。
- 测试、CI 和本地自动化不调用真实模型，预算视为部署配置，不在 D0 决定具体数值。

## 额度窗口

额度以 credit 记账，按模型及 Token 类别的费率折算。每次出站授权保留 `pricingVersion` 与费率快照。同时保存输入／输出 Token、图像输入、Embedding Token、Rerank 查询／文档数和调用次数。两个窗口都按账号独立滚动：

1. 生产 `.env` 首次初始化额度，管理员在线调整额度或执行 reset 后，7 日与 5 小时用量均为 0，两个窗口均未开始。
2. 该账号第一次成功出站授权（首次占用额度；因额度不足被拒绝的请求不算）时，同时记录两个窗口起点：7 日窗口 `start + 7d` 结束，5 小时窗口 `start + 5h` 结束。此后若调用在发送前取消，已启动的计时仍保留，避免通过反复预留／释放规避窗口。
3. 5 小时窗口到期后，账户在 7 日窗口内下一次成功出站授权在原 7 日计时下开启新的 5 小时窗口。
4. 7 日窗口到期后，下一次成功出站授权在当前 5 小时窗口下开启新的 7 日窗口。
5. 出站时对每个当前窗口计算 `balance = max(0, limit - settled)`，到期或尚未开启的窗口按空窗判断。任一余额为 0 时返回 `429 MODEL_BUDGET_EXCEEDED`；Retry-After 取耗尽窗口的到期时间，两窗耗尽时取较晚者。两窗余额均大于 0 时，若任一窗口的在途占用达到该窗余额，返回 `429 MODEL_BUDGET_CONCURRENCY_LIMITED`；等待在途变化后重试，窗口到期时间不作为这类错误的重试承诺。只有两窗已有在途占用各自严格小于余额才允许出站。本次请求的估算不参与本次比较，授权通过后登记为在途占用，供后续请求使用。
6. Reset 清空当前两窗的用量、起止和欠额，按作用域推进账号或全局 epoch。下一次成功出站授权重新同时启动两窗。

时间保存为 `timestamptz`，后台显示使用 `Asia/Shanghai`。窗口为 `[start,end)`，锁内按数据库当前时间判定到期。普通换窗只换对应窗口的当前指针。首次成功出站授权开启尚未开启或已到期的窗口。授权在同一事务检查余额并登记本次估算为在途占用；拒绝不开窗、不登记占用。后台受理只预检已结算余额，最终判定在出站授权。

同一调用的在途 credit 优先使用供应商可信、单调的累计用量进度；无可靠进度时沿用保守估算。单一 attempt 的新进度替换旧占用，不重复累加。部分用量未经确认足以换算累计 credit 时，沿用估算。每个窗口仅汇总绑定本窗且属于当前 reset 代次的在途占用；已关闭窗口的占用留在原账，另一原窗仍活动时继续计入该窗。终态结算与释放同时提交；无可信用量时直接释放预留。

### 已授权调用的软结算

调用按出站授权时绑定的两个原窗口和原计价版本元数据结算，credit 按出站授权时的费率计算。收到可信实际用量后，在同一事务释放该调用在两个原窗口的全部当前在途占用，使用一个 `attemptId` 更新账目和系统实际用量。按处理可信实际用量的结算事务在锁内取得的数据库时间判定窗状态。即使供应商在原短窗内已结束，回执延迟到短窗到期后才完成结算时，仍按原短窗剩余额度封顶。结果按正常业务流程返回，额度差额不改变供应商结果。

| 情形 | 结算规则 |
|---|---|
| 原 5 小时窗口仍有效 | 原短窗记实际用量；实际用量造成超额时只压缩该原短窗内新调用的可用额度 |
| 原 5 小时窗口已到期 | 在释放本次预留后，原短窗记 `min(实际 credit, 原短窗剩余额度)`；其余 credit 只体现在原 7 日窗口的实际用量中。原短窗足够时记全量，其余为零 |
| 原 7 日窗口仍有效、已到期或已换周 | 原周窗均记完整实际用量一次，已涵盖短窗覆盖不了的部分。超过原周窗上限的实际 credit 仍入原账，保留超额；旧周窗内的新请求仍按其剩余额度判断 |
| 管理员 reset 已推进任一绑定 epoch | 旧调用只结算到原 attempt、旧窗口历史和全站实际用量，释放原预留，当前代次用量、欠额和窗口指针均不变 |

7 日与 5 小时是同一调用的两个限额视图，系统用量按 `attemptId` 聚合一次。超额只属于发生超额的窗口，活动窗口欠额为 `max(0, settled - limit)`；换窗不结转欠额，结算、对账与释放均不开新窗。已发送调用优先按可计价的终态回执结算。明细缺失时采用锁内可信在途用量，缺少可信用量时释放预留并标记未知。重复回执返回原结算结果，迟到回执用于诊断。

## 生产配置初始化与在线策略

生产应用使用以下额度和计价版本配置。

```text
APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT=150
APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT=30
APP_LLM_QUOTA_PRICING_VERSION=<version>
```

启动时必须提供两个额度、计价版本、模型标识和五项费率。生产样例的 7 日和 5 小时初始额度分别为 150 和 30 credits。开发样例显式配置 7 日 6,250 credits 和 5 小时 1,250 credits。

启动时由 `account` 模块在单个事务中执行数据库策略初始化：

1. 启动前校验全部策略配置。策略表为空时，使用事务 advisory lock 与单例约束串行化多进程初始化，插入 `revision=1`、`globalResetEpoch=1` 的初始策略，并写入 `BOOTSTRAP_ENV` 变更记录。额度为正有限 credit（最多 6 位小数），单位固定为 `CREDIT`，计价版本必填。
2. 策略表已有记录时，以数据库为事实源，不使用 `.env` 覆盖管理员在线调整；若 `.env` 与数据库不同只输出脱敏配置差异，不写额度、不 reset。
3. 对现有额度阈值的修改走管理员 A-31。部署费率及计价版本由后端配置生效，已授权尝试沿用原费率快照。
4. 测试／CI 没有有效模型凭据时仍可用替身验证策略读取，但不得使用真实供应商。流水线配置校验发现真实模型 Key 或真实模型端点时失败。

`APP_LLM_QUOTA_PRICING_VERSION` 与各模型费率由后端统一配置。策略查询、新调用授权及管理操作审计均使用生效的版本。数据库策略行保留初始化时的版本。供应商、模型标识和操作类型须匹配配置的费率，否则拒绝出站。调整费率时各实例须同步更新版本，已有预留按原快照结算。

模型费率按各 `DASHSCOPE_*_MODEL` 对应的 `APP_LLM_QUOTA_*_CREDITS_PER_MILLION_TOKENS` 配置，支持六位小数，实际消耗精确到十二位小数。Embedding 与 Reranker 按供应商计费总 Token 使用输入费率。生成调用将缓存命中 Token 从输入总量扣除，再分别应用普通输入、输出、缓存命中费率。已有额度窗口与预留在重启时保留，旧预留按授权快照结算。

开发样例依据北京百炼按量目录价，以 `qwen3.8-flash` 的 1 万普通输入 Token 定义 1 credit，对应 ¥0.008。每百万 Token 的生成普通输入、输出和缓存命中费率分别为 100、337.5 和 12.5 credits，Embedding 与 Reranker 输入分别为 15.625 和 62.5 credits。5 小时 1,250 credits 对应 ¥10，7 日 6,250 credits 对应 ¥50。目录价对应的是账面额度，受出站预留与实际回执差异影响，允许最后一笔结算超过窗口余额。[生成价格](https://help.aliyun.com/zh/model-studio/qwen3-8-flash) · [Embedding 价格](https://help.aliyun.com/zh/model-studio/qwen3-7-text-embedding-flash) · [Reranker 价格](https://help.aliyun.com/zh/model-studio/qwen3-7-text-rerank)

管理员在线调整在同一事务中锁定单例策略行，校验 `expectedRevision`、额度和理由，只更新两个额度，递增 `configRevision` 和 `globalResetEpoch`，写策略变更记录。提交后所有旧策略 revision、旧全局 epoch 下的窗口和预留立即失效，不需要遍历所有账号；下一次访问自动按新策略建立未开始的空窗口。

## 本人额度面板

学生、待批教师和获批教师通过 `GET /api/v1/account/llm-quota` 在账号设置查看两窗的上限、已结算、可用额度、百分比和北京时间到期时间。问答侧栏复用同一本人查询和状态投影；问答终态使缓存失效，回到窗口会重新读取，两处也可手动刷新。响应为 `no-store`，按当前身份匹配 `accountId`。`ACTIVE` 且 `remainingCost=0` 显示暂时占满、稍后重试，`EXHAUSTED` 显示已结算耗尽和到期时间；未开窗与读取失败分别展示。读取不创建额度状态行、不开窗。管理员在两处查看最近 5 小时和 7 天本人已发送的豁免调用用量。以 ∞ 标示不限额，展示已知 credits 和缺失成本的调用数，统计口径见[本人模型额度](../interfaces/账号与身份.md#本人模型额度)。

## Reset 作用域

| 范围 | 行为 | 并发与恢复 |
|---|---|---|
| 部分用户（D7 SELECTED） | 请求带 `selectedAccounts[{accountId,expectedAccountResetEpoch}]`、`expectedPolicyRevision`、`expectedGlobalResetEpoch`、reason；最多 100 个不同受额度约束的非管理员账号（启用/停用均可）；按 accountId 升序锁定额度状态并复核策略 revision、全局 epoch、每账号有效 reset epoch 与资格，全部通过后将两窗口用量归零、清空起止/欠额，逐账号 reset epoch 仅加一，写逐账号 reset 记录/批次审计 | 全局 epoch 变化、任一选中账号 reset epoch 变化、账号消失或不再适用、或策略 revision 过期时整批无重置/无成功审计/无部分提交并返回 409（策略冲突 `QUOTA_POLICY_REVISION_CONFLICT`，选择过期 `ACCOUNT_SELECTION_STALE`）；同幂等键同负载先重放原回执，同键异负载 409；正常消费/窗到期/启停/学生-教师适用角色互转不使选择过期；不得以 rowVersion 替代 reset epoch |
| 所有用户 | 不遍历用户行；锁定策略行后递增 `globalResetEpoch`，写全量 reset 记录，对学生和教师逻辑生效 | O(1) 事务，提交即为全局生效；旧账号状态和旧预留通过 generation 不匹配自动失效 |
| 策略调整 | 修改两个额度并同时执行全量 reset | 与 reset-all 共用策略行锁；旧页面使用过期 revision 时 409 |

Reset 保留历史调用、用量和账号启停。供应商出站的分界是 PostgreSQL 中 `PREPARED → OUTBOUND_AUTHORIZED` 的原子提交（COM-COST-06），提交时固定 attempt、策略及 reset 代次、原窗口、费率快照和任务执行代次，并登记在途占用。供应商许可在事务外获取。只有收到首次授权提交确认的有效执行者可以在发送期限内出站一次。

- **Reset 先提交。** 尚未授权的尝试按新策略和当前模型费率重新估算 credit、按当前两窗重新准入，通过后才原子登记在途及授权。到期窗口同样按空窗复核。预算或并发拒绝均不出站、不开新窗口。
- **授权先提交。** 该调用按旧代次在途处理，即使 reset 提交时还没实际发送。已获授权的有效执行者可以发送，既有业务资格和截止时间仍适用；回执只进入原代次历史和系统用量。授权后的任务接管者不能再次出站。
- **授权后崩溃、提交确认丢失或发送未确认。** 恢复流程在中断或任务到期时结束原尝试，按 COM-COST-02、03 结算或释放预留。已知 Token 和费用与失败终态在同一事务内写回，中断结果保留 `UNKNOWN`，缺失字段保留空值。发送统计仅计入已确认发送的调用。发送前取消时核验未发送凭据。仅在原尝试尚未提交出站授权且任务仍可恢复时，新执行者可重新申请授权。

全量 reset 提交后立即生效。管理员列表与额度读取在投影时比较当前策略 revision／global epoch 与账号行，旧 generation 一律显示为未开始、0 用量、0 欠额；下一次预算准入再原子重建账号状态。

## 数据和事务

| 表 | 关键字段 | 约束与访问 |
|---|---|---|
| `llm_quota_policy` | 单例行、`seven_day_cost_limit`、`five_hour_cost_limit`、`cost_unit`、`pricing_version`、`config_revision`、`global_reset_epoch`、`updated_by`、`updated_at` | 单例约束；额度为正有限 credit（精确到 6 位小数）；`cost_unit` 固定为 `CREDIT`；`pricing_version` 仅作元数据且无费率外键；策略行是学生／教师预算准入与管理员调整的串行点 |
| `llm_quota_policy_change` | `change_id`、旧／新额度、旧／新 revision、旧／新 global epoch、操作者、原因、发生时间 | 只追加；策略调整与业务变化同事务 |
| `account_llm_quota_state` | `account_id`、`policy_revision`、`global_reset_epoch`、`account_reset_epoch`（>=1 默认 1）、当前 7 日／5 小时窗口 ID、最近使用时间、`row_version` | 账号主键；账号状态行按账号 ID 升序锁；旧 generation 不允许更新当前状态；无状态行读视图投影有效 `accountResetEpoch=1` 且查询不插行；`row_version` 随消费/开窗变化，不作 A-32 选择基线 |
| `account_llm_quota_window` | `window_id`、account ID、策略 revision、全局／账号 reset epoch、窗口类型／起止、额度快照、reserved／settled credit | 每次开窗创建独立记录，按账号状态行串行更新；换窗／reset 后仍可按原 ID 核销，引用未结预留的窗口保留 |
| `account_llm_quota_usage` | `window_id`、stage、model ID、pricing version 元数据、attempt count、credit、输入／输出／图像 Token、Embedding Token、Rerank 查询／文档数、unknown count | 唯一 `(window_id,stage,model_id,pricing_version)`；用于 A-29 的分阶段／模型用量和管理页指标，不保存提示词或回答正文 |
| `account_llm_quota_reset_event` | `reset_id`、scope、account_id?、旧／新全局与账号 epoch、旧／新窗口与用量、操作者、原因、时间 | 部分 reset、全量 reset 均留痕；全量记录的 account_id 为空 |
| `account_llm_budget_reservation` | `attempt_id`、account ID、policy revision、global/account reset epoch、pricing version 元数据、7 日／5 小时窗口 ID、reserved／settled／released credit、状态 | 以 attempt 唯一；授权前只准备估算，授权提交后绑定不可变；旧 epoch 结算只写历史，不修改新窗口 |

学生和教师的预留、出站授权、结算与释放通过 `account` 应用接口在 PostgreSQL 完成。锁序为策略行共享锁 → `account_llm_quota_state`（按账号 ID 升序）→ 该账号额度明细 → 如涉及任务，最后按公共锁序锁任务与执行记录，校验有效后更新 Model attempt。首次出站授权或部分 reset 遇到缺失的账号状态行，按同一账号顺序用账号主键原子建行再加锁；但 A-13/A-14/A-29 查询投影不得建行或开窗。部分 reset 使用策略共享锁和同一账号状态行，锁内复核三基线（策略 revision、global/reset epoch 与要求 epoch），任一失效整批回滚。全量 reset／策略调整使用策略排他锁；ALL 与 A-31 原语义不变。所有供应商和 Redis I/O 在事务外。`account` 不依赖 `model`，由 `model` 编排原子授权事务并保存 Model attempt 的授权事实。A-32 SELECTED 幂等键作用域与现有命令表一致，规范指纹含排序后的账号与代次对、策略版本、全局代次、范围及理由；先重放已提交同键同负载，再校验新操作代次，同键异负载 `IDEMPOTENCY_CONFLICT`。

账号额度的权威为 PostgreSQL。Redis 如有额度加速视图，故障时跳过该视图，账号预算读写、准入和结算仍走 PostgreSQL；恢复后按 PostgreSQL 活动预留与结算重建。供应商跨实例限流另有准入，Redis 故障时按[供应商限流规则](运行时资源、配置与可观测性.md#llm-用量与成本控制)阻止新的付费出站。

## 管理员 HTTP 接口

完整字段见[账号与身份接口](../interfaces/账号与身份.md#a-29-账户额度详情)：

- A-13 账户列表支持昵称／邮箱、角色、启停、资格和额度状态检索。按 BR-72，管理员账号的操作区不提供「停用」；A-15 仍在服务端校验目标角色。
- A-13/A-14 的列表项和详情返回同一读视图里的 `policyRevision`、`globalResetEpoch`、每账号有效 `accountResetEpoch`（顶层字段与 A-29 同口径）；这是 D7 勾选基线的唯一来源。无状态行投影 `accountResetEpoch=1` 而不写表；正常消费/开窗/到期/启停/学生-教师适用转换不改变该代次。
- A-14 详情展示基础账号信息与额度摘要。
- A-29 读取单账号额度窗口、用量、欠额和最近 reset。
- A-30 读取当前全局额度策略。
- A-31 管理员动态调整额度策略，同时全局 reset。
- A-32 对选中账号或所有账号执行额度 reset。

额度管理写操作使用有效管理员 Session、CSRF 和 `Idempotency-Key`。A-31 使用 `expectedRevision`，A-32 使用 `expectedPolicyRevision`，部分重置还携带选中账号和全局代次。操作者取自当前管理员身份。A-29 与 A-30 的读取响应带 `Cache-Control: no-store`。

## 账户管理页

管理端账户列表 SPA 路由为 `/accounts`，详情路由为 `/accounts/$accountId`。列表工具栏打开策略与全量 reset 对话框，选择账号后显示按选中记录 reset 的操作。

### 用户与额度

- 搜索框按昵称或邮箱检索，输入至少 2 个字符；空搜索展示分页列表。
- 昵称和规范化邮箱使用大小写不敏感的包含匹配；PostgreSQL 使用受控 `pg_trgm` GIN 索引，查询至少 2 个字符，避免全表模糊扫描。列表允许按 `accountId` 排序。已知 ID 时通过 `GET /api/v1/admin/accounts/{accountId}` 读取详情。
- 快捷筛选：启用状态、角色、教师资格、额度状态、是否已有活动窗口。
- 列表列：头像／昵称／邮箱、角色与资格、启停状态、7 日用量和剩余、5 小时用量和剩余、窗口到期时间、最近使用时间、额度状态。
- 支持按最近使用、7 日用量、5 小时用量、创建时间排序；同值以 `accountId` 或主键稳定排序。
- 每页默认 20、最多 100；不得要求管理员先知道账号 ID 才能查找。
- 行操作：查看详情、启用／停用、重置额度。批量选择后显示已选人数，可一次 reset 最多 100 人。
- 详情显示账号资料、额度读视图、窗口起止、预留、已结算、余量、欠额与最近重置。按调用阶段和模型展示已结算 credit、尝试数和原始计量；A-29 取当前 7 日账，缺该窗时取 5 小时账，每次只聚合一份窗口账。界面用中文展示调用用途和重置范围。

### 额度策略

- 显示当前 7 日额度、5 小时额度、credit 单位、计价版本、policy revision、global reset epoch、更新人和时间。
- 计价版本仅在策略摘要中展示。管理员只能编辑两项额度和操作原因。更新请求含计价版本或其他未声明字段时，接口返回 400，不触发 reset。
- 修改额度时展示“将立即对全部用户执行额度 reset”，要求填写原因并二次确认。
- 全量 reset 与策略修改分开，需在确认对话框输入固定确认文字，防止误点。

### 部分与全量 reset

- 部分 reset 使用当前筛选结果中的显式勾选集合，不提供“按未显示的筛选条件隐含全量”行为。
- 全量 reset 不依赖当前页或筛选结果，使用独立按钮。
- A-32 SELECTED 首次勾选固定当前读视图的全局基线与每账号 `(accountId, expectedAccountResetEpoch)`；跨页勾选保持同一全局基线，后台刷新不得静默替换旧选择。旧版仅传 `accountIds` 的请求 422 INPUT_INVALID。
- 两个操作都先在原生模态对话框中展示影响人数、当前策略 revision、操作原因和“计时将在下次使用时重启”。
- 成功后显示 reset 标识、作用范围和生效时间，并从服务端重新加载列表与策略。
- 409 `ACCOUNT_SELECTION_STALE`／`QUOTA_POLICY_REVISION_CONFLICT` 明确提示“整批未生效”，保存/展示刷新入口但不自动重算并续交；刷新后显示最新状态并需管理员重新确认且使用**新幂等键**。成功响应丢失时用原键与原负载重试取回原回执，不新建操作。
- 表格在窄屏转换为带字段标签的堆叠记录；表头、排序按钮和批量选择均可键盘操作。

原型见 [D-06 账户与额度管理](../prototype-draft/D-06-账户与额度管理.html)。

## 每用户用量与系统指标建议

### 管理事实

每个账号保存当前快照和可追溯 attempts：

- 7 日／5 小时窗口起止、reserved credit、settled credit、remaining、unknown reservation、debt；
- 原始输入／输出 Token、图片输入、Embedding Token、Rerank 查询／文档数、调用次数；
- 最近一次消耗、最近 reset、policy revision、global/account reset epoch；
- 按阶段、模型和窗口聚合的 reserved／settled／released credit 用量，不展示提示词或回答正文。

管理页通过分页查询读取这些事实。不要把 `accountId` 放进 Prometheus／Micrometer 标签。

### 运营指标

建议在数据库和管理查询提供：

- 有活动窗口的学生／教师账号数、7 日额度使用率分布、5 小时额度使用率分布；
- 额度不足账号数、按 7 日／5 小时阻塞的近期请求数；
- reserved／settled／released、未知用量、欠额账号数；
- 管理员改变策略、全量 reset、部分 reset 次数及最近时间；
- 管理员与系统豁免调用量、credit、供应商配额拒绝。

### 技术指标

低基数指标建议：

`llm.budget.reserve.requests{window,outcome,stage}`、`llm.budget.settle.duration{outcome}`、`llm.budget.unknown.count{stage}`、`llm.budget.cost{kind=reserved|actual|released,stage}`、`llm.budget.denied{reason=SEVEN_DAY|FIVE_HOUR}`、`llm.budget.reset.count{scope=SELECTED|ALL|POLICY}`、`llm.budget.policy.revision`、`llm.budget.policy.global_epoch`、`llm.budget.accounts.blocked` 和 `llm.budget.accounts.debt`。

这些指标用于发现总体异常；单用户明细从管理 API 和数据库视图读取。

## 失败与一致性

| 情形 | 结果 |
|---|---|
| 启动时策略为空且 `.env` 非法 | 应用启动失败，不接流量 |
| 数据库已有策略而 `.env` 不同 | 保留数据库策略，输出脱敏差异；不自动覆盖或 reset |
| 管理员策略 revision 过期 | 409 `QUOTA_POLICY_REVISION_CONFLICT`，无变化 |
| 部分选择在勾选后发生重置/全局重置/策略变更，或账号删除、不再适用 | 409 `ACCOUNT_SELECTION_STALE` 或策略 revision 409 `QUOTA_POLICY_REVISION_CONFLICT`，整批无重置、无成功审计、无部分提交；仅普通消费、窗口到期、启停、学生-教师适用角色互转不触发误拒绝；正常刷新新键重确认，不自动续交 |
| reset 与出站授权并发 | 以两笔事务的提交顺序决定使用的 epoch；旧授权回执只写旧账，尚未授权的旧预留须重新准入 |
| 账号额度 Redis 视图丢失或漂移 | PostgreSQL 继续判定额度；使用其活动预留与结算重建视图 |
| 问答额度预检或实际出站额度不足 | 受理前返回 HTTP 429，已受理后通过 SSE 失败终态交付同一额度码。已结算耗尽为 `MODEL_BUDGET_EXCEEDED`，任一活动窗在途占满为 `MODEL_BUDGET_CONCURRENCY_LIMITED`。只有已结算耗尽的 HTTP 响应携带按窗口到期计算的 `Retry-After` |
| 未知模型用量 | 缺失字段保持空值；终态释放预留，只结算已经取得的可信用量 |
| 管理员或系统调用 | 预算豁免，仍记录 credit 和供应商错误 |

## 验证

账户列表与批量操作、策略初始化、在线调整、D7 部分选择的并发及幂等（TC-QM-23）、授权竞争与跨窗结算列入[LLM 额度管理验收](../../test-cases/LLM额度管理.md)。`AccountQuotaServiceIT`、`QuotaAdministrationIT`、`OwnAccountQuotaIT` 核对 PostgreSQL 账目、无状态读投影和重置代次，`ModelAttemptPersistenceIT` 核对出站后取消、故障恢复及重复结算，`account-quota.spec.mjs` 和 `quota-management.spec.mjs` 核对两个 SPA 的窗口状态和管理交互。实测记录见[阶段准入与验收安排](../../implementation-plan/03-阶段准入与验收安排.md)。

## 额度数值呈现

两个前端使用共享格式化函数，所有 credits 金额均按千分位显示并保留两位小数，包括已用、预留、剩余、上限、管理员个人用量和策略确认值。未取得用量时沿用不可用提示。百分比独立计算。格式化仅作用于展示，策略输入、提交以及服务端计量结算保留原精度。
