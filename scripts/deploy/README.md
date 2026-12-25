# Project2 Jenkins 发布

首次部署请从[生产部署指南](../../docs/生产部署指南.md)开始。每次发布前都要[核对两份配置的变化](../../docs/生产部署指南.md#每次升级都要核对配置差异)，发布后按[业务和公网验收清单](../../docs/生产部署指南.md#5-发布和验收)复验。下文以 Jenkins、Linux、systemd 和 Nginx 为例，部署架构仅供参考。

部署前先确定构建来源、目标主机、两个站点的 HTTPS Origin 和服务账号。下表列出各环境需要核对的值。真实地址和凭据应保存在受控配置中。

| 配置对象 | 确认内容 |
| --- | --- |
| 源码与制品 | 仓库地址、受保护分支、候选提交、构建工具版本和制品摘要 |
| 发布目标 | 主机、身份、权限、主机指纹和可用端口 |
| 业务端和管理端 | 各自的域名、证书、静态文件目录及同源 API 路由 |
| 应用进程 | API 和 Worker 实例数、Scheduler 单实例、资源限额与健康检查 |

**使用前检查。** 仓库内的流水线、发布器和站点模板包含固定的环境值。使用者须在自己的部署副本中核对仓库、上传目标、探测域名、来源限制和路由。仅替换配置文件中的 Origin 不能同步修改这些值。未确认目标前不要触发部署。

## 运行角色与端口

同一个候选发布包里的 `backend/backend-app.jar` 按角色启动，角色由 systemd 进程环境 `APP_ROLE` 提供，不使用命令行参数或运行环境文件里的同名值：

| 角色 | systemd 模板 | 默认实例数 | 回环端口 | 说明 |
| --- | --- | --- | --- | --- |
| API | `project2-api@.service` | 2 | `18180`、`18181` 或 `18182`、`18183` | 唯一对外提供业务 API，由 Nginx 上游负载均衡 |
| Worker | `project2-worker@.service` | 2 | `18280`、`18281` | 独占异步任务消费；只在本机回环开放健康检查 |
| Scheduler | `project2-scheduler@.service` | 1（固定） | `18380` | 独占 Spring 定时和数据库锁；只在本机回环开放健康检查 |

- `API_INSTANCE_COUNT`、`WORKER_INSTANCE_COUNT` 写在 `/etc/project2/application.env`，默认均为 2，可分别调整为 1 至 8；Scheduler 固定一个，不提供数量开关。端口按实例序号分配：常规维护发布的 API 使用 `18180` 起、Worker 使用 `18280` 起、Scheduler 使用 `18380`，最大到 `18187`／`18287`，不能与其它服务重叠。
- 每个进程由 systemd 设置 `APP_ROLE` 和该实例唯一的 `APP_BACKEND_PORT`；`application.env` 只保存应用配置，不写 `APP_ROLE`。systemd 进程环境优先于环境文件中的 `APP_BACKEND_PORT`。
- 稳定运行时全部实例共用同一个发布目录和同一个 `backend/backend-app.jar`。健康检查统一为回环 `http://127.0.0.1:<port>/readyz`，要求 `status=UP`；只有 API 端口进入 Nginx `project2_api` 上游。
- 当前发布包统一走维护窗口，发布器停用新旧端口并集上的所有角色 unit，再按配置启用目标 unit。旧版若使用 `18182/18183`，默认双实例配置下更新后使用 `18180/18181`。

### 单机 20 vCPU、16 GiB 预设

以下为容量估算示例。请按可用资源和实际实例数调整。JVM 参数在 systemd 模板中，连接池和队列参数见 [生产样例](../../backend/.env.prod.example)。已有主机需同步调整应用配置和 unit 模板，重新加载 systemd 配置并重启相应实例后才生效。

| 角色 | 实例数 | 单实例堆上限 | ActiveProcessorCount | 单实例数据库连接上限 |
| --- | ---: | ---: | ---: | ---: |
| API | 2 | 1024 MiB | 4 | 16 |
| Worker | 2 | 1792 MiB | 5 | 22 |
| Scheduler | 1 | 768 MiB | 2 | 8 |

五个 JVM 堆上限合计 6.25 GiB。线程栈、直接内存、元空间、操作系统和同机中间件另占内存。ActiveProcessorCount 用于 JVM 线程池等并行度计算，不绑定 CPU。应用池合计最多 84 个连接，另须为维护、迁移及其他客户端保留 PostgreSQL 连接。角色专用值优先，其次是显式的 DATABASE_POOL_MAX_SIZE，均省略时按上表回退。

以下按生产样例的单个问答分片、每个 Worker 启用全部工作订阅计算。队列分组见[公共运行时](../../docs/design/detailed-design/interfaces/公共运行时.md)。

| 队列 | 队列数 | 每 Worker 每队列消费者 | 每消费者预取 |
| --- | ---: | ---: | ---: |
| 验证码、头像清理、资料清理、课程及反馈身份变更 | 5 | 2 | 2 |
| 课程搜索、资料索引写入及清理 | 3 | 2 | 8 |
| 站内通知 | 1 | 3 | 4 |
| 访问统计 | 1 | 1 | 4 |
| 资料提取、运行恢复、问答附件清理 | 3 | 1 | 1 |
| 问答生成与超时、查询向量化、重排、模型生成与完成回执 | 6 | 1 | 1 |
| 问题受理统计 | 1 | 1 | 1 |
| 语义事件与四个语义任务分片 | 5 | 1 | 1 |

每个 Worker 对 25 条工作队列配置 35 个消费者。各队列的消费者数乘以预取数再求和，得到每个 Worker 99 条未确认投递的配置上限。语义队列在多个 Worker 之间采用单活消费，备用消费者不同时处理消息。两条隔离队列不计入工作订阅。[发布契约](release-contract.json)列出的 26 条必备队列包含 `project2.dead.semantic`，不含 `project2.dead.quarantine`。

问答分片数每增加 1，工作队列增加 7 条。按表中并发与预取值，每个 Worker 增加 7 个消费者和 7 条预取额度。调整分片时同步核对生产者、消费者、拓扑及发布和排空清单。

搜索并发控制任务登记，索引执行仍由本地调度器驱动。统计投影共用 checkpoint 写锁，资料提取可能展开大文件，因此两者保留单实例单消费者。Outbox 依次处理各路由，每路保持 20 条，限制单路积压对其他队列的影响。

这些值是容量规划起点。增加实例或并发前，按实例数重算堆、连接及预取总量，在代表性负载下检查进程常驻内存、GC、数据库连接等待、锁等待、各队列积压和端到端延迟。

## Jenkins 与发布输入

- 在 Jenkins 创建 Pipeline 任务，选择 Pipeline script from SCM。填写本环境的代码仓库、受保护分支和只读检出凭据，脚本路径填 `Jenkinsfile`。核对任务与脚本使用同一仓库和分支。下文以 `main` 为例。
- 配置 Linux 构建节点。将 Jenkins 工具名与流水线中的 JDK、Maven、Node 配置对齐。安装 Python 3.12+、Bash、GNU coreutils、Git、OpenSSH 及前端锁定的 pnpm。启用 Pipeline 和 SSH Agent 插件，预先验证并登记仓库与目标主机的公钥指纹。按需安装 Generic Webhook Trigger。
- Jenkins 检出构建开始时的 `main`，先运行部署工具的单测和 Shell 语法检查，再并行构建前后端、打包并自动部署。应用单测、IT 与 E2E 留在 GitHub CI。后端执行 `mvn -B -ntp --ignore-transitive-repositories -Dmaven.test.skip=true clean package`，忽略依赖 POM 引入的额外仓库，避免向 Flyway 声明的第三方仓库请求前缀元数据。前端执行冻结锁文件安装及生产构建。两端 SPA、应用和维护 JAR 绑定同一提交 SHA，工作区产物随构建结束清理。
- 打包脚本同时核对并放入 `scripts/deploy/release-contract.json`（MQ 协议版本、必要队列和回退前须排空的队列清单）；发布器用它与当前活动发布和数据库状态做发布／回退兼容预检。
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
5. 发布器生成的 `/etc/nginx/project2/active.conf` 包含：`project2_api` 上游的全部 API 实例（默认 `127.0.0.1:18180`、`18181`）、`project2_release_root` 指向当前发布目录、以及维护态开关 `project2_maintenance`。上游启用 keepalive，API 路由片段设置 `proxy_next_upstream` 以便单个 API 实例故障时切换。

课程关键词搜索（`/api/v1/public/courses` 和 `/api/v1/courses` 带 `keyword`）的应用排名期限最多 24 秒，浏览器等待 28 秒。建议入口和各级代理为请求预留至少 30 秒。沿实际访问路径验证长请求与同词并发，检查是否有更短的超时规则。

## 应用主机准备

1. 建立 `project2`、`project2-maintenance` 非登录服务账号和独立的 SSH 部署账号。在 `/opt/project2/java` 安装 JDK 27，或由 root 将该目录设为指向已安装 JDK 27 的符号链接。以 `project2` 和 `project2-maintenance` 分别执行 `/opt/project2/java/bin/java -version` 核对。另需 Python 3.12+、systemd、Nginx、curl、setpriv、pgrep 和 ss。首次建机额外建立同名独立组的非登录系统账号 `project2-probe`，不加入附加组，不授予 sudo 和两份配置的读取权。由 root 安装 `activate-release.py` 到 `/usr/local/sbin/project2-release`（0755），并把同目录的 `ReleasePreflight.java` 安装到 `/usr/local/sbin/ReleasePreflight.java`（root 所有、0644，发布预检时以 `project2-maintenance` 身份读取执行）；sudoers 只允许部署账号非交互运行固定入口，人工回退也使用同一固定入口。
2. 创建 root 管理的 `/srv/project2/{releases,slots}`、`/etc/nginx/project2`。`/srv/project2/incoming` 归 SSH 发布账号（如 `deploy`）所有，权限 0700；`releases/`、`slots/` 和发布锁由 root 管理。在 `/etc/project2` 安装应用配置 `application.env` 和维护配置 `maintenance.env`；应用配置只授权 `project2` 读取，维护配置只授权 `project2-maintenance` 读取。应用配置中补充 `API_INSTANCE_COUNT`、`WORKER_INSTANCE_COUNT`（默认 `2`、`2`），不要写入 `APP_ROLE`。`APP_ROLE` 与每进程 `APP_BACKEND_PORT` 由 systemd unit 注入。检查默认回环端口 `18180`、`18181`、`18182`、`18183`、`18280`、`18281`、`18380`（以及调大实例数时的其余端口）未被其他服务占用。
3. 将 `systemd/project2-api@.service`、`project2-worker@.service`、`project2-scheduler@.service` 安装到 `/etc/systemd/system/` 并执行 `systemctl daemon-reload`。不需要手工 enable：发布器在每个发布目录就绪后按当前实例数启用目标 unit，并禁用旧 unit。unit 的 `WorkingDirectory` 为 `/srv/project2/slots/<port>`，由发布器原子指向当前发布目录；每个 unit 只设置本角色的 `APP_ROLE` 和 `APP_BACKEND_PORT`，统一使用 `--env-file=/etc/project2/application.env` 和优雅停机。
4. 使用 Nginx 时，首次安装将 `nginx/bootstrap.conf` 分别复制到 `/etc/project2/maintenance-nginx.conf` 和 `/etc/nginx/project2/active.conf`。安装适用于本环境的来源限制、[维护页面](#源站维护页)、SPA 与 API 片段，运行 `nginx -t` 后再加载。此后由发布器原子更新 `active.conf`。
5. 启用 webhook 前，运维配置 MQ、ES、Redis、OSS 和 SMTP 等依赖（见[项目运行说明](../../docs/design/运行与部署说明.md)），在源站用已审阅的维护 JAR 手动建库：

   ```sh
   sudo -u project2-maintenance /opt/project2/java/bin/java -jar /path/to/maintenance.jar db init \
     --env-file=/etc/project2/maintenance.env --interactive
   ```

   Jenkins 的数据库步骤固定为 `db migrate`，且每次发布只执行一次。演示 seed 与正式管理员另由运维准备，凭据 manifest 只交给授权人员。

## 编排器与特权执行器

[ADR-09](../../docs/design/decisions/adr/ADR-09-发布编排与宿主权限分离.md) 将发布分成两个进程。Jenkins 只把同一提交的 `orchestrate.py` 放进应用包。固定入口 `project2-release` 由管理员安装，上传账户仍只能请求固定的三参数发布。主机自行计算目标角色、端口与切换模式。发布脚本、Java 预检源码、sudoers 和 Nginx 源站规则不随应用更新。

- 编排器以 `project2-probe` 运行，清空附加组，启用 no-new-privs，使用隔离 Python 和固定环境。它决定启动次序、等待策略和业务冒烟。只用标准输入输出的匿名管道传递协议版本、端口、模式、单步请求及确认。工作进程收不到发布锁和服务凭据。
- 固定入口持锁，校验包、迁移和队列，逐步检查请求顺序。只能启动指定角色与端口各一次。路径、命令、Nginx 内容由主机决定。主机独立核对 systemd、逐实例就绪、双站首页和匿名 API。越序、超时、提前退出或非零退出均阻止提交。人工回退禁用迁移。
- 维护 JAR 仍按 `project2-maintenance` 身份执行，应用按 `project2` 身份执行。仍需审核这两个权限范围内的代码。调整特权动作或管道协议需运维单独审核升级。旧包缺少编排器时拒绝切换。

### 已有单进程发布器的一次性升级

仅用于原 `7d632c20` 固定入口、旧发布已归档、未有成功激活记录的首次上线窗口。先暂停发布触发，确认两域名公网维护屏障仍生效。管理员在可信工作站审阅并打包 `install-host.py`、`activate-release.py`、`ReleasePreflight.java` 三个文件，独立记录压缩包 SHA-256。手动将压缩包放到目标机登录用户家目录。先复制到 root 私有目录，核对与工作站记录相同的摘要后再解包。若目标状态不匹配，先查明原因，保留所有现场文件。

```bash
# Run locally on the target host after verifying the package digest.
: "${EXPECTED_SHA256:?Set the digest from the trusted workstation}"
sudo /bin/bash -eu -c '
  D=$(mktemp -d /root/project2-host-install.XXXXXXXX)
  install -m 600 "$1" "$D/host.tar.gz"
  cd "$D"
  printf "%s  host.tar.gz\n" "$2" | sha256sum --check -
  tar --no-same-owner -xzf host.tar.gz
  /usr/bin/python3 -I -B install-host.py
' bash "$HOME/project2-host.tar.gz" "$EXPECTED_SHA256"
```

安装工具在同一把发布锁内核验已安装入口的摘要、已有 Java 助手、维护路由、服务、状态文件及备用端口。创建或核对独立账号，实际运行降权管道自检，备份旧入口后原子替换。安装本身不启动业务、不迁移数据、不更改 Nginx 或 sudoers。当前已完成初始化的环境跳过建库和 reset。确认安装成功后，才由负责人按授权推送包含编排器的提交。

## 源站维护页

[当前发布合同](release-contract.json)省略 `coexistenceVersion`。即使迁移和队列都没变，固定入口也选择 `Maintenance deployment`。这项选择随包生效，已有支持该合同的主机无需替换固定入口。保留双 API 实例与共享 Nginx。已激活的同一版本、同一配置仍可直接返回。

**首次启用页面时由运维更新源站。** 备份现有站点文件和同名片段，将 [project2-maintenance.conf](nginx/project2-maintenance.conf) 以 root:root、0644 安装到 `/etc/nginx/project2/project2-maintenance.conf`。对照[双站模板](nginx/project2-sites.conf.example)，在两个课笺 server 中将原行 `if ($project2_maintenance) { return 503; }` 替换为下行，保留前面的上游来源校验、现场白名单和其余配置。

```nginx
include /etc/nginx/project2/project2-maintenance.conf;
```

执行 `sudo nginx -t && sudo systemctl reload nginx`，检查双站仍服务当前版本。失败时恢复备份再检查和重载。不要改写运行中的 `active.conf` 或覆盖维护路由。应用包不安装 Nginx 文件。

- 维护时，源站直接返回含完整中文 HTML 的 HTTP 503，设置 `Cache-Control: no-store` 和 `Retry-After: 30`。页面不请求静态资源，无需前端或后端进程。30 秒是建议重试间隔，实际窗口取决于停机、迁移和启动耗时。进行中的上传、SSE 和 API 请求可能中断，更新后旧页面可能需要重新加载。
- 发布窗口用 **GET** 分别检查两个域名的首页和 API。在源站以目标 Host 和可信回环探针头访问，再通过外部 HTTPS 入口复核状态码、正文中的 `id="project2-maintenance"` 和缓存头。HEAD 按协议无正文。恢复后再次请求，确认新版页面可用、匿名 API 恢复正常鉴权，边缘没有保留维护页。
- 每次重载最多等待 10 秒，直到新进程接管、旧进程退出或进入关闭状态。无需等待其他站点的长连接关闭。仅历史包显式声明且满足共存条件时才可能执行双组预热及 300 秒连接排空。
- 若旧版发布曾留下 `/srv/project2/warm-pending`，发布和回退仍会被阻止。先核对 `active.conf`、`recovery.conf`、两组服务的就绪与连接、slots、后台进程和 `release-state.json`。确认恢复方向、旧连接排空和仅一组后台运行后再由管理员收尾，禁止直接删除标记。

## 发布预检、切换与冒烟

发布器入口 `/usr/local/sbin/project2-release <sha> <digest> <upload>` 在 `/srv/project2/release.lock` 上持有非阻塞独占锁，同一目标同时只允许一个发布或回退；检测到维护态残留 `recovery.conf` 时拒绝普通发布并保留恢复槽位。维护窗口内按以下顺序执行。

1. **预检（不改动线上流量）**：校验 `application.env` 的 `APP_ENV=prod`、实例数和 unit 模板，核对两个服务账号可执行 Java，验证上传包校验和、归档白名单和 revision。以 `project2-maintenance` 身份、借助候选维护 JAR 内的数据库和消息客户端库运行只读预检 `ReleasePreflight.java`：连接数据库验证初始化标记、Flyway 历史无失败、已应用迁移均包含在候选中；连接 RabbitMQ 发布／消费账号验证可用，并检查候选 `release-contract.json` 中必要队列存在。发布器还离线比较候选与当前活动发布的迁移链（已有迁移脚本和校验和不可删改，只能向前新增）及 MQ 协议版本，并用 `/srv/project2/release-state.json` 核对活动发布状态。任何预检失败都在进入维护态前退出，旧实例和旧路由保持服务。
2. **进入维护态**：有旧发布时先把切流前路由以 fsync 原子写入 `/srv/project2/recovery.conf`，再把 `active.conf` 切成 `maintenance-nginx.conf` 并 `nginx -t && reload`。随后停止并禁用旧端口与新端口并集上的 API、Worker、Scheduler unit，逐一确认 systemd `is-active` 为否，避免旧 Worker 或新旧 Scheduler 重叠。
3. **迁移与启动**：确认所有目标端口在回环可用后，使用维护账号和候选 `maintenance.jar` 执行 **一次** `db migrate`。随后原子更新目标端口的 `/srv/project2/slots/<port>` 链接到候选发布目录，依次启动全部 Worker、Scheduler、API 实例。
4. **健康检查**：逐个请求每个实例回环 `/readyz`，JSON `status` 必须为 `UP`；API、Worker、Scheduler 都检查，API 端口同时构成 Nginx 上游。
5. **切流与冒烟**：原子写入包含全部 API 上游的新 `active.conf` 并 reload，随后通过本机 Nginx（带目标 Host 与经验证的客户端地址头）冒烟：业务端和管理端根路径及深链（`/courses`、`/accounts`）返回各自 `index.html`；未登录业务端 API 返回 401，管理端 API 返回 401／403；若业务端构建含 `sw.js`，核对业务端 200 且管理端不提供该文件。仅对含本项目维护页标记或旧 Nginx 默认 503 标题的 503 响应按每次间隔 250 ms、每个路径最多 5 秒重试。自定义公网维护响应、错误页面和持续 503 仍失败。冒烟通过后启用目标 unit，写入 `previous.conf`、更新 `release-state.json`，最后删除 `recovery.conf`。
6. **失败处理**：健康检查、Nginx 加载或冒烟失败时保持或切回维护态，停止并禁用候选 unit，不自动启动旧实例或恢复公网路由；`recovery.conf` 与旧发布包保留，按下方回退或前向修复处理。硬中断后先人工核对 `slots/`、`active.conf` 与 `recovery.conf`，不要直接重跑普通发布。

## I02 发布前重建与恢复

1. 记录候选提交、当前活动发布、迁移版本及 Project2 专属资源的实际标识。数据库按库名和专用角色，RabbitMQ 按 vhost，Redis 按命名空间，ES 按索引前缀，OSS 按桶内项目专属前缀确认边界。共享实例、整桶及其他项目的资源继续独立管理。
2. 在隔离空库用候选维护 JAR 的 `db init` 应用完整 Flyway 链。迁移 SQL 随 JAR 一次执行和记录，后续 Jenkins 的 `db migrate` 使用同一链校验版本与校验和。记录成功条数及最高版本，并检查应用角色只拥有业务读写权限。I02 的发布路径是空环境重建。
3. 在非生产目标用候选维护 JAR 执行 `mq init` 和 `es init`，核对项目 vhost、队列、索引前缀和运行账号权限。在启用 #111 角色前，先完成 `mq provision`（或受控 `mq init`），确保新队列 `project2.task.runtime.recover`、`project2.task.statistics.material-open` 以及下表全部队列已存在；发布预检会逐个确认。配置独立 Redis 命名空间及 OSS 专属前缀；确认 Redis 为 `maxmemory-policy noeviction`，运行期不得驱逐或局部删除该命名空间。同组实例共享 `REDIS_NAMESPACE` 与 `EMBEDDING_QUOTA_GROUP`；Redis 重启、切换或键丢失后由应用共享隔离屏障等待一个完整计数窗及最长许可生命周期再恢复准入，禁止手工改键绕过。逐项复验真实 OSS 正式打开的 302、浏览器 GET 和撤下后的拒绝，以及审核经 Embedding、ES 到可检索。
4. 使用非生产 Jenkins Job 验证分支过滤、构建、迁移、预检、2+2+1 实例健康和槽位切换。记录已审核的候选提交、实际检出的提交、Jenkins 运行链接、实际活动发布及业务验收环境。停写并备份上一个发布的数据库、配置、发布包和应保留的对象，再由发布负责人切换。
5. 恢复演练使用隔离目标。先进入维护态，暂停写入和消费者，核对数据库备份、对象版本或备份、配置和发布包来自同一恢复点；失败激活的切流前路由保存在 `/srv/project2/recovery.conf`，维护态普通重试会被拒绝并保留该目标。恢复至独立数据库和 OSS 前缀，按恢复后的业务事实重建 ES 投影和缓存，核对 MQ 未完成任务后恢复投递。使用上一发布包验证健康、双端登录与候选相关业务，再切回路由。记录恢复点、操作结果和仍待处理的任务。涉及删除的操作须单独确认实际目标与授权。

## 迁移链重写后的首次发布

V1–V10 是历史重写起点，当前迁移链已延伸至 V13。只有切换到不兼容的重写基线时才按本节处理，兼容的追加迁移走常规发布。重写后首次激活使用独立的空库和全新的发布目录，先用候选维护包初始化数据库与运行状态，确认入口处于维护模式，且没有旧活动路由、恢复标记或发布状态。若沿用现有主机，先按维护流程停用旧实例并单独归档旧发布目录和对应数据，防止两条迁移链共享状态。仅更换数据库仍会触发活动发布迁移校验。首次激活成功前不能跨基线回退，确需恢复时应成套恢复原发布与对应数据。后续增量发布继续执行以下预检。

## MQ／DB 兼容预检与回退

- **数据库兼容**：候选发布只能在前一发布迁移链基础上向前新增，不能删除或修改已存在的 Flyway 脚本内容。部署预检读取候选维护 JAR 的嵌套迁移脚本和线上数据库 `flyway_schema_history`；回退要求数据库已应用迁移集合与目标旧发布完全一致，否则拒绝回退并转为前向修复。
- **MQ 兼容**：发布要求当前 RabbitMQ 发布／消费账号可连接目标 vhost、发布合同声明的队列全部存在，且候选与当前活动发布／状态的 `mqProtocolVersion` 一致；拓扑版本从数据库 `async_runtime_state` 读取并记录到 `release-state.json`。回退要求当前拓扑版本与目标发布记录一致。目标发布记录、协议或拓扑版本缺失时拒绝回退。回退时核对当前和目标版本的 `drainQueues` 并集。先暂停新增语义工作，核实当前恢复代次的语义事件和任务没有待投递的 Outbox 记录，确认消费者已完成在途处理。语义路由键与队列名不一一对应，不能仅凭队列深度判断待投递数。预检要求语义事件队列和四个任务分片全部排空。死信队列必须存在，允许保留失败记录供排查。不要为通过预检清除死信。
- **回退命令**：人工确认授权和维护窗口后，由授权操作员运行 `/usr/local/sbin/project2-release rollback`（回退来源优先 `recovery.conf`，否则 `previous.conf`）。命令持有同一发布锁，先做数据库版本、拓扑、MQ 协议、新队列在途工作预检；通过后进入维护态、停止并禁用当前及目标端口并集上的全部 unit、将目标 slots 指向目标发布、启动目标全部角色、逐一健康检查、切回目标路由并冒烟，再启用目标 unit、更新 `release-state.json` 并在成功后删除 `recovery.conf`。回退绝不执行 `db migrate`。预检失败时线上状态不变；执行中失败保持维护态并停止目标候选，需核验现场后重试或前向修复。
- **维护发布不自动回退**：维护发布失败时旧实例不会自动重启；数据库或 MQ 不兼容时按前向修复或同恢复点恢复处理，不切回旧程序。旧发布包和 `previous.conf` 始终保留供核对。

## 下一次 Demo 更新清单

仅用于已批准的演示环境重建。由发布负责人在维护窗口手动执行。先记录候选提交、当前活动发布、库版本、未完成任务和资源边界。停止写入并保持维护页，等待在途上传及签名过期，停止全部旧角色实例（API、Worker、Scheduler）和发布器。备份数据库、Demo 素材、配置和发布包，核实可恢复性。保留域名证书、签名密钥、账号、凭据、资源名称、其他部署的数据和备份。

1. 对照候选版本的 `backend/.env.prod.example` 和 `backend/.env.maintenance.example` 补齐必填项，包括 `API_INSTANCE_COUNT`、`WORKER_INSTANCE_COUNT`（默认 2、2；Scheduler 固定 1）。运行文件配置 `RUNTIME_RECOVERY_INTERVAL_MS` 和 `ELASTICSEARCH_INDEX_PREFIX`。恢复命令默认每 `30000` 毫秒触发，正常任务由消息唤醒，自动重试按到期时间调度。核对 `DASHSCOPE_BASE_URL`、`DASHSCOPE_API_KEY`、`DASHSCOPE_EMBEDDING_MODEL`、`EMBEDDING_DIMENSIONS`、`EMBEDDING_QUOTA_GROUP`、`EMBEDDING_REQUESTS_PER_MINUTE`、`EMBEDDING_INPUT_UNITS_PER_MINUTE`、`EMBEDDING_MAX_IN_FLIGHT` 和 `EMBEDDING_CALL_TIMEOUT_MS`。首次初始化账户预算时按新键名填写经确认的 `APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT`、`APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT` 和 `APP_LLM_QUOTA_PRICING_VERSION`；额度单位为 credit，Token 按 `APP_LLM_QUOTA_*_CREDITS_PER_MILLION_TOKENS` 的模型费率折算，按实际百炼地域和部署范围填写费率。两份配置的 ES 地址、索引前缀、运行账号和密码须对应现有部署，并填写 `ELASTICSEARCH_TIMEOUT_MS`。保留已有配置和凭据（签名密钥、数据库与 MQ 运行账号、Redis 命名空间）以及域名证书；本轮不复用旧业务数据。
2. 确认本次只重建已核对的 Project2 专属资源：数据库按库名与专用角色，RabbitMQ 按 vhost，Redis 按命名空间，ES 按索引前缀，OSS 按已确认的 Demo 前缀。I02 采用空环境重建，不做旧版兼容或原地升级；在隔离空库用候选维护 JAR 执行 `db init` 应用完整 Flyway 链，旧角色与所需权限不符时暂停，由管理员核实归属并重建专用角色。

   **统一 reset 会清数据。** 仅在全部目标均已明确获准丢弃时使用交互预演并逐项核对。它删除整个专属数据库（包括自建 schema 和迁移历史）、重建专属 vhost（含消息）、清除 Redis 命名空间和指定前缀的 ES 索引。两个 OSS 目标均限已确认的 Demo 专用前缀，选择 `--oss-mode=prefix`。整桶模式会删除桶内所有对象，Demo 不使用。任一边界不清立即停止。单项不兼容时只处理该项，重建数据库或索引后同步使旧排名失效。

   使用候选维护 JAR 和对应维护文件初始化并核对以下资源。

```bash
java -jar maintenance.jar mq init --env-file=/etc/project2/maintenance.env --interactive
java -jar maintenance.jar es init --env-file=/etc/project2/maintenance.env --interactive
```

3. 在 RabbitMQ Management 按候选 `mq init`／`mq provision` 核对项目专属 vhost、交换机、下表所列部分 quorum 队列、绑定与运行账号权限：发布账号只能写 `project2.task`（direct）、`project2.event`（topic）和 `project2.dead`（direct），消费账号只能读 `project2.(task|event|dead).*` 队列。首次发布语义功能前用候选维护工具预建下表的六条语义队列。缺少任一条时，预检会在停机和切流前拒绝发布。对资料提取／清理、头像清理、站内通知、恢复提示、资料访问投影与资格变化等链路，至少各做一次真实投递并核对结果。

下表用于查找典型路由。完整必需队列以候选 [release-contract.json](release-contract.json) 为准，含问答生成、截止、模型调用和统计事件等。当前 requiredQueues 共 26 条，drainQueues 共 15 条。逐名比对，隔离队列不计入必需数。

| 交换机 | 队列 | Routing key |
| --- | --- | --- |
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

4. 用 ES 运行账号确认仅部署前缀内具备 `create_index`、`index`、`read`、`maintenance`、`view_index_metadata`、`delete`、`delete_index`。教学演示按下节手动准备。启动后核对 OSS 对象与业务引用、课程搜索和资料下载。需重建的投影在启动后由当前候选重新索引并核验。
5. 由发布负责人手动触发候选 Jenkins 发布，确认预检、迁移校验、2+2+1 实例健康、Nginx 上游和双站冒烟通过。检查上表业务队列的消费者和积压，单独核查死信和隔离记录。用受控课程与资料走审核、自动投递、核验、上线、检索与退役，核对只移除退役范围。匿名与登录分别搜同一词并跳页，验证同版复用、同代更新后重搜、回填并返回第 1 页、过期后自动重建并继续翻页。失败时停止放量，保持维护态，按 [I02 发布前重建与恢复](#i02-发布前重建与恢复)使用同一恢复点恢复。

## 教学演示数据

由运维在应用停机窗口手动执行，Jenkins 只执行数据库迁移。如果 Jenkins 已启动候选，先保持维护页并暂停切流，停止连接目标库的所有角色实例、发布器和消费者，确认在途任务结束且无应用连接后，使用与候选提交一致的维护 JAR。先按上文完成专用空环境的 `db init`、`mq init` 和 `es init`。使用同一版本的维护 JAR 与后端。已有业务数据的环境禁止直接 seed。仅在明确授权重建时按上文恢复流程处理。

```sh
sudo -u project2-maintenance /opt/project2/java/bin/java -jar /path/to/maintenance.jar db seed \
  --env-file=/etc/project2/maintenance.env \
  --output-dir=/var/lib/project2-maintenance/demo
```

核对维护文件中的数据库、拓扑版本、资料桶和专属 OSS 前缀，确保与部署目标一致，并给维护账号提供可写的私有输出目录。命令离线运行，无需 API 地址或 Node。工具拒绝冲突的数据库地址、未开放或拓扑不符的运行状态、无效的桶和前缀，以及已有其他课程或资料的库。命令先在事务外上传演示原件和真实课程封面并同步准备提取结果，再在单笔 PostgreSQL 事务中写入账号、课程及其封面引用、资料、审核记录、冻结摘要和待执行索引任务；数据库写入失败整笔回滚，重跑按确定性对象键复用已上传文件并保留首次凭据。

seed 已完成主课与随附资料的联合送审和批准。若命令失败，保持停机并排查。成功后恢复同版候选的 API、Worker、Scheduler 实例，核对健康状态，等待 Worker 完成双方索引核验和联合发布。用学生账号搜索“城市热岛”并打开各节资料，切换教师和管理员查看事项与通知。验证通过后再恢复对外流量。按 [#76](https://github.com/iy88/se-course-project-2/issues/76) 记录目标环境实测，记录中不含凭据。

## 本地验证

本地使用临时发布目录、真实打包与子进程管道，服务、权限切换、网络和数据库使用替身。覆盖维护发布、双 API 预热、双向切换、拒绝越权、失败恢复和排空。

```sh
python3 -B -m unittest discover -s scripts/deploy/tests -v
```

装有 Nginx 和 pgrep 的本地环境可单独运行 `python3 -B scripts/deploy/tests/nginx_handover.py -v`。测试只启动临时回环监听器，验证同一 Nginx 上其他站点保持长连接时两站能进入 503 并恢复新版，检查 GET、POST 正文、HEAD 和缓存头。另保留旧版平滑切流的慢上传与 SSE 回归。发布前仍需在非生产目标单独核实 systemd、真实端口观测、两站资源和权限。
