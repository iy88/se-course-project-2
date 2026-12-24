<!--
Version: 0.1.20
Version-Datetime: 2026-12-24T19:28:55+08:00
-->

# Project2 开发协作规范

## 开工与并行

- 开工前核对分支、工作区、Issue、[设计基线索引](docs/design/基线索引.md)和[实施计划目录](docs/design/implementation-plan/)。按授权范围工作，保留其他成员的更改；未经授权不提交、推送、合并或部署。
- 按可独立验收的业务切片推进。每批写清输入版本、责任人、依赖、范围与通过判据，采用小 PR。切片开始前核对受影响的公共契约，先约定提供者／消费者、类型与语义、权限、错误和事件规则，再提供样例、契约测试和替身，使各包可独立开发；不能因依赖未实现而伪造通过。
- 按既有模块与表归属实现，通过公开接口、DTO 或约定事件跨包协作，不读写其他模块的私有表。优先为确实需要替换的边界定义接口；只有存在共用执行流程时才抽象基类。不在实现 PR 中静默改需求、权限或架构。

## 运行配置与凭据

- 不允许直接读取、打印或搜索 `.env` 类文件的内容。运行项目时可将路径交给项目的配置加载器；检查配置结构和默认值时以代码、文档或脱敏测试为准。

## 编码规范

工具及可执行阈值以 [Project2 双端前端与质量门禁](docs/design/detailed-design/key-designs/双端前端与质量门禁.md)为准。

- 前后端代码复用现有框架和成熟第三方库，项目代码聚焦业务规则和集成。
- 后端业务持久化默认用 Spring Data JPA（Hibernate），优先复用仓储或使用 JPQL。已有手写业务查写按 [ADR-08](docs/design/decisions/adr/ADR-08-JPA业务持久化与原生SQL边界.md) 分模块迁移；确需原生 SQL 时在 PR 说明理由、使用参数绑定并验证行为。
- 共享字段名必须独立说明「对象 + 含义」。API（含筛选参数）、跨模块 DTO／事件、持久化列及其设计文档中，业务状态不使用裸 `status`／`state`；例如 API／Java 用 `teacherQualificationStatus`、`accountStatus`、`applicationStatus`，SQL 对应用 `teacher_qualification_status`、`account_status`、`application_status`。不同对象的状态不得用同一泛名。标准 HTTP／第三方固定字段和作用域内的局部变量不按业务字段改名。命名变更同步迁移、OpenAPI、生成类型、实现、示例和测试；已发布字段按兼容规则演进。
- 生产模块、包、类型、路由及 CI 检查按职责命名，不嵌入迭代号或任务编号。追踪编号保留在计划、测试及仅供追踪的契约元数据。
- 界面和接口文案只表达操作、结果和错误，通过布局、控件和必要标签引导用户。
- 需要解释契约、约束或实现选择时，用英文编写代码注释。注释和文档保持简洁、基于事实。

- 优先复用现有框架、仓储方法和成熟库；应用代码聚焦业务规则。跨模块规则由所属模块集中实现，必要的不变量落数据库约束。不为通过门禁拆出无职责的转发层；复杂文件或方法按真实职责拆分。
- 后端访问数据优先使用仓储／Spring Data 或 JPQL。确需原生 SQL 时参数绑定，在 PR 中说明为何框架查询不满足要求，并提供针对性测试；并发约束按目标 PG 多连接验证。
- 账户后端按能力分包：`account.session` 放登录、会话、撤销，`account.security` 放改密、找回、换邮箱，`account.verification` 放验证码生成／校验、存储与邮件投递，并按既有职责使用 `account.enrollment`、`account.profile`、`account.teacher`、`account.admin`；共享账号实体、仓储、视图、规则、身份与安全端口放 `account.kernel`，`account` 主源码根包不保留 Java 文件；`account.support`、`account.config` 与 `account.maintenance` 只放账户侧请求／错误映射、装配和定时任务，`http` 只保留通用异常映射、追踪、分页和 Web 配置。能力内保持浅层并优先包级可见；跨包只公开端口、DTO、仓储、`account.kernel` 类型和入口等真实契约，不同 Maven 模块不得依赖同包包级访问。新增或移动包先核对依赖方向，避免能力包、`account.kernel` 和 `backend-app` 之间形成循环；纯重构不与功能、接口、数据库或部署改动混在同一 PR。Issue #57 的 PR #71 按已确认的替代集成方案执行，验收顺序见 [I01-05 任务卡](docs/design/implementation-plan/iteration-01/05-jenkins-cicd.md#四切片汇合与候选发布顺序)。
- `backend-core` 保持业务无关，按 `core.async.message`、`core.async.outbox`、`core.async.consumer`、`core.async.runtime`、`core.async.transaction`、`core.security.access`、`core.security.session` 分包；`core.async` 与 `core.security` 主源码根包不保留 Java 文件。
- `maintenance` 按 `cli`、`config`、`database`、`messaging`、`search`、`storage`、`reset` 分包，`Maintenance` 入口固定在 `maintenance.cli`；业务模块不得依赖 `maintenance`，`maintenance` 只做运维编排，不承载领域行为，也不引入跨子包门面或循环依赖。
- 配置默认值用于 limits 类配置及明确约定的后端端口 `8080`。所有有默认值的环境变量都须在对应的后端环境样例中显式写出键和值。其他配置由运行环境显式提供。
- 代码中需要解释契约、不变量或取舍时，用简洁英文注释说明原因，不复述代码。界面和接口文案直接说明操作、结果和错误。
- 前端两个 SPA 与共享包使用 TypeScript strict、Oxlint 和 Oxfmt；后端由 Maven `verify` 执行 Checkstyle、Spotless 和 PMD。改动配置同步无秘密样例；质量例外按现行规则登记并评审，不为过门禁关闭规则。

## 实现与验证

- 按实施卡的命令检查实际 diff、构建与测试；按受影响范围验证正常、拒绝、故障和回归。数据库并发不变量用目标 PostgreSQL 多连接验证；涉及真实依赖、替身或人工验证时分别登记环境、提交和实测结果，没跑就如实标注。
- 本地先跑改动影响的检查（含受影响调用方的测试）再推送。CI 能并行的检查并行跑，关键检查结果输出到日志或 Job Summary。仅后端覆盖率分片按[跨任务汇总流程](docs/design/detailed-design/key-designs/CI-CD与发布回退.md#github-actions-合并门禁)上传临时 artifacts，保留期设为一天，运行结束后清理。其他检查不上传 artifacts。先验证小 PR 自身，再联调代表业务链。阶段准入、验收与未决问题写入[阶段记录](docs/design/implementation-plan/03-阶段准入与验收安排.md)。发布和回退按已确认的部署方案执行。
- 凭据只放运行环境，不进入提交、日志、截图或交接材料。测试数据和截图使用脱敏样例。

## Git 与评审

- GitHub 的 Issue、PR、评审、评论与 Actions 使用 GitHub CLI（`gh`）。给 PR 评论内嵌截图时，使用支持 `--attach` 的 `gh`（2.99.0 或更新版本）。正文通过 `--body-file` 提交，按说明顺序写入 `![页面及状态](./screenshot.png)`，每张图分别传入 `--attach`。正文中的相对图片路径以正文文件所在目录为准，发布后用 `gh` 核对图片引用已替换为 GitHub 附件地址。

- 业务实现 PR 在**首批实现提交推送后**，由作者按[业务实现 PR 提交 SOP](docs/design/implementation-plan/06-业务实现PR提交SOP.md)发一条 GitHub Conversation 普通顶层评论：按**对象 + 行为**说明改动、定义名词并给出可复现验证。涉及前端时，逐项把所有新增页面和受影响区域的实际截图内嵌到评论正文，Preview 可直接见图，不以文件附件或链接代替。
- 后续改了用户可见 UI，须新发普通顶层评论，注明提交短 SHA、变更和复验方式，并内嵌新截图；不只编辑旧评论。证据不完整时不要标记 Ready 或请求 Review。合并冲突先保留现场、列出冲突文件并核对双方意图；不能自行决定的取舍明确登记。

<a id="工作中的基线变更传播与交接强制"></a>

## 基线变更与交接

- 业务决定、公共契约或架构偏离现行基线时，先登记待决事项（Q）或架构决定（ADR），说明影响范围、负责人和阻塞阶段。由契约归属人确认，袁尚峰复核；获准后同步受影响的基线、任务、测试与验收。
- 交接说明输入版本、实际改动、依赖方和验证范围。生成的设计文档改源文件，通过拼合清单维护；在仓库根运行 `python3 scripts/cli.py report --documents design` 与 `python3 scripts/cli.py check`。架构基线版在人工确认后单独更新。
