<!--
Version: 0.1.9
Version-Datetime: 2026-12-05T21:54:12+08:00
-->

# 账户后台与 LLM 额度管理

D0 设计，关联 Issue #32 及 TASK-002 的账户启停功能。本文增加学生与教师 LLM 额度的数据库策略、滚动窗口、管理员在线调整、定向／全量 reset、每用户用量和后台账户管理页。账号业务额度归 `account` 模块，模型调用与供应商配额见[模型服务与异步任务](模型服务与异步任务.md)，公共预算类型见[公共运行时接口](../interfaces/公共运行时.md#模型用量与预算接口)。

架构取舍见 [ADR-07](../../decisions/adr/ADR-07-LLM额度策略入库与代次重置.md)。

| 归属 | 职责 |
|---|---|
| `account` | 账户检索、启停、额度策略／窗口／reset、管理员管理接口和每用户额度用量 |
| `model` | 按实际调用计算成本点，提交预留／结算／释放，保存 attempt、供应商用量和系统成本观测；不直接修改 account 额度表 |
| `backend-app` | 装配管理员 HTTP 接口、Session／CSRF、异常映射和执行器 |
| `database-migrations` | `account` 迁移前缀下的策略、状态、预留、reset 与变更表 |

## 范围与角色

- 学生和教师发起的模型调用均受账号额度约束；教师不会因拥有更高权限而豁免。
- 管理员发起的调用不消耗账号额度，但仍记录 Token、成本点和调用结果。
- 资料定时索引、恢复、对账和模型探测等系统调用不消耗账号额度，但仍进入全站用量和成本观测。
- 新增账户、启用／停用、角色或教师资格变化不自动 reset 额度。额度 reset 是独立管理动作。
- 测试、CI 和本地自动化不调用真实模型，预算视为部署配置，不在 D0 决定具体数值。

## 额度窗口

额度使用按 `pricingVersion` 换算的归一化成本点进行控制，同时保存输入／输出 Token、图像输入、Embedding Token、Rerank 查询／文档数和调用次数。两个窗口都按账号独立滚动：

1. 生产 `.env` 首次初始化额度，管理员在线调整额度或执行 reset 后，7 日与 5 小时用量均为 0，两个窗口均未开始。
2. 该账号第一次成功出站授权（首次占用额度；因额度不足被拒绝的请求不算）时，同时记录两个窗口起点：7 日窗口 `start + 7d` 结束，5 小时窗口 `start + 5h` 结束。此后若调用在发送前取消，已启动的计时仍保留，避免通过反复预留／释放规避窗口。
3. 5 小时窗口到期后，账户在 7 日窗口内下一次成功出站授权在原 7 日计时下开启新的 5 小时窗口。
4. 7 日窗口到期后，下一次成功出站授权在当前 5 小时窗口下开启新的 7 日窗口。
5. 出站时对每个当前窗口计算 `balance = max(0, limit - settled)`，到期或尚未开启的窗口按空窗判断。任一余额为 0 时返回 `429 MODEL_BUDGET_EXCEEDED`；Retry-After 取耗尽窗口的到期时间，两窗耗尽时取较晚者。两窗余额均大于 0 时，若任一窗口的在途占用达到该窗余额，返回 `429 MODEL_BUDGET_CONCURRENCY_LIMITED`；等待在途变化后重试，窗口到期时间不作为这类错误的重试承诺。只有两窗已有在途占用各自严格小于余额才允许出站。本次请求的估算不参与本次比较，授权通过后登记为在途占用，供后续请求使用。
6. Reset 清空当前两窗的用量、起止和欠额，按作用域推进账号或全局 epoch。下一次成功出站授权重新同时启动两窗。

时间保存为 `timestamptz`，后台显示使用 `Asia/Shanghai`。窗口为 `[start,end)`，锁内按数据库当前时间判定到期。普通换窗只换对应窗口的当前指针。首次成功出站授权开启尚未开启或已到期的窗口。授权在同一事务检查余额并登记本次估算为在途占用；拒绝不开窗、不登记占用。后台受理只预检已结算余额，最终判定在出站授权。

同一调用的在途费用优先使用供应商可信、单调的累计成本进度；无可靠进度时沿用保守估算。单一 attempt 的新进度替换旧占用，不重复累加。部分用量未经确认足以换算累计成本时，沿用估算。每个窗口仅汇总绑定本窗且属于当前 reset 代次的在途占用；已关闭窗口的占用留在原账，另一原窗仍活动时继续计入该窗。终态结算与释放同时提交；无可信用量时直接释放预留。

### 已授权调用的软结算

调用按出站授权时绑定的两个原窗口和计价版本结算。收到可信实际用量后，在同一事务释放该调用在两个原窗口的全部当前在途占用，使用一个 `attemptId` 更新账目和系统实际用量。按处理可信实际用量的结算事务在锁内取得的数据库时间判定窗状态。即使供应商在原短窗内已结束，回执延迟到短窗到期后才完成结算时，仍按原短窗剩余额度封顶。结果按正常业务流程返回，额度差额不改变供应商结果。

| 情形 | 结算规则 |
|---|---|
| 原 5 小时窗口仍有效 | 原短窗记实际用量；实际用量造成超额时只压缩该原短窗内新调用的可用额度 |
| 原 5 小时窗口已到期 | 在释放本次预留后，原短窗记 `min(实际成本, 原短窗剩余额度)`；其余成本只体现在原 7 日窗口的实际用量中。原短窗足够时记全量，其余为零 |
| 原 7 日窗口仍有效、已到期或已换周 | 原周窗均记完整实际用量一次，已涵盖短窗覆盖不了的部分。超过原周窗上限的实际成本仍入原账，保留超额；旧周窗内的新请求仍按其剩余额度判断 |
| 管理员 reset 已推进任一绑定 epoch | 旧调用只结算到原 attempt、旧窗口历史和全站实际用量，释放原预留，当前代次用量、欠额和窗口指针均不变 |

7 日与 5 小时是同一调用的两个限额视图，系统用量按 `attemptId` 聚合一次。超额只属于发生超额的窗口，活动窗口欠额为 `max(0, settled - limit)`；换窗不结转欠额，结算、对账与释放均不开新窗。结果或用量缺失时，终态释放原预留，只结算终态前已取得的可信实际用量。重复回执返回原终态及结算；终态之后的回执和维护对账证据均只作诊断，不补扣账号额度。

## 生产配置初始化与在线策略

生产 `.env` 包含：

```text
PROJECT2_LLM_QUOTA_SEVEN_DAY_LIMIT=<cost-point>
PROJECT2_LLM_QUOTA_FIVE_HOUR_LIMIT=<cost-point>
PROJECT2_LLM_QUOTA_PRICING_VERSION=<version>
```

启动时由 `account` 模块在单个事务中执行数据库策略初始化：

1. 策略表为空时，校验两个额度为正有限数、单位一致且计价版本非空，插入 `revision=1`、`globalResetEpoch=1` 的初始策略，并写入 `BOOTSTRAP_ENV` 变更记录。
2. 策略表已有记录时，以数据库为事实源，不使用 `.env` 覆盖管理员在线调整；若 `.env` 与数据库不同只输出脱敏配置差异，不写额度、不 reset。
3. 需要用 `.env` 重新覆盖现有策略时，只能通过维护 CLI 显式执行，生成新 revision、全局 reset 和审计记录。
4. 测试／CI 没有有效模型凭据时仍可用替身验证策略读取，但不得使用真实供应商。流水线配置校验发现真实模型 Key 或真实模型端点时失败。

管理员在线调整在同一事务中锁定单例策略行，校验 `expectedRevision`、额度和理由，更新两个额度及计价版本，递增 `configRevision` 和 `globalResetEpoch`，写策略变更记录。提交后所有旧策略 revision、旧全局 epoch 下的窗口和预留立即失效，不需要遍历所有账号；下一次访问自动按新策略建立未开始的空窗口。

## Reset 作用域

| 范围 | 行为 | 并发与恢复 |
|---|---|---|
| 部分用户 | 最多 100 个学生或教师 `accountId`；按 ID 升序锁定账户额度状态，全部存在后将两个窗口用量归零、清空起止和欠额，递增账号 `resetEpoch`，写逐账号 reset 记录 | 任一账号不存在或已变更时整批无变化并返回选择过期；同幂等键重放返回同一 reset 结果 |
| 所有用户 | 不遍历用户行；锁定策略行后递增 `globalResetEpoch`，写全量 reset 记录，对学生和教师逻辑生效 | O(1) 事务，提交即为全局生效；旧账号状态和旧预留通过 generation 不匹配自动失效 |
| 策略调整 | 修改两个额度并同时执行全量 reset | 与 reset-all 共用策略行锁；旧页面使用过期 revision 时 409 |

Reset 保留历史调用、用量和账号启停。供应商出站的分界是 PostgreSQL 中 `PREPARED → OUTBOUND_AUTHORIZED` 的原子提交（COM-COST-06），提交时固定 attempt、策略及 reset 代次、原窗口和任务执行代次，并登记在途占用。供应商许可在事务外获取。只有收到首次授权提交确认的有效执行者可以在发送期限内出站一次。

- **Reset 先提交。** 尚未授权的尝试按新策略重新计价、按当前两窗重新准入，通过后才原子登记在途及授权。到期窗口同样按空窗复核。预算或并发拒绝均不出站、不开新窗口。
- **授权先提交。** 该调用按旧代次在途处理，即使 reset 提交时还没实际发送。已获授权的有效执行者可以发送，既有业务资格和截止时间仍适用；回执只进入原代次历史和系统用量。授权后的任务接管者不能再次出站。
- **授权后崩溃、提交确认丢失或发送未确认。** 消费中断或任务到期时，未提交成功终态的模型尝试由恢复流程判为失败。已获授权的原尝试不重发；发送未确认时，发送量统计不计为已发送，供应商是否收到仍为未知。恢复事务在现有锁序内，按终态前的可信实际用量结算；用量未知时以 COM-COST-03 随失败终态一次释放原双窗预留。常规释放单独核验未发送或明确未计费的证据。若原尝试没有提交出站授权，且任务仍允许恢复，持有新执行代次的消费者才可重新申请授权。

全量 reset 使用逻辑生效而非后台逐个刷新：管理员列表与额度读取在投影时比较当前策略 revision／global epoch 与账号行，旧 generation 一律显示为未开始、0 用量、0 欠额；下一次预算准入再原子重建账号状态。因此不存在“部分用户尚未收到 reset”的可见窗口。

## 数据和事务

| 表 | 关键字段 | 约束与访问 |
|---|---|---|
| `llm_quota_policy` | 单例行、`seven_day_cost_limit`、`five_hour_cost_limit`、`cost_unit`、`pricing_version`、`config_revision`、`global_reset_epoch`、`updated_by`、`updated_at` | 单例约束；额度为正有限数；策略行是学生／教师预算准入与管理员调整的串行点 |
| `llm_quota_policy_change` | `change_id`、旧／新额度、旧／新 revision、旧／新 global epoch、操作者、原因、发生时间 | 只追加；策略调整与业务变化同事务 |
| `account_llm_quota_state` | `account_id`、`policy_revision`、`global_reset_epoch`、`account_reset_epoch`、当前 7 日／5 小时窗口 ID、最近使用时间、`row_version` | 账号主键；账号状态行按账号 ID 升序锁；旧 generation 不允许更新当前状态 |
| `account_llm_quota_window` | `window_id`、account ID、策略 revision、全局／账号 reset epoch、窗口类型／起止、额度快照、reserved／settled cost | 每次开窗创建独立记录，按账号状态行串行更新；换窗／reset 后仍可按原 ID 核销，引用未结预留的窗口保留 |
| `account_llm_quota_usage` | `window_id`、stage、model ID、pricing version、attempt count、cost points、输入／输出／图像 Token、Embedding Token、Rerank 查询／文档数、unknown count | 唯一 `(window_id,stage,model_id,pricing_version)`；用于 A-29 的分阶段／模型用量和管理页指标，不保存提示词或回答正文 |
| `account_llm_quota_reset_event` | `reset_id`、scope、account_id?、旧／新全局与账号 epoch、旧／新窗口与用量、操作者、原因、时间 | 部分 reset、全量 reset 均留痕；全量记录的 account_id 为空 |
| `account_llm_budget_reservation` | `attempt_id`、account ID、policy revision、global/account reset epoch、7 日／5 小时窗口 ID、reserved／settled／released cost points、状态 | 以 attempt 唯一；授权前只准备估算，授权提交后绑定不可变；旧 epoch 结算只写历史，不修改新窗口 |

学生和教师的预留、出站授权、结算与释放通过 `account` 应用接口在 PostgreSQL 完成。锁序为策略行共享锁 → `account_llm_quota_state`（按账号 ID 升序）→ 该账号额度明细 → 如涉及任务，最后按公共锁序锁任务与执行记录，校验有效后更新 Model attempt。首次出站授权或部分 reset 遇到缺失的账号状态行，按同一账号顺序用账号主键原子建行再加锁。部分 reset 使用策略共享锁和同一账号状态行；全量 reset／策略调整使用策略排他锁。所有供应商和 Redis I/O 在事务外。`account` 不依赖 `model`，由 `model` 编排原子授权事务并保存 Model attempt 的授权事实。

账号额度的权威为 PostgreSQL。Redis 如有额度加速视图，故障时跳过该视图，账号预算读写、准入和结算仍走 PostgreSQL；恢复后按 PostgreSQL 活动预留与结算重建。供应商跨实例限流另有准入，Redis 故障时按[供应商限流规则](运行时资源、配置与可观测性.md#llm-用量与成本控制)阻止新的付费出站。

## 管理员 HTTP 接口

完整字段见[账号与身份接口](../interfaces/账号与身份.md#a-29-账户额度详情)：

- A-13 账户列表支持昵称／邮箱、角色、启停、资格和额度状态检索。按 BR-72，管理员账号的操作区不提供「停用」；A-15 仍在服务端校验目标角色。
- A-14 详情展示基础账号信息与额度摘要。
- A-29 读取单账号额度窗口、用量、欠额和最近 reset。
- A-30 读取当前全局额度策略。
- A-31 管理员动态调整额度策略，同时全局 reset。
- A-32 对选中账号或所有账号执行额度 reset。

所有管理员写操作使用有效管理员 Session、CSRF、`expectedRevision` 和 `Idempotency-Key`。HTTP 客户端不接受 actor 自报；操作者从当前管理员身份取得。

## 账户管理页

页面路径为 `/admin/accounts`，包含“用户与额度”和“额度策略”两个视图。必须支持符合管理员习惯的检索和批量操作：

### 用户与额度

- 搜索框按昵称或邮箱检索，输入至少 2 个字符；空搜索展示分页列表。
- 昵称和规范化邮箱使用大小写不敏感的包含匹配；PostgreSQL 使用受控 `pg_trgm` GIN 索引，查询至少 2 个字符，避免全表模糊扫描。管理员可选择精确 accountId 作为附加筛选，但不能作为唯一入口。
- 快捷筛选：启用状态、角色、教师资格、额度状态、是否已有活动窗口。
- 列表列：头像／昵称／邮箱、角色与资格、启停状态、7 日用量和剩余、5 小时用量和剩余、窗口到期时间、最近使用时间、额度状态。
- 支持按最近使用、7 日用量、5 小时用量、创建时间排序；同值以 `accountId` 或主键稳定排序。
- 每页默认 20、最多 100；不得要求管理员先知道账号 ID 才能查找。
- 行操作：查看详情、启用／停用、重置额度。批量选择后显示已选人数，可一次 reset 最多 100 人。
- 详情显示账号基础资料、启停历史摘要、两个窗口的 start/end、reserved／settled／remaining、原始 Token 与调用量、未知用量、欠额、最近调用和 reset 历史。

### 额度策略

- 显示当前 7 日额度、5 小时额度、成本点单位、计价版本、policy revision、global reset epoch、更新人和时间。
- 修改额度时展示“将立即对全部用户执行额度 reset”，要求填写原因并二次确认。
- 全量 reset 与策略修改分开，需在确认对话框输入固定确认文字，防止误点。

### 部分与全量 reset

- 部分 reset 使用当前筛选结果中的显式勾选集合，不提供“按未显示的筛选条件隐含全量”行为。
- 全量 reset 不依赖当前页或筛选结果，使用独立按钮。
- 两个操作都先在原生模态对话框中展示影响人数、当前策略 revision、操作原因和“计时将在下次使用时重启”。
- 成功后显示 reset 标识、作用范围和生效时间，并从服务端重新加载列表与策略。
- 表格在窄屏转换为带字段标签的堆叠记录；表头、排序按钮和批量选择均可键盘操作。

原型见 [D-06 账户与额度管理](../prototype-draft/D-06-账户与额度管理.html)。

## 每用户用量与系统指标建议

### 管理事实

每个账号保存当前快照和可追溯 attempts：

- 7 日／5 小时窗口起止、reserved cost、settled cost、remaining、unknown reservation、debt；
- 原始输入／输出 Token、图片输入、Embedding Token、Rerank 查询／文档数、调用次数；
- 最近一次消耗、最近 reset、policy revision、global/account reset epoch；
- 按阶段、模型和窗口聚合的 reserved／settled／released 用量，不展示提示词或回答正文。

管理页通过分页查询读取这些事实。不要把 `accountId` 放进 Prometheus／Micrometer 标签。

### 运营指标

建议在数据库和管理查询提供：

- 有活动窗口的学生／教师账号数、7 日额度使用率分布、5 小时额度使用率分布；
- 额度不足账号数、按 7 日／5 小时阻塞的近期请求数；
- reserved／settled／released、未知用量、欠额账号数；
- 管理员改变策略、全量 reset、部分 reset 次数及最近时间；
- 管理员与系统豁免调用量、成本点、供应商配额拒绝。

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
| 部分账号已在筛选后被删除或状态上下文变化 | 409 `ACCOUNT_SELECTION_STALE`，整批无变化 |
| reset 与出站授权并发 | 以两笔事务的提交顺序决定使用的 epoch；旧授权回执只写旧账，尚未授权的旧预留须重新准入 |
| 账号额度 Redis 视图丢失或漂移 | PostgreSQL 继续判定额度；使用其活动预留与结算重建视图 |
| 未知模型用量 | 缺失字段保持空值；终态释放预留，只结算已经取得的可信用量 |
| 管理员或系统调用 | 预算豁免，仍记录成本和供应商错误 |

## 验证

账户列表搜索与批量重置、策略初始化、管理员在线调整、部分／全量 reset、出站授权竞争、跨窗结算、每用户用量和管理页交互列入[LLM 额度管理验收](../../test-cases/LLM额度管理.md)。执行证据待实现阶段登记。
