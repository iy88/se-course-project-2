# Project2 Jenkins 首次发布

本手册配合[生产部署指南](../../docs/生产部署指南.md)，用于在新主机上配置 Jenkins、systemd 和 Nginx，并用独立空库完成首次发布。

部署前先确定构建来源、目标主机、两个站点的 HTTPS Origin 和服务账号。下表列出各环境需要核对的值。真实地址和凭据应保存在受控配置中。

| 配置对象 | 确认内容 |
| --- | --- |
| 源码与制品 | 仓库地址、受保护分支、候选提交、构建工具版本和制品摘要 |
| 发布目标 | 主机、身份、权限、主机指纹和可用端口 |
| 业务端和管理端 | 各自的域名、证书、静态文件目录及同源 API 路由 |
| 应用进程 | API 和 Worker 实例数、Scheduler 单实例、资源限额与健康检查 |

**使用前检查。** 仓库内的流水线、发布器和站点模板包含固定的环境值。使用者须在自己的部署副本中核对仓库、上传目标、探测域名、来源限制和路由。仅替换配置文件中的 Origin 不能同步修改这些值。未确认目标前不要触发部署。

## 运行角色与端口

同一个发布包里的 `backend/backend-app.jar` 按角色启动，角色由 systemd 进程环境 `APP_ROLE` 提供。

| 角色 | systemd 模板 | 样例实例数 | 回环端口 | 说明 |
| --- | --- | --- | --- | --- |
| API | `project2-api@.service` | 2 | `18180`、`18181` | 唯一对外提供业务 API，由 Nginx 上游负载均衡 |
| Worker | `project2-worker@.service` | 2 | `18280`、`18281` | 独占异步任务消费；只在本机回环开放健康检查 |
| Scheduler | `project2-scheduler@.service` | 1（固定） | `18380` | 独占 Spring 定时和数据库锁；只在本机回环开放健康检查 |

- `API_INSTANCE_COUNT`、`WORKER_INSTANCE_COUNT` 写在 `/etc/project2/application.env`，必须分别填入 1 至 8 的整数，样例各设 2。Scheduler 固定一个，不提供数量开关。端口按实例序号分配：API 使用 `18180` 起、Worker 使用 `18280` 起、Scheduler 使用 `18380`，最大到 `18187`／`18287`，不能与其它服务重叠。
- 每个进程由 systemd 设置 `APP_ROLE` 和该实例唯一的 `APP_BACKEND_PORT`；`application.env` 只保存应用配置，不写 `APP_ROLE`。systemd 进程环境优先于环境文件中的 `APP_BACKEND_PORT`。
- 稳定运行时全部实例共用同一个发布目录和同一个 `backend/backend-app.jar`。健康检查统一为回环 `http://127.0.0.1:<port>/readyz`，要求 `status=UP`；只有 API 端口进入 Nginx `project2_api` 上游。
- 正式和教学环境的[发布预检](activate-release.py)都要求 `maintenance.env` 与 `application.env` 逐项填写相同的 `APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT`、`APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT` 和 `APP_LLM_QUOTA_PRICING_VERSION`。任一项缺失或不一致时停止发布。

### 单机 20 vCPU、16 GiB 预设

以下为容量估算示例。请按可用资源和实际实例数调整。JVM 参数在 systemd 模板中，连接池和队列参数见 [生产样例](../../backend/.env.prod.example)。压测使用的机器和模型回放条件见[实测报告](../../docs/design/evidence/loadtest/测试报告.md#测试范围)。

| 角色 | 实例数 | 单实例堆上限 | ActiveProcessorCount | 单实例数据库连接上限 |
| --- | ---: | ---: | ---: | ---: |
| API | 2 | 1024 MiB | 4 | 16 |
| Worker | 2 | 1792 MiB | 5 | 22 |
| Scheduler | 1 | 768 MiB | 2 | 8 |

五个 JVM 堆上限合计 6.25 GiB。线程栈、直接内存、元空间、操作系统和同机中间件另占内存。ActiveProcessorCount 用于 JVM 线程池等并行度计算，不绑定 CPU。应用池合计最多 84 个连接，另须为维护、迁移及其他客户端保留 PostgreSQL 连接。分别填写 `API_DATABASE_POOL_MAX_SIZE`、`WORKER_DATABASE_POOL_MAX_SIZE` 和 `SCHEDULER_DATABASE_POOL_MAX_SIZE`。每个 API 的 `QA_SSE_MAX_CONCURRENT_READS` 为 2，须给其他请求至少留两个连接。

以下按生产样例的单个问答分片、每个 Worker 启用全部工作订阅计算。队列分组见[公共运行时](../../docs/design/detailed-design/interfaces/公共运行时.md)。

| 队列 | 队列数 | 每 Worker 每队列消费者 | 每消费者预取 |
| --- | ---: | ---: | ---: |
| 验证码、头像清理、资料清理、课程及反馈身份变更 | 5 | 2 | 2 |
| 课程搜索、资料索引写入及清理 | 3 | 2 | 8 |
| 站内通知 | 1 | 3 | 4 |
| 访问统计 | 1 | 1 | 4 |
| 资料提取、运行恢复、问答附件清理 | 3 | 1 | 1 |
| 问答编排与超时、查询向量化、重排、完成回执 | 5 | 2 | 1 |
| 模型规划与正文生成 | 1 | 8 | 1 |
| 会话标题 | 1 | 1 | 1 |
| 问题受理统计 | 1 | 1 | 1 |
| 语义事件与四个语义任务分片 | 5 | 1 | 1 |

每个 Worker 对 26 条工作队列配置 48 个消费者。各队列的消费者数乘以预取数再求和，得到每个 Worker 112 条未确认投递的配置上限。语义队列在多个 Worker 之间采用单活消费，备用消费者不同时处理消息。两条隔离队列不计入工作订阅。[发布契约](release-contract.json)列出的 27 条必备队列包含 `project2.dead.semantic`，不含 `project2.dead.quarantine`。

单分片下，双 Worker 共有 16 个规划与正文消费者、2 个标题消费者。标题队列为 `project2.task.qa.title.0`。规划、正文和标题共享生成模型的 16 个在途名额和每分钟 500 万 Token，标题同时最多占用 1 个。重排和向量各自独立准入，按[生产部署指南](../../docs/生产部署指南.md)核对配置。Scheduler 每路最多读取 40 条 Outbox 消息，每个发布窗口最多 32 条在途。

发布前检查 `MODEL_SEND_WINDOW_MS`、`RERANK_SEND_WINDOW_MS`、`EMBEDDING_SEND_WINDOW_MS`，按顺序对应生成、重排和向量。三项均为正整数，样例各为 5,000 毫秒。三路模型标识和五项 Token 费率由各角色共用的 `application.env` 提供。

样例的 `MODEL_MAX_ATTEMPTS=2` 包含首次执行，保护条件允许时最多补一次。已提交可见输出、结果未知或标题进入发送状态后不自动重发。供应商返回 429 时，同一模型的实例共享退避状态。

问答分片数每增加 1，工作队列增加 8 条。按表中并发与预取值，每个 Worker 增加 20 个消费者和 20 条预取额度。调整分片时同步核对生产者、消费者、拓扑及发布和排空清单。

这些值是容量规划起点。增加实例或并发前，按实例数重算堆、连接及预取总量，在代表性负载下检查进程常驻内存、GC、数据库连接等待、锁等待、各队列积压和端到端延迟。

## Jenkins 与发布输入

- 在 Jenkins 创建 Pipeline 任务，选择 Pipeline script from SCM。填写本环境的代码仓库、受保护分支和只读检出凭据，脚本路径填 `Jenkinsfile`。核对任务与脚本使用同一仓库和分支。下文以 `main` 为例。
- 配置 Linux 构建节点。将 Jenkins 工具名与流水线中的 JDK、Maven、Node 配置对齐。安装 Python 3.12+、Bash、GNU coreutils、Git、OpenSSH 及前端锁定的 pnpm。启用 Pipeline 和 SSH Agent 插件，预先验证并登记仓库与目标主机的公钥指纹。按需安装 Generic Webhook Trigger。
- Jenkins 检出构建开始时的 `main`，先运行部署工具的单测和 Shell 语法检查，再并行构建前后端、打包并自动部署。应用单测、IT 与 E2E 留在 GitHub CI。后端执行 `mvn -B -ntp --ignore-transitive-repositories -Dmaven.test.skip=true clean package`，忽略依赖 POM 引入的额外仓库，避免向 Flyway 声明的第三方仓库请求前缀元数据。前端执行冻结锁文件安装及生产构建。两端 SPA、应用和维护 JAR 绑定同一提交 SHA，工作区产物随构建结束清理。
- [打包脚本](package-release.sh)将 [release-contract.json](release-contract.json) 放入制品中。主机根据其中的协议版本和队列清单执行发布预检。
- 发布凭据与源码只读凭据分开管理。核对上传账号只能写入指定的接收目录并调用授权入口。记录实际检出的 SHA、构建号和制品摘要。并发触发时按环境串行发布，手动构建也执行同样的检查。

### 配置部署触发

可手动触发，或按下表示例配置支持 JSON 推送事件的代码托管平台。事件字段和签名机制以所用平台为准。

| 位置 | 配置 |
| --- | --- |
| Jenkins → Build Triggers | 启用 **Generic Webhook Trigger**。Post content parameter：变量 `webhook_ref`，JSONPath `$.ref`；Optional filter Text 填 `$webhook_ref`，Expression 填 `^refs/heads/main$`。 |
| Jenkins → Token | 为任务分配独立的 Secret Text 凭据，关闭请求正文与变量输出，限制触发来源。 |
| 代码仓库 → Webhook | 仅发送 `main` 的推送事件。使用 HTTPS，在 Jenkins 基地址后追加 `/generic-webhook-trigger/invoke`。通过受保护的请求头传递凭据，避免写入 URL。 |

先完成环境初始化。使用独立测试任务验证其他分支不会触发发布，目标分支只触发一次。确认构建与部署目标正确后再启用正式触发器。

## 站点与反向代理

1. 为两个站点分别配置 DNS、证书和 HTTPS。可使用同一网关按主机名分流，也可以分别设置入口。未匹配的 Host 应拒绝访问。
2. 选择 TLS 终止位置，保护代理到应用的传输。限制后端监听地址和允许连接的上游。只有经过验证的代理可设置客户端地址头，客户端传入的同名头应覆盖或移除。
3. 在[站点模板](nginx/project2-sites.conf.example)中逐项核对站点名、监听端口、代理来源和静态资源根目录。按环境替换相应片段。未使用上游代理时，不要信任客户端提交的转发信息。
4. 两个站点都将 `/api/v1/` 转发给 API 实例。保留浏览器 Origin，向应用传递已验证的 Host、协议、端口和客户端地址。关闭 SSE 缓冲及缓存。验证登录 Cookie 按站点隔离，断线重连后仍能收到事件。
5. 发布器生成的 `/etc/nginx/project2/active.conf` 包含：`project2_api` 上游的全部 API 实例（样例为 `127.0.0.1:18180`、`18181`）、`project2_release_root` 指向当前发布目录、以及维护态开关 `project2_maintenance`。上游启用 keepalive，API 路由片段设置 `proxy_next_upstream` 以便单个 API 实例故障时切换。

课程关键词搜索（`/api/v1/public/courses` 和 `/api/v1/courses` 带 `keyword`）的应用排名期限最多 24 秒，浏览器等待 28 秒。建议入口和各级代理为请求预留至少 30 秒。沿实际访问路径验证长请求与同词并发，检查是否有更短的超时规则。

## 应用主机准备

在新主机上由管理员完成以下安装。Jenkins 负责构建应用包，主机账号、固定执行器、服务模板和网关配置由运维单独管理。

1. **创建账号。** 建立 `project2`、`project2-maintenance` 和 `project2-probe` 三个非登录服务账号，分别使用同名独立组。探针账号不加附加组，无 sudo 权限，不能读应用和维护配置。另建独立发布账号。
2. **安装运行工具。** 在 `/opt/project2/java` 安装 JDK 27，或由 root 将该路径指向完整 JDK。分别以应用和维护账号执行 `/opt/project2/java/bin/java -version`。安装 Python 3.12+、systemd、Nginx、curl、sudo、setpriv、pgrep 和 ss。
3. **准备目录。** 由 root 管理 `/srv/project2/releases`、`/srv/project2/slots`、`/etc/project2` 和 `/etc/nginx/project2`。将 `/srv/project2/incoming` 交给发布账号，权限 0700。按[应用和维护配置](../../docs/生产部署指南.md#3-分开配置应用和维护工具)分别安装两份环境文件。
4. **安装固定入口。** 将 [activate-release.py](activate-release.py) 安装为 `/usr/local/sbin/project2-release`，root 所有、0755。将 [ReleasePreflight.java](ReleasePreflight.java) 安装为 `/usr/local/sbin/ReleasePreflight.java`，root 所有、0644。sudoers 只允许发布账号非交互调用指定发布入口。
5. **安装服务。** 把 [systemd](systemd/) 下的三个 `project2-*@.service` 模板安装到 `/etc/systemd/system/`，执行 `systemctl daemon-reload`。核对上表中五个回环端口均空闲。由发布器创建 `/srv/project2/slots/<port>` 链接并启动实例。
6. **安装站点。** 将 [bootstrap.conf](nginx/bootstrap.conf) 分别复制到 `/etc/project2/maintenance-nginx.conf` 和 `/etc/nginx/project2/active.conf`。安装双站配置及[源站维护页](#源站维护页)列出的片段。验证两个域名都显示维护页后再初始化服务。

## 编排器与特权执行器

[ADR-09](../../docs/design/decisions/adr/ADR-09-发布编排与宿主权限分离.md) 将发布分成两个进程。Jenkins 只把同一提交的 `orchestrate.py` 放进应用包。固定入口 `project2-release` 由管理员安装，上传账户只能请求固定的三参数发布。主机自行计算目标角色、端口与切换模式。发布脚本、Java 预检源码、sudoers 和 Nginx 源站规则不随应用更新。

- 编排器以 `project2-probe` 运行，清空附加组，启用 no-new-privs，使用隔离 Python 和固定环境。它决定启动次序、等待策略和业务冒烟。只用标准输入输出的匿名管道传递协议版本、端口、模式、单步请求及确认。工作进程收不到发布锁和服务凭据。
- 固定入口持锁，校验包、迁移和队列，逐步检查请求顺序。只能启动指定角色与端口各一次。路径、命令、Nginx 内容由主机决定。主机独立核对 systemd、逐实例就绪、双站首页和匿名 API。越序、超时、提前退出或非零退出均阻止提交。
- 维护 JAR 按 `project2-maintenance` 身份执行，应用按 `project2` 身份执行。部署前核对两个账号的目录访问权和执行权限。

## 源站维护页

在 `/etc/nginx/project2/` 下安装以下配置。由 root 管理，确保 Nginx 可读。按[双站模板](nginx/project2-sites.conf.example)在两个虚拟主机中依次引用这些文件。

| 文件 | 首次配置要点 |
| --- | --- |
| [project2-frp-origin.conf](nginx/project2-frp-origin.conf) | 根据实际代理和探针来源设置访问限制，直连时按实际网络配置 |
| [project2-maintenance.conf](nginx/project2-maintenance.conf) | 根据 `project2_maintenance` 开关返回完整中文维护页 |
| [project2-spa.conf](nginx/project2-spa.conf) | 处理首页、深链接、PWA 文件及缓存头 |
| [project2-api-routes.conf](nginx/project2-api-routes.conf) | 将同源 API 和事件流交给 API 实例 |

执行 `sudo nginx -t`，通过后再加载配置。用 GET 分别验证两站首页和 API 返回 503，正文含 `id="project2-maintenance"`，响应头包含 `Cache-Control: no-store` 和 `Retry-After: 30`。检查回环探针与外部 HTTPS 入口，确保公网不会缓存维护页。

## 初始化服务与队列

使用与发布提交一致的维护 JAR，在源站按[首次初始化与账号](../../docs/生产部署指南.md#4-首次初始化与账号)依次执行 `mq init`、`es init`、`db init`。在独立空库初始化后，确认 V1–V17 共 17 条迁移记录全部成功，并核对路由索引和运行状态。正式环境创建管理员邀请，教学环境按下一节准备演示数据。

在 RabbitMQ Management 核对专属 vhost、交换机、队列和绑定。发布身份只能写入 `project2.task`、`project2.event` 和 `project2.dead` 交换机，消费身份只读项目队列。以[发布契约](release-contract.json)的 `requiredQueues` 为准，单分片共 27 条必备队列。下表另列出隔离队列。

| 交换机 | 队列 | Routing key |
| --- | --- | --- |
| `project2.task` | `project2.task.qa.attachment.cleanup` | `qa.attachment.cleanup` |
| `project2.task` | `project2.task.qa.generation.0` | `qa.generation.0` |
| `project2.task` | `project2.task.qa.deadline.0` | `qa.deadline.0` |
| `project2.task` | `project2.task.model.query-embedding.0` | `model.query-embedding.0` |
| `project2.task` | `project2.task.model.rerank.0` | `model.rerank.0` |
| `project2.task` | `project2.task.model.generate.0` | `model.generate.0` |
| `project2.task` | `project2.task.model.completed.qa.0` | `model.completed.qa.0` |
| `project2.event` | `project2.event.qa.question-accepted.statistics.0` | `qa.question-accepted.statistics.0` |
| `project2.task` | `project2.task.qa.title.0` | `qa.title.0` |
| `project2.task` | `project2.task.account.email-verification` | `account.email-verification` |
| `project2.task` | `project2.task.material.extract` | `material.extract` |
| `project2.task` | `project2.task.material.cleanup` | `material.cleanup` |
| `project2.task` | `project2.task.course.search` | `course.search` |
| `project2.task` | `project2.task.qa.index.write` | `qa.index.write` |
| `project2.task` | `project2.task.qa.index.cleanup` | `qa.index.cleanup` |
| `project2.task` | `project2.task.account.avatar-cleanup` | `account.avatar-cleanup` |
| `project2.task` | `project2.task.notification.inbox` | `notification.inbox` |
| `project2.task` | `project2.task.runtime.recover` | `runtime.recover` |
| `project2.task` | `project2.task.statistics.material-open` | `statistics.material-open` |
| `project2.event` | `project2.event.identity.changed.course.0` | `identity.changed.course.0` |
| `project2.event` | `project2.event.identity.changed.feedback.0` | `identity.changed.feedback.0` |
| `project2.event` | `project2.event.semantic` | `semantic.course.changed`、`semantic.learning.confirmed`、`semantic.generation.changed`、`semantic.account.invalidated` |
| `project2.task` | `project2.task.semantic.0` 至 `project2.task.semantic.3` | 每个分片 n 分别绑定 `semantic.vector.project.n`、`semantic.network.refresh.n`、`semantic.personal.refresh.n`、`semantic.corpus.recommend.refresh.n`，n 取 0 至 3 |
| `project2.dead` | `project2.dead.semantic` | `semantic.failed` |
| — | `project2.dead.quarantine` | 隔离队列（`mq init` 创建，无绑定） |

## 教学演示数据

教学环境需要演示数据时，在初始化完成后、启动服务前，由运维使用同一份维护 JAR 执行 `db seed`。策略表为空时，`db seed` 从维护配置读取初始额度和计价版本并写入策略表。Jenkins 不执行 seed。正式环境按[首次初始化与账号](../../docs/生产部署指南.md#4-首次初始化与账号)创建管理员邀请。

执行前核对维护配置中的数据库、拓扑版本和专属 `OSS_PREFIX`。确认资料桶 `OSS_MATERIAL_BUCKET` 和问答附件桶 `OSS_QA_BUCKET` 均与应用配置一致，维护账号能在两个桶的演示对象前缀下查询对象元数据（HEAD）和上传文件（PUT）。提前为维护账号建立可写的私有输出目录，权限 0700。生成的凭据清单仅该账号可读，权限 0600。

```sh
sudo -u project2-maintenance /opt/project2/java/bin/java -jar /path/to/maintenance.jar db seed \
  --env-file=/etc/project2/maintenance.env \
  --output-dir=/var/lib/project2-maintenance/demo
```

命令需要连接 PostgreSQL 和 OSS，可在应用停机时离线重放模型调用，无需 API 地址、Node 或在线模型服务。工具拒绝冲突的数据库地址、未开放或拓扑不符的运行状态、无效的桶和前缀，以及已有其他课程或资料的库。

维护工具先准备提取结果，将资料原件和课程封面上传到资料桶，将演示问答附件上传到问答附件桶。随后在单笔 PostgreSQL 事务中写入账号、课程及其封面引用、资料、审核记录、冻结摘要和待执行索引任务，并重放[问答样例](../../backend/maintenance/src/main/resources/demo/qa/README.md)及模型调用记录。数据库写入失败时整笔事务回滚，已上传的 OSS 对象保留。重跑会按确定性对象键复用符合要求的文件，已完成初始化的演示账号保留首次凭据。

命令成功后再构建并发布。等待 Worker 完成课程与资料的索引核验和联合发布。用示例学生账号搜索《概率论基础》，打开「样本空间与事件运算」中的图片和 PDF，验证资料桶读取。再从历史会话「校园气温记录与期望温差」打开首问的 PDF 和图片附件，验证问答桶读取。切换教师和管理员查看事项与通知。

## 发布预检、切换与冒烟

在 Jenkins 确认检出的提交与初始化所用的维护 JAR 一致。固定入口 `/usr/local/sbin/project2-release <sha> <digest> <upload>` 通过 `/srv/project2/release.lock` 串行执行部署。首次发布使用初始维护路由和全新的发布状态。

1. **预检。** 核对 `APP_ENV=prod`、实例数、服务模板、Java 权限、包摘要、归档文件和提交号。维护账号使用 [ReleasePreflight.java](ReleasePreflight.java) 校验数据库初始化标记、迁移记录、拓扑及队列，分别验证发布和消费身份。
2. **启动。** 保持双站维护，核对回环端口。发布器调用维护 JAR 执行一次 `db migrate`，将各端口的 slots 链接指向本次发布目录，依次启动 Worker、Scheduler、API。每个实例的 `/readyz` 必须返回 200 且 `status=UP`。
3. **切换入口。** 发布器写入 `active.conf`，加载只包含 API 实例的上游。通过本机 Nginx 验证两站首页、业务端 `/courses` 和管理端 `/accounts`。匿名会话请求返回 401，管理端账号列表返回 401 或 403。业务端 `/sw.js` 返回 200，管理端返回 404。
4. **核验结果。** 冒烟通过后启用服务单元并登记 `release-state.json`。若检查失败，保持维护页并核查失败步骤。通过后按[业务与公网验收](../../docs/生产部署指南.md#5-发布和验收)验证课程、资料、问答和会话。

## 本地验证

在仓库根目录执行 `python3 -B -m unittest discover -s scripts/deploy/tests -v`。测试使用临时发布目录和真实打包流程，服务、网络、权限切换及数据库使用替身。装有 Nginx 和 pgrep 时，可执行 `python3 -B scripts/deploy/tests/nginx_handover.py -v`，在回环地址验证维护页、状态码和缓存头。首次发布仍须核对实际主机权限、端口和双站访问。
