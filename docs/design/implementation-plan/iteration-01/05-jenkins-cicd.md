<!--
Version: 0.1.11
Version-Datetime: 2026-12-09T14:25:00+08:00
-->

# I01-05 Jenkins CI/CD 与发布准备（串行）

| 项目 | 约定 |
| --- | --- |
| 唯一负责人 | 袁尚峰，对流水线设计、实现、验证和发布判断负责 |
| 开始条件 | 账户集成 PR #71 已完成[同 SHA 验收](#四切片汇合与候选发布顺序)，经负责人 review 合入 `main`；核对实际合入 SHA 后，从 `main` 建立 Issue #57 的独立 Jenkins PR |
| 输入 | 完整账户业务链通过的候选 SHA、负责人手工推送的 Gitea main、[运行与部署说明](../../运行与部署说明.md)、[最终部署验收安排](../04-最终部署验收安排.md) |
| 编辑边界 | Jenkinsfile、发布脚本和操作说明；不回头分派跨任务联调，不在发布脚本中修改业务逻辑 |

**开工门槛：**先核对当前已合入的设计和实现。若跨任务约定缺失且无法明确推导，一律开 GitHub Issue，并暂缓开始本任务；由约定归属人明确并落入基线后再开工。见[不可推导的跨任务约定](README.md#不可推导的跨任务约定)。

## 账户端到端验收

四项独立验收完成后，由 I01-00 负责人负责整体验收；合入前使用 PR #71 同一候选 SHA 构建的后端、业务端与管理端，在隔离环境跑必要角色路径。使用正式 Flyway、隔离 PostgreSQL／Redis、测试 SMTP 收件箱及受控隔离依赖；头像 CI 用 OSS 替身，本地可按开发 SOP 接真实隔离 OSS，seed 提供管理员与对照账号；验收另通过测试邮箱注册至少一名新学生。

| 场景 | 最低验收结果 |
| --- | --- |
| 新学生 | 发码 → 测试邮箱取码 → 注册并进入登录页 → 登录 → 刷新恢复 → 查看／更新资料 → 退出；重复注册、错误或已用验证码返回约定结果，账号和会话维持原状。 |
| 安全设置 | 双会话下改密、找回与新旧邮箱换绑；各按契约清除旧会话，使用新凭据登录并核对旧凭据的失效结果。同键重放返回同一结果，相关写入在同一事务完成。 |
| 教师资格 | 学生申请、管理员驳回、本人查看理由并补正、管理员批准；待审申请保持唯一，批准后教师权限生效。另验 A-12B 邮件链接落业务端，A-12A 覆盖全部邀请状态，收件人激活后登录；公开注册仍创建学生账号。 |
| 管理员受控开通 | 手动 `account create-admin` 后从测试邮箱打开管理端链接并激活，随后登录。互换两端链接时请求被拒且凭证仍可在原端激活；验过期、重发替换、重复提交和日志脱敏。 |
| 管理处置 | 管理员筛选／查询账号并执行停用、再启用；停用使旧会话立即失效，登录和密码操作返回相应状态；启用后重新登录。验证非管理员目标的启停、管理员目标和过期修订的响应、审计记录，以及管理员权限边界。 |
| 资料与故障 | 更新昵称、上传确认／更换／删除头像并核验授权；验证依赖故障时仍按当前权限处理，日志与证据使用脱敏字段。 |

按[账号测试设计](../../test-cases/账号与公共工程骨架.md)执行本轮 TC-A 用例；跨对象场景验收账户侧契约与事件交接。注册、邀请激活和重发须由实际后端驱动，通过测试邮箱取件。另验证邮件任务在同一恢复代次暂停、重新开放后仍能发送，并核对旧代次消息被丢弃。

教师邀请须使用自然到期场景验证：邮件凭证和原邀请同时过期后，在 `ACCOUNT_VERIFICATION_RETENTION` 窗口内由 A-19B 续期原邀请、撤销旧链接并签发同期限新链接；窗口外拒绝补发。A-18 只处理注册、找回和换邮箱，不得用邀请用途绕过 A-19B。管理员取消待激活教师邀请后，链接不能激活或补发。取消与激活按邮箱锁决定先后，先激活的邀请不再可取消。取消与补发也按该锁串行，先取消则补发拒绝且不排邮件；先补发再取消，则取消撤销替换链接。若补发等锁期间跨过保留期，不续期或排邮件。生产代理的客户端 IP 清洗与限流验收留在 Issue #57 的 Jenkins 发布阶段。

邮件回归 `AccountMailDeliveryIT` 仅在提供 `it.mailEnvFile` 时执行。使用专用 PostgreSQL、Redis、隔离 Mailpit，以及在 `sk03-mail-it-<本次唯一标识>` 专用 RabbitMQ vhost 中初始化的邮件拓扑。该 vhost 只用于本轮测试，保持队列初始为空。数据库与 Redis 环境文件沿用 README 的真实集成测试配置。邮件环境文件提供 `APP_ENV=dev`、RabbitMQ 发布／消费配置、`SMTP_*`、两端激活 origin、`MAIL_INBOX_URL` 和测试地址模板 `MAIL_TEST_ADDRESS=acceptance+{tag}@example.test`。SMTP 使用 `STARTTLS` 或 `SMTPS` 时须将本地证书加入测试 JVM 的 truststore；仅用于本机测试收件箱的 `PLAINTEXT` 只接受 `APP_ENV=dev` 和回环主机，其他环境或主机在构造传输时拒绝。回归用例生成独立测试地址，外部收件实测单独登记。

```sh
./backend/mvnw -f backend/pom.xml -pl backend-app -am verify -Pintegration \
  -Dit.test=AccountMailDeliveryIT -Dfailsafe.failIfNoSpecifiedTests=false \
  -Dit.dbInitEnvFile=/path/to/postgres-test.env -Dit.envFile=/path/to/redis-test.env \
  -Dit.mailEnvFile=/path/to/mail-test.env
```

## 四切片汇合与候选发布顺序

2026-12-08，Issue #57 分两个 PR 交付。第一阶段采用账户验证与集成 [PR #71](https://github.com/iy88/se-course-project-2/pull/71) 作为替代集成方案。集成输入为 `f1b7e1e`，包含 [I01-01 / #58](https://github.com/iy88/se-course-project-2/pull/58) 的账号业务与持久化、[I01-02 / #64](https://github.com/iy88/se-course-project-2/pull/64) 的会话／鉴权／账号安全、[I01-03 / #59](https://github.com/iy88/se-course-project-2/pull/59) 的业务端及 [I01-04 / #67](https://github.com/iy88/se-course-project-2/pull/67) 的管理端。#71 还包含后端包组织调整、双端账户流程、OpenAPI（含 A-12A）与 Flyway 迁移。各负责人仍须提交各自切片的独立验收结果，四个源 PR 的纳入和收尾由集成负责人逐项核对。第二阶段在 #71 经负责人 review 并合入后，从 `main` 建立独立 Jenkins PR，交付 Jenkinsfile、发布脚本及操作说明。两个 PR 均关联 #57，全部验收后再关闭 Issue。

| 顺序 | 门禁 | 通过判据 |
| --- | --- | --- |
| 1. 四切片独立验收 | 各自的输入 SHA、约定替身和测试 | 各片的正常、拒绝、故障和回归用例通过，登记环境、命令、结果和未跑项。 |
| 2. 集成候选同 SHA 验收 | PR #71 同一候选 SHA | 正式 Flyway、真实后端及隔离依赖跑通[账户端到端验收](#账户端到端验收)。全量后端 `verify`、会话／鉴权／账户回归、包组织核对、设计文档检查和 GitHub Actions 全部通过。登记真实依赖与替身及各自覆盖范围。 |
| 3. 合入后复验 | 实际合入 `main` 的 SHA | 核对合入内容及候选证据；实际合入 SHA 与已验候选不同则在实际合入 SHA 复跑同一门禁。 |
| 4. Jenkins 实现与验证 | 从 #71 合入后的 `main` 建立独立 PR | 验证从 Gitea 稀疏检出、前后端并行构建、失败阻断发布及串行发布。记录非生产演练结果。 |
| 5. 固定发布候选 | 负责人在 Gitea 固定的 `main` SHA | 发布负责人将确认的 main 推到 Gitea，generic webhook 触发 Jenkins 检出当时的 main 并自动发布。 |

## 先设计，再决定是否部署

1. 记录已确认的 Jenkins 执行节点、仓库来源、目标环境、权限、发布目录、前后端入口、迁移执行者和回退方式。目标或授权未确认时只交付流水线与非生产验证，不默认连生产、不默认部署。
2. 从 Gitea main 做稀疏检出，只拉后端、前端、质量配置、构建必要的根文件与部署脚本；固定实际检出的提交 SHA。
3. GitHub Actions 继续承担开发阶段的 PR 门禁。Jenkins 只从 Gitea 检出，不读 Actions 状态；前后端并行构建并同 SHA 打包，单测、IT 和 E2E 由开发 CI 执行。Gitea main push 经 Generic Webhook Trigger 启动串行发布。
4. 发布方案复用维护工具：Jenkins 在数据库维护步骤固定执行 `db migrate`。首次建库在启用 webhook 前由运维手动运行 `db init`，含首次 Flyway 与异步状态；已完成标记存在时整条 init 跳过，不运行内部 Flyway，也不要求 PostgreSQL 管理员密码。后续发布显式跑 `db migrate` 校验并应用尚未执行的迁移。流水线不运行 `reset`、`db seed` 或 `account create-admin`。演示用 `db seed` 由运维在迁移后手动执行，独立于切流；只记录成功和插入数量，密码 manifest 只留给授权人员，不上传、不归档、不打印。正式管理员仍由受权操作员另行运行 `account create-admin`。候选后端健康检查通过后切流。应用回退与数据库迁移不混为一谈；不兼容时保持隔离，按已确认的恢复／前向修复路径处理。

## 第二阶段发布拓扑

沿用 Project1 legacy 的手工同步：GitHub 开发 → 负责人 push Gitea main → Generic Webhook Trigger → Jenkins → SSH 发布到 ubuntu-pve。访问链路为浏览器 HTTPS → ESA → ECS Nginx → FRP TCP → Ubuntu Nginx／API 上游，ESA 后使用 HTTP。Project2 按维护窗口切换两个回环槽位，同一发布包包含后端、维护 CLI 和双端 SPA。发布与演练入口、webhook 配置、可信代理和回退见 [Jenkins 操作手册](../../../../scripts/deploy/README.md)。

## 交付清单与检查点

| 顺序 | 交付物与负责人自验 |
| --- | --- |
| 1. 固定输入 | 发布候选 SHA、Jenkins 执行节点和受控目标清单；验证只读检出凭据与最小稀疏目录，根级版本文件、锁文件和质量配置不得被漏掉。 |
| 2. 构建与发布阻断 | Jenkinsfile 建立 Gitea 检出、并行构建与打包。在非生产 Job 验证构建失败时停止发布。记录 SHA、各检查结果、未跑项。 |
| 2.1 发布前包组织核对 | 确认 `maintenance.cli.Maintenance` 仍是唯一可执行入口，`account`、`core.async`、`core.security`、`maintenance` 根包无 Java 源文件，且业务模块未依赖 `maintenance`。 |
| 3. 受控非生产演练 | 目标和授权均确认后，验证唯一迁移入口、版本一致、串行开关、健康检查及回退判据。目标未确认时只登记未执行，不把 dry run 当作部署通过。 |

工程验收只覆盖本任务的流水线与操作步骤；不代做其他四项的业务测试，也不为验证发布而扩张首轮范围。

## 负责人验收

- 在干净工作区证明稀疏检出可构建，实验不被拉入或执行，日志能定位提交 SHA、步骤结果与失败原因。
- 证明任一必要检查失败都会阻止发布；并发触发不会同时修改同一目标。验证 webhook 只接受本仓库 main push 的配置与独立凭据。
- 仅在确认的非生产目标演练发布、后端健康检查及回退前置条件，记录实际执行、未执行项和授权状态。正式发布与证据归档另按最终部署安排，本任务不宣称已上线。
