<!--
Version: 0.1.4
Version-Datetime: 2026-12-05T18:10:00+08:00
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
2. 该账号第一次成功预算预留（首次占用额度；因额度不足被拒绝的请求不算）时，同时记录两个窗口起点：7 日窗口 `start + 7d` 结束，5 小时窗口 `start + 5h` 结束。此后若调用在发送前取消，已启动的计时仍保留，避免通过反复预留／释放规避窗口。
3. 5 小时窗口到期后，账户在 7 日窗口内下一次成功预留在原 7 日计时下开启新的 5 小时窗口。
4. 7 日窗口到期后，下一次成功预留在当前 5 小时窗口下开启新的 7 日窗口。
5. 两个窗口独立累计、独立检查；任一窗口不足即拒绝该学生或教师账号的新调用。
6. Reset 同时清零两个窗口、清空窗口起止和未结欠额，并推进 `accountResetEpoch`。下一次成功预留重新同时启动两窗口。

时间保存为 `timestamptz`，后台显示使用 `Asia/Shanghai`。窗口起点由数据库当前时间确定，不采用客户端时间。估算预留计入剩余额度；实际结算替换预留，实际大于预留时形成欠额，欠额未消除前该学生或教师账号的新调用失败。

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

Reset 不删除历史调用或用量，不取消已经发送的供应商请求，也不改变账号启停。学生或教师尚未发送的任务必须在下一次出站前使用新 epoch 重新预留；已发送调用的结果仅写入旧 epoch 的历史 attempt，不侵占新窗口额度。新任务在 reset 提交后按新策略重新准入。

全量 reset 使用逻辑生效而非后台逐个刷新：管理员列表与额度读取在投影时比较当前策略 revision／global epoch 与账号行，旧 generation 一律显示为未开始、0 用量、0 欠额；下一次预算准入再原子重建账号状态。因此不存在“部分用户尚未收到 reset”的可见窗口。

## 数据和事务

| 表 | 关键字段 | 约束与访问 |
|---|---|---|
| `llm_quota_policy` | 单例行、`seven_day_cost_limit`、`five_hour_cost_limit`、`cost_unit`、`pricing_version`、`config_revision`、`global_reset_epoch`、`updated_by`、`updated_at` | 单例约束；额度为正有限数；策略行是学生／教师预算准入与管理员调整的串行点 |
| `llm_quota_policy_change` | `change_id`、旧／新额度、旧／新 revision、旧／新 global epoch、操作者、原因、发生时间 | 只追加；策略调整与业务变化同事务 |
| `account_llm_quota_state` | `account_id`、`policy_revision`、`global_reset_epoch`、`account_reset_epoch`、7 日／5 小时窗口起止与 reserved／settled、`debt_cost`、最近使用时间、`row_version` | 账号主键；账号状态行按账号 ID 升序锁；旧 generation 不允许更新当前状态 |
| `account_llm_quota_usage` | `account_id`、window kind、window start、stage、model ID、pricing version、attempt count、cost points、输入／输出／图像 Token、Embedding Token、Rerank 查询／文档数、unknown count | 唯一 `(account_id,window_kind,window_start,stage,model_id,pricing_version)`；用于 A-29 的分阶段／模型用量和管理页指标，不保存提示词或回答正文 |
| `account_llm_quota_reset_event` | `reset_id`、scope、account_id?、旧／新全局与账号 epoch、旧／新窗口与用量、操作者、原因、时间 | 部分 reset、全量 reset 均留痕；全量记录的 account_id 为空 |
| `account_llm_budget_reservation` | `attempt_id`、account ID、policy revision、global/account reset epoch、7 日／5 小时窗口、reserved／settled／released cost points、状态 | 以 attempt 唯一；旧 epoch 结算只写历史，不修改新窗口 |

学生和教师的预算预留事务由 `model` 在同一调用命令事务内调用 `account` 的额度应用接口；`account` 先以共享模式读取策略行，再按账号锁 `account_llm_quota_state`。策略调整锁策略行排他模式，selected reset 按账号 ID 升序锁状态行。所有操作在 PostgreSQL 事务中完成，不持锁进行模型或 Redis 网络 I/O；Redis 快速计数仅是策略数据库的加速视图，恢复时由 PostgreSQL 活动预留和结算重建。`account` 不依赖 `model`；`model` 只把 attempt、stage、计价版本、估算／实际用量、actor role 和预算模式交给额度接口。

## 管理员 HTTP 接口

完整字段见[账号与身份接口](../interfaces/账号与身份.md#a-29-账户额度详情)：

- A-13 账户列表支持昵称／邮箱、角色、启停、资格和额度状态检索。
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
| reset 与调用并发 | 先提交者决定 epoch；reset 后旧预留不能扣减新窗口，未发送任务须重新准入 |
| Redis 计数丢失或漂移 | 使用 PostgreSQL 活动预留与结算重建；不扩大额度 |
| 未知模型用量 | 保持 unknown 并保留预留；不通过重复调用推测 |
| 管理员或系统调用 | 预算豁免，仍记录成本和供应商错误 |

## 验证

账户列表搜索与批量重置、策略初始化、管理员在线调整、部分／全量 reset、旧预留隔离、每用户用量和管理页交互列入[LLM 额度管理验收](../../test-cases/LLM额度管理.md)。本设计不包含生产前端或后端实现，执行证据待实现阶段登记。
