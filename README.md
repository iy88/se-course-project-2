<!--
Version: 0.1.33
Version-Datetime: 2026-12-23T22:08:33+08:00
-->

# 课笺（Kejian）

课笺是面向课程学习的智能问答与知识检索系统，支持课程资料的组织与检索，为学生提供基于资料的问答，为教师和管理员提供维护与审核入口。当前处于工程骨架实施阶段，SK-01 提供可构建、可启动的后端和两个前端入口。后续工作与验收进度见 [Issue #43](https://github.com/iy88/se-course-project-2/issues/43) 和 [工程骨架实施计划](docs/design/implementation-plan/05-工程骨架实施计划.md)。

## 本地开发

首次搭环境按[开发环境初始化 SOP](docs/design/implementation-plan/development-environment/SOP.md)选择本机、WSL 或 Docker 依赖，并完成维护命令与连通性验证。

安装 **JDK 27**、**Node.js 26.15.1**（以 [`.node-version`](.node-version) 为准）和 **pnpm 12.26.0**。从仓库根目录执行以下命令。Maven Wrapper 会自动获取 Maven 3.10.1，`verify` 会运行后端测试并打包启动脚本所需的 JAR。也可使用已安装的 Maven 3.10.1 执行相同目标。

```sh
./backend/mvnw -f backend/pom.xml clean verify
pnpm --dir frontend install --frozen-lockfile
pnpm --dir frontend typecheck
pnpm --dir frontend build
```

在 Windows 原生 PowerShell 中使用 `& ./backend/mvnw.cmd -f backend/pom.xml clean verify`，pnpm 命令相同。单独构建某一端时，执行 `pnpm --dir frontend --filter user-web build` 或 `pnpm --dir frontend --filter admin-web build`。产物位于各应用的 `dist/` 目录。

生产拓扑沿用 Project1 的双域名模式。业务端和管理端各在自己的 HTTPS 主机名根路径部署，并将本域的 `/api/v1/` 转发至同一组 API 实例。详见 [双端部署与路由](docs/design/detailed-design/key-designs/双端前端与质量门禁.md#部署与路由)。

### 启动与停止

新建开发库首次启动会自动检查向量、重排和生成的共享限流状态。新库授权与全空 Redis 键同时满足时，首问无需等待。重启应用会沿用原有预算和并发占用。Redis 重启、限流键丢失或旧库切换到空命名空间时仍有保护期，默认向量 71 秒、生成和重排各 121 秒。不要手工清键或重置初始化记录。

启动开发环境前，复制 [`backend/.env.dev.example`](backend/.env.dev.example) 为 `backend/.env.dev`，按[后端配置说明](#填写环境文件)替换示例值。启动前须按说明配置并启动 PostgreSQL 和 Redis。启动时传入 `--env-file`，本地启动脚本使用该文件中的 `APP_BACKEND_PORT`。

完成上面的构建后，从仓库根目录按需执行以下后台命令。

**macOS**

```sh
./scripts/daemon.sh start --env-file=backend/.env.dev
./scripts/daemon.sh status  # 查看状态
./scripts/daemon.sh stop    # 停止
```

**Windows PowerShell**

```powershell
.\scripts\daemon.ps1 start --env-file=backend/.env.dev
.\scripts\daemon.ps1 status  # 查看状态
.\scripts\daemon.ps1 stop    # 停止
```

需要在终端直接查看日志时，可前台运行 `./scripts/dev.sh --env-file=backend/.env.dev`（macOS）或 `.\scripts\dev.ps1 --env-file=backend/.env.dev`（Windows PowerShell），按 Ctrl+C 停止。

后台启动在后端和两个 SPA 均能响应后返回，日志写入 `.project2/dev.log`。退出码 `0` 表示成功，`1` 表示失败，状态查询返回 `3` 表示已停止。若进程管理器被强制终止后遗留 `.project2/control-token`，确认该工作区的服务进程均已退出，再删除该文件并重启。

前端安装、构建和浏览器运行均无需 `.env`。开发启动器使用下列默认地址。开发和生产中的浏览器都向当前站点的 `/api/v1/` 发请求，API 无需 CORS 配置。独立启动业务端可运行 `APP_BACKEND_PORT=8080 pnpm --dir frontend --filter user-web dev`，管理端将过滤器改为 `admin-web`。两端的开发代理按进程环境变量 `APP_BACKEND_PORTS` 中的端口轮询健康 API，单端口兼容 `APP_BACKEND_PORT`。整套启动时，`scripts/dev/supervisor.mjs` 通过 `PROJECT2_DEV_HOST`、`PROJECT2_DEV_PORT` 和 `APP_BACKEND_PORTS` 向各应用下发端口参数；应用代码不导入 `scripts/`。

整套启动时，在 `backend/.env.dev` 修改 `APP_BACKEND_PORT` 并重启即可切换后端端口。单独启动 SPA 时，通过进程环境指定已经运行的后端端口。

| 入口 | 本地地址 |
| --- | --- |
| 后端健康检查 | `http://127.0.0.1:8080/actuator/health` |
| 业务端 | `http://127.0.0.1:3000/` |
| 管理端 | `http://127.0.0.1:3001/` |
| 本地进程管理 | `127.0.0.1:3002` |

两个本地 SPA 共用 `127.0.0.1` 的不同端口。首轮真实登录任选一端验证；换端时清除该本地主机的 Cookie 或使用独立浏览器会话。Cookie 不按端口隔离，两个 HTTPS 主机名的隔离留到最终部署验证（TC-A-36），不作为本轮本地验收门槛。


### 本地 PostgreSQL、Redis 和示例数据

#### 填写环境文件

样例文件中的值用于展示填写格式。复制后，将地址、账号和凭据替换为实际值，保留无引号的 `KEY=value` 格式。含转义字符的密码通过进程环境传入。连接等配置由进程环境变量优先覆盖。启动模式由文件中显式填写的 `APP_ENV` 决定，应与进程环境中的同名变量一致。下列实际环境文件都由 Git 忽略。

| 用途 | 样例文件 | 实际文件示例 |
| --- | --- | --- |
| 本地开发和测试，应用和维护工具共用 | [`.env.dev.example`](backend/.env.dev.example) | `backend/.env.dev` |
| 生产应用（`APP_ENV=prod`） | [`.env.prod.example`](backend/.env.prod.example) | `backend/.env.prod` |
| 生产数据库、RabbitMQ、OSS 和 Elasticsearch 维护（`APP_ENV=prod`） | [`.env.maintenance.example`](backend/.env.maintenance.example) | `backend/.env.maintenance` |

| 配置项 | 何时填写 |
| --- | --- |
| `APP_BACKEND_PORT` | 必填，样例使用 `8080`。直接运行后端或使用本地启动脚本时，在指定的环境文件中填写。独立启动 SPA 时，通过进程环境指定。 |
| `DATABASE_URL`、`DATABASE_USERNAME`、`DATABASE_PASSWORD` | 后端启动必填。URL 指向实际数据库，样例库名为 `kejian`。用户名和密码属于应用运行账号，`db init` 要求填写应用密码。 |
| `DATABASE_OWNER_USERNAME`、`DATABASE_OWNER_PASSWORD` | 使用 `db init` 或 `db migrate` 时填写。此账号与应用运行账号不同。 |
| `REDIS_URL`、`REDIS_NAMESPACE` | 后端启动必填。命名空间按原样作为 Redis 键前缀，例如 `kejian_cache:sk-02`。Redis 必须配置 `maxmemory-policy noeviction`，不得驱逐或局部删除 Embedding 配额命名空间；重启或键丢失后的共享恢复屏障见 [I02 契约](docs/design/implementation-plan/iteration-02/runtime-dependencies-contract.md#embedding-供应商准入)。 |
| `ELASTICSEARCH_URL`、`ELASTICSEARCH_USERNAME`、`ELASTICSEARCH_PASSWORD`、`ELASTICSEARCH_TIMEOUT_MS`、`ELASTICSEARCH_INDEX_PREFIX` | 后端启动必填。启动时校验配置，执行检索操作时连接 Elasticsearch。索引前缀是该部署的统一 namespace，运行时代次索引和维护删除范围必须共同使用它。同机回环允许认证 HTTP，跨主机使用 HTTPS。见 [SK-07 配置与验收](docs/design/implementation-plan/08-SK-07检索适配器配置与验收.md)。 |
| `DASHSCOPE_BASE_URL`、`DASHSCOPE_API_KEY`、`DASHSCOPE_EMBEDDING_MODEL`、`EMBEDDING_DIMENSIONS`、`EMBEDDING_CALL_TIMEOUT_MS` | 后端启动必填。填写模型端点、凭据、模型名、维度和整次出站截止时间。 |
| `EMBEDDING_QUOTA_GROUP`、`EMBEDDING_REQUESTS_PER_MINUTE`、`EMBEDDING_INPUT_UNITS_PER_MINUTE`、`EMBEDDING_MAX_IN_FLIGHT` | 后端启动必填。由环境负责人填写实际共享配额组及已批准的请求、输入量和并发上限。输入量单位为 UTF-8 字节。 |
| `RABBITMQ_HOST`、`RABBITMQ_PORT`、`RABBITMQ_VHOST` | 后端启动必填。开发和测试使用隔离 vhost；生产使用 `/project2`。 |
| `RABBITMQ_PUBLISHER_USERNAME`、`RABBITMQ_PUBLISHER_PASSWORD` | 只向登记交换机发布的运行账号。 |
| `RABBITMQ_CONSUMER_USERNAME`、`RABBITMQ_CONSUMER_PASSWORD` | 只读取登记工作队列的运行账号。 |
| `RABBITMQ_MANAGEMENT_URL` | 仅供维护入口连接 RabbitMQ Management API；管理员通过命令和终端输入。 |
| `RABBITMQ_TOPOLOGY_VERSION` | 供维护入口的 `db init` 和统一 `reset` 使用。数据库 `async_runtime_state` 是应用核对版本的事实源，生产应用文件不重复保存。 |
| `ACCOUNT_INVITATION_TTL`、`ACCOUNT_EMAIL_VERIFICATION_TTL` | ISO-8601 时长。前者同时决定邀请记录和邀请链接；后者统一决定注册、找回密码和换邮箱验证码。维护入口只需 `ACCOUNT_INVITATION_TTL`。 |
| `ACCOUNT_VERIFICATION_RETENTION` | 过期验证记录保留和邀请补发窗口。 |
| `SESSION_ENTRY_SIGNING_KEY`、`ACCOUNT_VERIFICATION_KEY`、`SESSION_ABSOLUTE_TTL`、`SESSION_IDLE_TTL`、`SESSION_RENEW_INTERVAL` | 后端启动必填。使用独立生成的密钥及有效的会话时间。 |
| `OSS_REGION`、`OSS_ENDPOINT`、`OSS_ACCESS_KEY_ID`、`OSS_ACCESS_KEY_SECRET`、`OSS_MATERIAL_BUCKET`、`OSS_PREFIX` | 后端启动必填。头像存储使用配置的存储桶与路径前缀。 |
| `SMTP_CONNECTION_TIMEOUT_MS`、`SMTP_READ_TIMEOUT_MS`、`SMTP_WRITE_TIMEOUT_MS` | 后端启动必填。分别限制 SMTP 建连、读取和写入时间。 |
| `APP_ROLE` | 进程显式提供 `api`、`worker` 或 `scheduler`，不写入共享环境文件。 |
| `API_INSTANCE_COUNT`、`WORKER_INSTANCE_COUNT` | 默认各 2。开发端口从 `APP_BACKEND_PORT` 依次分给 API、Worker、唯一 Scheduler，默认 8080–8084。 |
| `OUTBOX_PUBLISH_BATCH_SIZE`、`OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS`、`OUTBOX_RECOVERY_INTERVAL_MS` | Scheduler 每路批量、确认超时及补偿间隔，默认 20、3000、3000。补偿设 0 仍按提交、到期与重连唤醒。 |
| `RUNTIME_RECOVERY_INTERVAL_MS`、`COURSE_RECEIPT_BATCH` | Worker 按恢复命令对账，默认每 30000 毫秒触发，课程每批 20 个候选。 |
| `PAGINATION_MAX_ITEMS`、`ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS` | 单页上限和过期凭证清理间隔（毫秒）。 |
| `APP_ENV` | 必填。开发和测试用 `dev`，生产运行和维护用 `prod`。应用据此选择 Spring profile，维护 CLI 据此限制开发样例命令。 |

后端启动时校验 PostgreSQL 和 Redis 配置并连接两个服务，任一服务连接失败都会中止启动。双端前端不读取这些文件。本地共用文件设置 `APP_ENV=dev` 时，后端会排除迁移账号字段。生产运行文件只配置应用账号，迁移账号只写入生产维护文件。

单独启动一个 API 的示例如下。完整部署按[三角色发布说明](scripts/deploy/README.md)执行，先使用 Maintenance 完成数据库迁移与 MQ 拓扑配置。各 JVM 的 `/readyz` 检查生命周期、PG 运行门和 Redis。Worker 还要求全部必需队列已订阅，Scheduler 要求持有独占锁、LISTEN 已连接且 RabbitMQ 发布通道可用。未就绪返回 HTTP 503。后台进程只在回环地址提供健康检查。

```sh
APP_ROLE=api java -jar backend/backend-app/target/backend-app-0.0.1-SNAPSHOT.jar --env-file=backend/.env.prod
```

#### 资料上传与提取

单个原件的上传上限由 `MATERIAL_MAX_UPLOAD_BYTES` 控制，默认 100 MiB。提取按确认记录校验并读取完整的 OSS 原件。

DOCX、PPTX 和 XLSX 在 JVM 堆内解压。两项展开预算分别控制单条目和整个文件，默认 100 MiB 和 256 MiB。启动时要求上传上限不大于单条目预算，单条目预算不大于总预算。原件、解压副本和解析结果都可能占用堆内存。`MATERIAL_EXTRACTION_PLANNED_DEADLINE_SECONDS` 只记录任务的计划截止时间，不会中断正在读取或解析的任务。扫描、重试、签名有效期、MQ 和表单长度的配置见 [后端开发样例](backend/.env.dev.example)。

两端 SPA 构建和开发服务器从进程环境读取以下公开配置。资料、附件、头像和封面共用直传空闲时限。上传结果不明时仍用原票据确认，确认请求最多等待 180 秒。详见[超时、续租与恢复](docs/design/implementation-plan/iteration-03/runtime-dependencies-contract.md#超时续租与恢复)。

| 配置项 | 默认值 |
| --- | --- |
| `PUBLIC_MATERIAL_UPLOAD_TIMEOUT_MS` | `45000`，等待新的 PUT 上传进度或最终响应的空闲时长 |
| `PUBLIC_MATERIAL_PAGE_SIZE` | `20` |
| `PUBLIC_MATERIAL_PAGE_SIZES` | `10,20,50` |

分页选项应在后端 `PAGINATION_MAX_ITEMS` 允许的范围内。

#### 初始化数据库

安装 PostgreSQL 18 和 pgvector。使用 Redis 时另行启动 Redis 8。

使用 OpenSSL 分别生成应用账号和迁移账号的随机密码，将两次输出依次填入 `DATABASE_PASSWORD` 和 `DATABASE_OWNER_PASSWORD`。

```sh
openssl rand -hex 32
```

从仓库根目录构建维护 JAR，首次用现有的 PostgreSQL 管理员执行 `db init`。管理员需要能创建角色、创建数据库并安装 `vector` 扩展。`--interactive` 在终端询问管理员用户名和密码，密码无回显。也可通过 `--admin-user <login>` 给出用户名，只在终端输入密码。非交互首次初始化使用 `--admin-user <login>`，并临时注入进程环境 `POSTGRES_INIT_ADMIN_PASSWORD`，凭据不写进环境文件或日志。已经初始化的库直接跳过，无需输入管理员凭据。

```sh
./backend/mvnw -f backend/pom.xml -pl maintenance -am package -DskipTests
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar db init --env-file=backend/.env.dev --interactive
```

`db init` 根据配置创建缺失的数据库和两个角色，由迁移账号拥有数据库并执行 Flyway。工具配置专用库的连接与 `public` schema 权限，运行账号取得业务表读写权限。日常 `db migrate` 先验证账号，再执行 Flyway 并同步应用账号的对象权限，数据库和 schema 的连接授权由 `db init` 管理。重跑保留现有数据和角色密码，配置中的凭据必须与已有角色匹配。如果已有专用库由配置的迁移账号拥有，`db init` 也支持接管已收回 `PUBLIC CONNECT` 的库。它按需授予应用账号连接权限，失败时撤回本次授予。数据库已由其他角色拥有时，命令会拒绝执行。生产发布使用 `backend/.env.maintenance`。首次执行 `db init`；已有库发布执行 `db migrate`。完成迁移后可用运行文件启动新版本。`db init` 已完成运行状态初始化；演示账号由运维手动准备，不是发布或启动条件。

```sh
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar db migrate --env-file=backend/.env.maintenance
```

`db init` 首次执行 Flyway 后初始化异步运行状态，并写入仅迁移账号可访问的完成标记。再次运行时遇到标记直接跳过初始化与内部 Flyway，不更改已有代次、拓扑或 `FENCED`。升级时仍明确运行 `db migrate`；不要用重复的 `db init` 代替升级。`db seed` 在单笔 PostgreSQL 事务中写入演示与业务数据，不启动应用，也不依赖源码、Node 或 HTTP 后端。演示账号与正式管理员用不同入口：

- **演示或本地真实登录：** 应用停止时对已初始化、迁移完成且异步状态为 OPEN 的专用库执行 `db seed --env-file=<专用文件>`。它一次性创建原 `student@example.test`、`admin@example.test` 和完整课堂情景账号（管理员、教师、学生、受邀教师共 15 个），为新建账号各自生成随机密码，只写入环境文件旁的 `.project2/demo-accounts-*.json`。终端只输出路径；manifest 含明文密码，保持私有，不提交也不公开分享。已生成主课的库重跑会跳过。首次写入保留已有基础管理员与学生密码，其他情景账号重名会中止并回滚数据库操作。本项目的 `APP_ENV=prod` 教学部署也使用同一入口：迁移完成后由运维手动运行 `db seed --env-file=backend/.env.maintenance`，在演示前备好即可，不绑定启动或切换流量。注意 `db seed` 会按环境文件中的 `OSS_REGION`、`OSS_ENDPOINT`、`OSS_ACCESS_KEY_ID`、`OSS_ACCESS_KEY_SECRET`、`OSS_MATERIAL_BUCKET` 和 `OSS_PREFIX` 向 OSS 真实上传演示文件。不把 manifest 内容写进日志，也不上传为 CI／发布产物或提交到 Git；演示管理员凭据只交给有权操作的人。
- **正式管理员：** 迁移完成后，由受权操作员用已确认归属的邮箱登记管理员邀请。系统异步发送[管理端激活链接](docs/design/implementation-plan/iteration-01/00-public-contract.md#双端邀请激活)。收件人打开链接，填写显示名、密码和确认密码；激活成功后进入管理端登录页。重复登记同一待接受邀请返回原状态；已有启用管理员保持原凭据。

```sh
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar account create-admin --env-file=backend/.env.maintenance --email admin@your-domain.example
```

首次初始化 RabbitMQ 和 Elasticsearch 时，分别传入各自的管理员用户名，并在终端无回显输入密码。

RabbitMQ Management 插件启用后，`mq init` 按环境文件创建隔离 vhost、缺失的发布和消费账号、核心交换机及 quorum 死信队列。现有账号密码保留，命令用已配置凭据验证两个账号能连接目标 vhost。账号名、密码以及 AMQP 地址和 vhost 都来自环境文件；发布账号只有登记交换机的 write 权限，消费账号只有登记工作队列的 read 权限。账号认证失败时命令失败。该命令不授予应用账号拓扑修改或管理权限。

两个命令均可用 `--interactive` 在终端输入管理员用户名和密码，或用 `--admin-user <login>` 预先指定用户名。密码均无回显。

```sh
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar mq init --env-file=backend/.env.maintenance --interactive
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar es init --env-file=backend/.env.maintenance --interactive
```

`es init` 为指定索引前缀创建缺失的运行账号及角色。运行账号可在部署专属前缀内创建索引、批写、刷新、查询、删除退役模型代的索引和清理指定 scope。重跑验证当前权限和配置中的密码，已有角色授权不匹配时停止。 [Elasticsearch 初始化配置](docs/design/implementation-plan/08-SK-07检索适配器配置与验收.md#账号初始化)

变更 `DASHSCOPE_EMBEDDING_MODEL` 或 `EMBEDDING_DIMENSIONS` 后重启应用。构建期间保留旧模型访问权限。应用核验新索引后自动切换，失败时继续使用旧代。切换后等待两分钟，再由应用定期清理旧索引。整个活动索引丢失时，应用从 PostgreSQL 向量快照恢复并核验，恢复不调用模型。详见[模型换代与旧索引清理](docs/design/implementation-plan/08-SK-07检索适配器配置与验收.md#模型换代与旧索引清理)。

### 完整课堂演示

校园微气候调查涵盖课程审核、资料修订、学生反馈和教研组移交。观测值为教学模拟数据，Markdown 和原件随维护 JAR 打包。准备阶段只需要数据库和 OSS，应用保持停止。教学部署使用[同一维护入口](scripts/deploy/README.md#教学演示数据)。

使用当前版本从专用空环境初始化。原分支已归并的资料迁移与 `material_version.joint_review_request_id` 列、部分索引均定义在 V20；课程随附资料冻结表与课程审核表同由 V8 创建，通知约束直接定义在 V47，旧库不能原地迁移到本基线。若已用本版 `reset` 完成初始化，直接从 `db seed` 开始。首次使用还需按下文配置 RabbitMQ、Redis 和 Elasticsearch。

```sh
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar db init --env-file=backend/.env.dev --interactive
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar db seed --env-file=backend/.env.dev --output-dir=backend/.project2
./scripts/daemon.sh start --env-file=backend/.env.dev
```

- `--env-file` 指定目标数据库和 OSS。离线写入不连接 API。可选的 `--output-dir` 指定此次凭据目录，默认是配置文件同级的 `.project2`。私下保管 `demo-accounts-*.json`，不要提交或上传。
- 命令先在数据库事务外把演示原件和 49 份课程封面 JPG（9 张照片和 8 张计算机课程插画，每门课有独立对象键）上传到专属 OSS 前缀，并用与运行时相同的提取器同步生成文本块和内容摘要；随后写入演示账号、样例课程及其封面引用、资料与既有情景状态。演示主课先准备草稿和已确认、提取 `READY` 的待送审资料，再由维护专用应用装配在同一事务中调用与正常 UI 相同的课程领域服务完成首次联合送审和联合批准；审核记录、`course_review_material`、资料候选联合占用、首次发布候选和双方待执行索引任务均由领域服务正式生成，不预写主课审核结论或伪造索引回执。任一数据库写入失败都会回滚；重跑按确定性对象键复用已上传的原件与封面，已完成的主课库会跳过。
- 全新专用库中，原有 9 门情景课保留审核、撤回和下线等状态。另有 10 个分类各 4 门课，全部走送审、批准和索引流程。后台核验完成后预计有 43 门公开课、62 节正文。已有主课的库重跑会跳过，不会自动补课。
- [问答演示清单](backend/maintenance/src/main/resources/demo/qa/README.md)列出学生和教师的 5 个本人会话、附件、引用反馈、异议和额度窗口。5 个标题均通过正式标题生成逻辑预先采集，seed 离线写入标题和首问关联，无需调用模型。真实附件还需配置私有 `OSS_QA_BUCKET`。试问可用 `student`，`field5` 用于演示五小时额度耗尽。
- 情景数据保持幂等，重复执行不新增重复账号、素材对象、课程、审核、提取块、索引任务、反馈、学习记录或通知；已由应用推进的发布与阅读状态不会被覆盖。
- `db seed` 不调用嵌入模型、不写向量快照、Elasticsearch 索引、索引尝试或发布回执。应用启动后由原有后台任务发布索引任务、登记索引尝试、完成嵌入与核验；需要真实模型、Elasticsearch、RabbitMQ、Redis 和 OSS 配置。主课的课程候选与随附资料版本沿用联合审核正式发布路径，双方各自完成索引核验后才由课程发布协调事务统一切换公开指针；切换前课程与资料均不公开，核验通过后学生可从搜索进入节正文并打开资料。seed 只提交联合审核结果与索引意图，后续 Outbox 发布、索引登记、核验和回执应用由应用进程在各自事务中完成，不受 `db seed` 单笔写入事务约束；资料永久不可用或来源变化时按正式规则作废联合候选并保留上线旧版或草稿。若发布尚未完成，请检查管理端的资料、课程审核、模型调用记录和本机开发日志，不伪造失败或直接放行可见性。

每个短名后接 `@example.test`。切换角色时使用独立浏览器上下文，同一主机的不同端口共享 Cookie。

### 用选课系统演示推荐和知识网络

Worker 启动核对及其派生计算会跳过日常合并等待。仍在等待首次发布的课程通过索引核验并正式上线后才参与计算。等课程发布、知识网络和个人推荐任务完成后，用 `student@example.test` 登录[业务端](http://127.0.0.1:3000/login)。在「学习空间」查看最近浏览和推荐，在顶栏「课程网络」搜索“选课”。打开任一课程主页，在课程介绍下方查看章节网络。点击节点可打开详情，从工具栏按需查看完整列表。已有阅读位置时，「继续学习」会打开上次读到的节。8 门计算机课各有 3 节，下面是一条可以现场讲解的路线。

| 演示问题 | 可以打开的课 |
| --- | --- |
| 选课页从哪台机器取课表？ | 《DNS 如何找到选课系统》《反向代理怎样分配选课请求》 |
| 为什么课表加载成功，显示的余量却可能过时？ | 《TCP 怎样补齐丢失的数据》《HTTP 缓存与选课余量》 |
| 两人都看到最后一个名额，谁能选上？ | 《用 B+ 树查一张课表》《数据库事务与最后一个名额》 |
| 提交超时后再点一次，会多扣座或收到两封信吗？ | 《重复提交与选课幂等性》《选课成功后如何可靠通知》 |

`student` 已按顺序读过 HTTP 缓存、事务和重复提交共 7 节，可以从《重复提交与选课幂等性》第 3 节继续。切换到 `field6` 查看最近的数据库学习记录，切换到 `field7` 查看网络学习记录。`field4` 没有预置访问，首次打开时可对照推荐区块隐藏的状态。推荐会排除已访问课程，具体排序和跨课连线取决于实际索引向量。

### 资料、审核与账号情景

1. **Worker 核验并联合发布后，学生韩舟（field5）** 登录[业务端](http://127.0.0.1:3000/login)，搜索“城市热岛”查看公开正文与真实封面，并在课程正文打开样带 JPEG、讲义 PDF、记录单 DOCX、观测表 XLSX、曲线 PNG 和汇报 PPTX；课程级资料另有高温安全简报。主课与随附资料已在 seed 时完成联合送审和批准，无需再次送审。
2. 在[我的反馈](http://127.0.0.1:3000/feedback)和[通知](http://127.0.0.1:3000/notifications)查看记录单修订。原表没有仪器偏差栏，新版增加复核人、偏差和校正公式。换江澄（field6）查看洒水干扰的异议，换叶芷（field7）看待处理的章节建议。
3. **教师林知夏（field0）** 打开[教师工作区](http://127.0.0.1:3000/teacher)，在课程信息页上传、更换或移除 JPG/PNG 封面（不超过 5 MB），进入主课节编辑器查看 Markdown、资料绑定和三种展示方式。周砚（field1）的[维护事项](http://127.0.0.1:3000/teacher/maintenance)中保留河岸步道的待接收移交。校园风场的历史中，周砚拒绝后由沈禾（field2）接手、补题、完成。随后课程复审通过，经历冬季暂停和更换点位后的重新上线。受邀教师郑雨青（guest）承接管理员指派的潮位复核。
4. **管理员许明远（dean）和陈晓舟（review）** 登录[管理端](http://127.0.0.1:3001/sign-in)。先看[未读通知](http://127.0.0.1:3001/notifications)中的反馈异议和移交，风场课程中，原处理人退出课程后，未结的台阶选点问题回到管理员队列。再查[课程审核](http://127.0.0.1:3001/courses)，查看主课联合审核记录，以及“地图上的十五分钟”的两版内容与下线申请。老街年轮已下线，样方课程待审，降雨课已撤回，噪声地图保留为草稿。
5. 在[资料管理](http://127.0.0.1:3001/materials)查看记录单版本和下架影响。旧广场点位已下架，夜间值班表待决，风向记录卡经历撤回和驳回并限制新增绑定。再看[统计](http://127.0.0.1:3001/statistics)的访问、反馈和实际模型调用。
6. [账号管理](http://127.0.0.1:3001/accounts)中，顾小满（field3）待审，许宁（field4）被驳回，方言（field8）已恢复，宋晓（field9）已停用。邀请页保留待接受、已接受、已取消和已过期四种记录。

为便于重复演示，建议先查看详情与时间线，最后再处理待审事项。打开通知会改变已读状态。

### 统一重置 PostgreSQL、RabbitMQ、Redis、OSS 和 Elasticsearch

`reset` 使用一份环境文件，先检查 PostgreSQL 登录与活动会话、RabbitMQ vhost 与账号权限、Redis 连通性、两个 OSS 桶的私有 ACL、版本状态和列举权限，以及 Elasticsearch 集群、索引名称范围和删除权限。任一 OSS 桶已开启或挂起版本控制，或返回未知状态时，预检会在清空任何组件前停止。省略确认参数只预演。使用 `--interactive` 时在同一次命令内预演并输入完整确认值。开发的确认值以 `RESET_DEV-` 开头，PostgreSQL、RabbitMQ、Redis 和 Elasticsearch 须指向本机。生产的确认值以 `RESET_PROD-` 开头，目标从 `.env.maintenance` 读取。确认值绑定预演显示的目标清单，执行时复制预演输出的完整值。运行账号密码和 OSS 凭据可由进程环境提供。使用 `--interactive` 可在终端依次输入 PostgreSQL、RabbitMQ 和 Elasticsearch 各自的管理员账号与密码。工具先验证上一项凭据，再询问下一项。也可用对应的 `--*-admin-user` 参数显式传入用户名。PostgreSQL 超级用户通过 postgres 库核对集群和目标库标识、所有者与活动连接。确认后删除并重建整个专用库，保留集群登录角色，安装 vector，由所有者从头执行 Flyway 并重新授权。旧迁移历史和所有自定义 schema 都会清除。有连接时停止，不强制断开。删库后中断可重新预演。ES 管理员须有 manage_security，确认后按 es init 规则配置运行角色。所有组件清理完成后生成新 recovery_epoch 并写入初始化标记。跨组件操作不能整体回滚。开发和生产均须显式传入 `--oss-mode=prefix` 或 `--oss-mode=bucket`。前者只清理两个目标桶中以 `OSS_PREFIX/` 开头的对象，后者清理两个目标桶中的全部对象。模式和前缀都写入预演并绑定确认值。

```sh
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar reset --env-file=backend/.env.dev --oss-mode=prefix --interactive

java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar reset --env-file=backend/.env.maintenance --oss-mode=bucket --interactive
```

RabbitMQ 维护管理员须能连接 AMQP 默认 vhost `/`。预检通过 Management API 核对临时 AMQP 连接的随机名称。如果接口只返回轻量连接记录，则核对该连接的本地与对端 IP、端口，并逐账号查询目标 vhost 的连接。两种校验方式都无法识别临时连接时，重置在写入前停止。默认 vhost 保留。预演和确认执行均在写入前验证发布者和消费者能登录实际目标 vhost，重建后复验。若重建中断导致 vhost 或权限缺失，先用同一环境文件运行 `mq init` 补齐拓扑，再重试 reset。 [RabbitMQ 客户端连接名](https://www.rabbitmq.com/client-libraries/java-api-guide#client-provided-names)

Elasticsearch 的运行时和维护文件必须使用同一个部署独占 `ELASTICSEARCH_INDEX_PREFIX`。reset 预演会列出由该前缀派生的具体索引，并将集群 UUID 与前缀纳入确认值。配置和权限见 [SK-07 配置与验收](docs/design/implementation-plan/08-SK-07检索适配器配置与验收.md#统一重置)。

执行前停止应用、消费者、发布器和上传写入，并等待已发放的直传授权失效。生产执行前备份并核对可用的恢复点，确认两个桶和数据库均为该部署专用。命令删除并重建 PostgreSQL 专用库，从头执行迁移，旧 Flyway 历史和自定义 schema 均会丢失，重建 RabbitMQ vhost、拓扑和权限，保留运行账号及密码，清理 Redis 命名空间，按所选范围分页批量删除两个 OSS 桶中的对象并保留桶配置，每批最多 1,000 个，逐项核对成功结果，然后删除维护前缀下的 Elasticsearch 检索投影索引。所有步骤完成后初始化异步运行时状态。跨组件步骤无法一起回滚，失败时保持应用停止，根据报错阶段修复后重跑，或从一致的备份恢复数据库、对象与消息状态并重新生成缓存。

开发环境如与当前结构不匹配，先停服务，核对专属目标并确认可丢弃范围后再按需执行 init 或 reset。保留 Flyway 增量迁移。统一 reset 会重建整个专用数据库和 vhost，删除自建 schema、迁移历史、消息、Redis 命名空间数据、指定前缀的 ES 索引以及两个 OSS 目标选中范围的对象。仅需重建单项时避免扩大清理范围。参见[下一次 Demo 更新清单](scripts/deploy/README.md#下一次-demo-更新清单)。

统计重投回归在 CI 中显式启用 `-Dit.statisticsRabbit=true`，仅使用回环地址和独立的 `sk03-ci` vhost。配置和复跑命令见[三角色补验](docs/design/implementation-plan/03-阶段准入与验收安排.md#111-补验与移交2026-12-20)。

真实集成验证需要一份独立环境文件，设置 `APP_ENV=dev`，指向空的本地 PostgreSQL 数据库及带显式端口的本地 Redis 8。为集成测试预先创建应用角色、迁移角色和由迁移角色拥有的空库，并在空库安装 `vector` 扩展。PostgreSQL 需启用密码验证，以验证错误凭据路径。每次重跑都使用新的空库。运行整个后端的真实集成测试时，把下文的 RabbitMQ 测试配置也放在同一份环境文件中。各适配器可单独运行。

```sh
./backend/mvnw -f backend/pom.xml verify -Pintegration "-Dit.envFile=/absolute/path/to/test.env"
./backend/mvnw -f backend/pom.xml -pl maintenance -am verify -Pintegration "-Dit.envFile=/absolute/path/to/pg-test.env"
./backend/mvnw -f backend/pom.xml -pl adapter-redis verify -Pintegration "-Dit.envFile=/absolute/path/to/redis-test.env"
```

RabbitMQ 独立集成测试和 PostgreSQL＋RabbitMQ 组合测试使用本机 Broker 和隔离 vhost。测试文件沿用 `backend/.env.dev.example` 中的 RabbitMQ 配置键。将 `RABBITMQ_VHOST` 设为名称以 `sk03-` 开头的隔离 vhost，分别提供管理员、发布账号和消费账号凭据。测试用管理员创建并清理随机命名的单分片 quorum 队列；发布和消费仍分别使用应用发布账号、应用消费账号，以核对实际最小权限。

```sh
./backend/mvnw -f backend/pom.xml -pl adapter-rabbitmq verify -Pintegration "-Dit.envFile=/absolute/path/to/rabbitmq-test.env"
```

首次初始化和接管已有库的集成测试，可在隔离 PostgreSQL 实例上额外传入 `-Dit.dbInitEnvFile=/absolute/path/to/admin.env`。该文件设置 `APP_ENV=dev`，`DATABASE_URL` 指向本机 `postgres` 维护库，`DATABASE_USERNAME` 和 `DATABASE_PASSWORD` 填写该临时实例的管理员凭据。用例会创建并清理自己生成的专用库和角色。


## SK-05 共享 API

后端从 `/openapi.json` 提供 OpenAPI 定义。业务端和管理端从各自的 `src/api.ts` 使用同一个 Axios 客户端和生成的类型。

当前契约中的操作统一标为 `x-implementation-status: implemented`。`Project2ApplicationTest` 启动 API 角色，按 HTTP 方法和路径模板双向核对实际发布的 OpenAPI 与 Spring 注册的 `/api/v1` 业务路由，包含 SSE。生产部署和验收进度由 [#121](https://github.com/iy88/se-course-project-2/issues/121) 单独跟踪。新增或修改契约后，从仓库根运行以下命令。

```bash
pnpm --dir frontend generate:contracts
pnpm --dir frontend check:contracts
pnpm --dir frontend test
./backend/mvnw -f backend/pom.xml -pl backend-app -am test -Dtest=ApiContractTest,Project2ApplicationTest -Dsurefire.failIfNoSpecifiedTests=false
```

后端控制器默认要求有效 Session，通过 `@ApiAccess` 声明所需的最低能力或入口上下文校验。业务控制器负责对象级授权。账号模块通过 `SessionAccess` 提供会话与 CSRF 验证，组件缺失或认证依赖中断时受保护请求拒绝访问。生产同源写入所需的 Nginx 转发头和 Tomcat 回环信任配置见[双域 HTTPS 与 API 上游](docs/design/运行与部署说明.md#双域-https-与-api-上游)。

样例路由只在契约测试中注册。测试使用会话替身覆盖分页、匿名拒绝、能力不足、CSRF 缺失和认证依赖中断。A-00／A-02～A-05／A-18／A-27／A-28 提供入口、会话、改密、邮件验证、找回密码与换绑邮箱。邮件验证和凭据更新通过公共账号端口完成。

### 双端浏览器测试

```sh
pnpm --dir frontend exec playwright install chromium
pnpm --dir frontend test:e2e
pnpm --dir frontend --filter user-web test:e2e
pnpm --dir frontend --filter admin-web test:e2e
```

截图采集是单独的手动任务。从仓库根目录运行 `pnpm --dir frontend test:screenshots`，或进入单端目录运行 `pnpm test:screenshots`。截图写入该应用的 `test-results/screens`，默认 `test:e2e` 只运行回归用例。

运行单端命令只拉起该端的开发服务器，通过同源假 API 验证浏览器测试入口，不需要启动后端。真实登录冒烟仍按首轮实施计划，在正式账号和会话端点完成后任选一端验证。

## SK-06 质量门禁

从干净工作区执行后端 Maven `verify`，会编译、测试并运行 Checkstyle、Spotless 和 PMD。前端从 workspace 根执行检查，覆盖双 SPA 和共享包。生成的 OpenAPI 类型通过 `check:contracts` 核对。

```sh
./backend/mvnw -f backend/pom.xml clean verify
pnpm --dir frontend install --frozen-lockfile
pnpm --dir frontend lint
pnpm --dir frontend format:check
pnpm --dir frontend typecheck
pnpm --dir frontend check:contracts
pnpm --dir frontend test
pnpm --dir frontend build
```

覆盖率使用同次干净构建中的单元测试与集成测试数据。先按[真实集成测试配置](#本地-postgresqlredis-和示例数据)准备空库、Redis 命名空间和 RabbitMQ vhost。以下示例中的 `test.env` 和 `admin.env` 分别是集成用例配置和 PostgreSQL 初始化用例的管理员配置。在仓库根执行：

```sh
./backend/mvnw -f backend/pom.xml clean verify -Pintegration \
  "-Dit.envFile=/absolute/path/to/test.env" "-Dit.dbInitEnvFile=/absolute/path/to/admin.env"
python3 quality/check_coverage.py
```

覆盖率门槛为行 85%、分支 65%。`maintenance` 仍构建、检查和测试，其用例执行适配器所得数据计入相应生产模块，维护代码本身不计入分母。CI 测试使用外部服务替身；SK-04 的临时真实服务探针已从维护 JAR 退役。`experiments/` 独立运行。

源码度量使用 [`quality/limits.json`](quality/limits.json) 中的阈值与源码路径。安装依赖时使用 Python 3.13 虚拟环境。

```sh
python3 -m pip install -r quality/requirements.txt
python3 -m unittest discover -s quality -p 'test_*.py'
python3 quality/check_metrics.py
```

[GitHub Actions](.github/workflows/ci.yml) 按改动路径选取前后端检查。汇总检查 `Quality Gate` 核对完整计划，检查失败、取消或意外跳过均会使它失败。涉及后端时必须聚合所有测试分片的覆盖率。覆盖率原始计数和阈值写入日志及 Job Summary。测试分片、聚合、诊断和重跑规则见 [CI 与质量门禁操作说明](quality/README.md)。

## 仓库导航

| 路径 | 内容 |
| --- | --- |
| `backend/` | Maven 多模块后端，`backend-app` 为应用启动模块 |
| `frontend/apps/` | 独立构建的 `user-web` 和 `admin-web` |
| `frontend/packages/` | 前端共享包，供应用依赖 |
| `scripts/` | 本地启停入口和文档工具 |
| `experiments/` | 独立构建的技术验证实验 |
| `docs/` | 实施计划、设计基线、需求及附件 |

## 协作与文档

- 工作区、编码、验证与提交规则见 [AGENTS.md](AGENTS.md)。
- 架构、接口契约、工作包与验收入口见 [设计基线索引](docs/design/基线索引.md)。
- 产品范围、业务规则和原型索引见 [需求规格说明书](docs/需求规格说明书.md) 和 [附录与附件索引](docs/appendices/index.md)。
- 修改文档后，可在仓库根目录执行 `python3 scripts/cli.py report` 更新汇编文档，再执行 `python3 scripts/cli.py check` 校验。渲染和导出见 [文档工具说明](scripts/README.md)。

### SMTP、OSS 和百炼

[SK-04 外部服务配置与验收](docs/design/implementation-plan/07-SK-04外部服务配置与验收.md)记录了各环境所需的 OSS Bucket、ACL、RAM、浏览器 CORS、百炼和 SMTP 配置，以及正式整桶清空的受控入口。

## 会话与邮件验证配置

- 运行环境设置 `SESSION_ENTRY_SIGNING_KEY`：至少 32 字节随机值的 Base64URL 编码，同一部署的实例使用同一密钥。不要把真实值提交仓库或放到前端环境。未设置时应用可以启动，但入口签发和登录按依赖故障拒绝。改密钥会使旧入口上下文失效。
- 会话绝对有效期、空闲有效期和续期间隔分别用 ISO-8601 时长 `SESSION_ABSOLUTE_TTL`、`SESSION_IDLE_TTL`、`SESSION_RENEW_INTERVAL` 配置。新库由维护工具 `db init` 初始化，会话表随 V3 账号基线一起创建。
- 邮件验证与投递是后端的必备能力。启动前设置 `ACCOUNT_VERIFICATION_KEY`（32 个随机字节的 Base64URL 编码），运行 `mq init` 建立邮箱验证队列，并按环境样例配置 RabbitMQ 发布／消费账号及 `SMTP_*`。`ACCOUNT_INVITATION_TTL` 同时决定邀请记录与邀请链接期限；`ACCOUNT_EMAIL_VERIFICATION_TTL` 统一决定注册、找回和换绑验证码期限；`ACCOUNT_VERIFICATION_RETENTION` 决定过期凭证保留和邀请补发窗口。均使用 ISO-8601 时长。`ACCOUNT_TEACHER_ACTIVATION_ORIGIN` 和 `ACCOUNT_ADMIN_ACTIVATION_ORIGIN` 对应两端站点；生产用 HTTPS，独立开发环境可用样例中的 HTTP 回环地址。首次邀请及通过 A-19B 补发时，系统把最新一轮链接发送至受邀邮箱；注册、找回和换绑继续发送验证码。
- 入口、登录、邀请、邮件申请和提交限流按 IP、邮箱、账号及签名入口分别配置。开发与生产模板列出每个维度的 `*_LIMIT`、`*_WINDOW` 和冷却值；SMTP 连接／读取／写入超时及邮件发布批次、消费并发、预取、发布确认超时、扫描间隔和凭证清理间隔也由同一环境文件配置。提高共享出口 IP 额度时不应等比例放大用户、邮箱和签名维度。
- 独立安全集成测试使用正式迁移、隔离 PostgreSQL 和 Redis、账号接口与 SMTP 收件箱替身。启动与网关测试显式替换邮件传输 Bean：

  ```sh
  ./backend/mvnw -B -ntp -f backend/pom.xml -pl backend-app -am verify -Pintegration \
    -Dit.test=AccountSessionIT,AccountLifecycleSecurityIT -Dfailsafe.failIfNoSpecifiedTests=false \
    "-Dit.dbInitEnvFile=/absolute/path/to/admin.env" "-Dit.envFile=/absolute/path/to/test.env"
  ```

  管理测试环境文件指向独立开发 PostgreSQL 的 `postgres` 数据库，运行测试环境文件提供隔离 Redis 的 `REDIS_URL`。只创建和清理测试自己的库及命名空间。用例覆盖入口与会话、全会话撤销、验证与重发、双邮箱证明和凭据操作回滚。真实 RabbitMQ → SMTP 投递和双端激活由 [I01-05 账户端到端验收](docs/design/implementation-plan/iteration-01/05-jenkins-cicd.md#账户端到端验收)覆盖。
