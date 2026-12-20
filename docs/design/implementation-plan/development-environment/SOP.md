<!--
Version: 0.2.1
Version-Datetime: 2026-12-20T21:53:00+08:00
-->

# 开发环境初始化 SOP

适用于开发机的新 checkout，不用于生产，也不是跨任务联调或部署验收。先安装 JDK 27、Node.js（以 [`.node-version`](../../../../.node-version) 为准，目前为 26.15.1）和 pnpm 12.26.0。后端与双 SPA 用当前宿主机启动；服务装在哪一侧，以从**启动后端的同一个终端**能访问为准。

后端按进程环境 `APP_ROLE` 分为 `api`、`worker`、`scheduler` 三种运行角色（`APP_ENV` 独立）；以下角色启动、多实例端口与健康核对为 [#111 运行角色隔离](../09-运行角色隔离.md) 冻结目标，本地实测结果另行登记。

## 1. 选择依赖运行方式

| 依赖 | 推荐 | 可选 | 默认端口 |
| --- | --- | --- | --- |
| Elasticsearch 9.5.7 | Windows/macOS 本机原生安装，按需注册为服务 | Docker | 9200 HTTP；不向外开放 9300 |
| RabbitMQ 4.4.1 | Windows/macOS 本机系统级安装，启用 Management | Docker | 5672 AMQP、15672 管理 |
| PostgreSQL 18 + pgvector | macOS 可原生；Windows 可放在 WSL Ubuntu | Docker | 5432；多实例时查实际端口 |
| Redis 8 | macOS 可原生；Windows 可放在 WSL Ubuntu | Docker | 6379 |

允许混用，不要求所有人同一种方式。同一端口只留一个实例。Docker Desktop 在 Windows/macOS 额外使用 Linux 虚拟机及端口转发，会占用额外内存和 CPU；跨宿主文件系统的 bind mount、镜像拉取和冷启动尤其可能拖慢联调。用命名卷保存服务数据，不将 PG/ES 数据目录放在 Windows 共享盘或 macOS 宿主 bind mount 上；性能结果需记录运行方式和资源配额，不把容器开发机的结果当成生产上限。

## 2. 启动并核对服务

### Elasticsearch（推荐原生）

1. 从 [Elastic Windows ZIP](https://www.elastic.co/docs/deploy-manage/deploy/self-managed/install-elasticsearch-with-zip-on-windows) 或 [macOS 归档说明](https://www.elastic.co/docs/deploy-manage/deploy/self-managed/install-elasticsearch-from-archive-on-linux-macos) 下载匹配架构的 9.5.7；使用归档自带 JDK。按 [SK-07 配置](../08-SK-07检索适配器配置与验收.md) 设置单节点、仅回环地址、账号认证；开发同机可用 HTTP，不开放给局域网。
2. **检查 JVM 堆大小。** 开发机先用 **2 GiB**，避免自动分配占掉大量 RAM。在 ES 安装目录的 `config/jvm.options.d/heap.options` 写入以下两行并重启。不要修改发行包自带的 `jvm.options`。

   ```text
   -Xms2g
   -Xmx2g
   ```

   Windows 若已用 `elasticsearch-service.bat install` 注册为服务，按 [Elastic JVM 说明](https://www.elastic.co/docs/reference/elasticsearch/jvm-settings) 在管理员权限的 `elasticsearch-service.bat manager` → Java 页将 Initial/Maximum memory pool 均设为 `2048` MB，再重启服务。不要同时启动前台和服务实例。2 GiB 是 Java 堆，不是总进程内存上限；仍给操作系统、文件缓存和其他服务留空间。
3. 先前台启动确认能连，再选择 Windows 服务或 macOS 用户 LaunchAgent；Mac 归档不会自动注册。首次设置管理员密码，Windows 用 `.\bin\elasticsearch-reset-password.bat -u elastic`，macOS 用 `./bin/elasticsearch-reset-password -u elastic`。用 `curl -u elastic http://127.0.0.1:9200/` 核对版本和认证（Windows 用 `curl.exe`，由终端提示输入密码）；用 `/_nodes/jvm?filter_path=nodes.*.jvm.mem.heap_max_in_bytes` 复核堆上限是 `2147483648`。管理员不作为后端运行账号。

### RabbitMQ（推荐本机系统级）

1. Windows 按 [官方安装指南](https://www.rabbitmq.com/docs/install-windows) 先装 [兼容的 64 位 Erlang/OTP](https://www.rabbitmq.com/docs/which-erlang)，再装 RabbitMQ 4.4.1；启用 Windows 服务。若报 `ERLANG_HOME`，检查它指向包含 `bin\erl.exe` 的根目录。macOS 可用 [Homebrew 方式](https://www.rabbitmq.com/docs/install-homebrew)，先核对实际安装版本足以复现本项目；需要严格对齐 4.4.1 时使用匹配版本的发行包或容器，不盲目升级。
2. 使用 `rabbitmq-plugins enable rabbitmq_management`（Windows 加 `.bat`）。若显示离线变更，重启 RabbitMQ；Windows 用管理员 PowerShell 重启。仅本机使用时，将 [AMQP listener](https://www.rabbitmq.com/docs/networking) 和 [管理监听](https://www.rabbitmq.com/docs/management) 限制在回环，例如 `listeners.tcp.1 = 127.0.0.1:5672`、`management.tcp.ip = 127.0.0.1`。
3. 验证 AMQP、`http://127.0.0.1:15672/` 管理页及维护账号可用。只有 AMQP 通不代表管理插件已启动。维护管理员和应用发布／消费账号分开；由 `mq init` 创建项目 vhost、运行账号和拓扑，不手工创建生产或默认 vhost 上的业务队列。

### PostgreSQL 与 Redis（Windows 可用 WSL）

- PostgreSQL 18：Ubuntu WSL 可用 [PGDG 官方源](https://www.postgresql.org/download/linux/ubuntu/)，安装 `postgresql-18` 和 `postgresql-18-pgvector`。已有旧主版本时，安装新版不会搬数据；先用 `pg_lsclusters` 确认预期实例、状态和端口。首次 Project2 专用库由 `db init` 建库、启用 `vector` 并运行 Flyway，不用先手工建空库。切换到顺序编号的 Flyway 基线时，不保留旧专用开发库；停应用后删除该库，沿用原 `DATABASE_URL` 执行 `db init`，接着执行 `db seed`，作为本地真实测试的共同起点。不要手改 Flyway 历史或使用统一 `reset`。此步骤仅适用于可丢弃的本机专用开发库，不用于生产或共享库。
- Redis 8：按 [Redis 官方安装说明](https://redis.io/docs/latest/operate/oss_and_stack/install/install-redis/) 启动选定实例，配置 `maxmemory-policy noeviction`，不得运行期驱逐或局部删除配额命名空间。用 `redis-cli ping` 验证 `PONG`；给当前 checkout 设独立 `REDIS_NAMESPACE`，不使用 `FLUSHALL`。Redis 重启或键丢失后，Embedding 准入按[I02 契约](../iteration-02/runtime-dependencies-contract.md#embedding-供应商准入)共享隔离屏障自动等待一个完整计数窗及最长许可生命周期，不要手工改键绕过。
- 后端若跑在 Windows，用 `Test-NetConnection 127.0.0.1 -Port 5432` 和 `-Port 6379` 从 PowerShell 验证，使用真实端口；再验证登录与服务版本，防止连到另一个实例。WSL 关闭，里面的实例也会停；自动启动取决于服务配置及 WSL 生命周期。见 [WSL 网络](https://learn.microsoft.com/windows/wsl/networking) 和 [systemd](https://learn.microsoft.com/windows/wsl/systemd)。不为排障开放到公网。

### Docker 替代（可任选一项或全部）

可按 [CI 的服务镜像与配置](../../../../.github/workflows/ci.yml) 配自己的开发 Compose：`pgvector/pgvector:pg18`、`redis:8`、`rabbitmq:4.4.1-management`、`docker.elastic.co/elasticsearch/elasticsearch:9.5.7`。底层数据分别用独立命名卷；PG 18 镜像按 [官方约定](https://github.com/docker-library/docs/blob/master/postgres/README.md#pgdata) 挂 `/var/lib/postgresql`。只发布宿主必需端口到 `127.0.0.1`，不复制 CI 的固定测试密码；用本机不入库的配置为 PG/Rabbit/ES 注入各自管理员凭据。RabbitMQ 容器使用自建管理员，不依赖 `guest` 跨容器登录。ES 容器用对等的单节点与本机认证设置，可用 `ES_JAVA_OPTS=-Xms2g -Xmx2g` 设开发堆，容器内存限制应明显高于堆。修改映射端口后同步 `.env.dev`。停止容器不必删除数据卷，不把 `down -v` 当普通停止步骤。

## 3. 受控初始化

1. 从仓库根目录复制 [样例](../../../../backend/.env.dev.example) 到 `backend/.env.dev`，保留 `APP_ENV=dev`。填实际 PG、Redis、RabbitMQ AMQP／Management、ES 回环地址和端口，以及专用数据库、Redis 命名空间、RabbitMQ vhost、ES 索引前缀和运行账号。启动每个后端进程前由进程环境显式提供 `APP_ROLE`（严格 `api`、`worker` 或 `scheduler`，无默认值，不得依赖文件回退）；其余角色相关配置按最终样例填写：`API_INSTANCE_COUNT`、`WORKER_INSTANCE_COUNT` 默认各 2，Scheduler 固定 1；`APP_BACKEND_PORT` 为每进程端口；`OUTBOX_RECOVERY_INTERVAL_MS=0` 关闭 Outbox 周期兜底。角色装配统一使用 `@ConditionalOnProperty(name="APP_ROLE",havingValue="api")` 等条件，缺失或非法 `APP_ROLE` 使启动失败。管理员密码从终端输入，不填入运行配置；秘密不提交 Git，注意进程环境可能覆盖文件。OSS、SMTP 和模型仅在需要时按 [外部服务配置](../07-SK-04外部服务配置与验收.md) 填非生产资源。
2. 运行 `./backend/mvnw -f backend/pom.xml clean verify`（PowerShell 用 `.\backend\mvnw.cmd`），以及 `pnpm --dir frontend install --frozen-lockfile`。从仓库根运行下列命令，在终端分别输入管理员用户名和密码。密码无回显。也可用 `--admin-user <login>` 预先指定用户名。

   ```text
   java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar db init --env-file=backend/.env.dev --interactive
   java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar mq init --env-file=backend/.env.dev --interactive
   java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar es init --env-file=backend/.env.dev --interactive
   ```

   `db init` 会同时初始化异步运行状态；已有完成标记时直接跳过，包括内部 Flyway。需要升级已有库时用 `db migrate`，不靠重跑 `init`。拓扑由维护入口在启动角色前预建，包含新增 `project2.task.runtime.recover`、`project2.task.statistics.material-open` 与 `project2.event.qa.question-accepted.statistics.0` 等全部拓扑队列；先完成 provision 和迁移再启动新角色，Maintenance 与 seed 独立，审核提交不等待向量。准备本地真实测试时，初始化依赖后执行 `db seed --env-file=backend/.env.dev`；教学生产环境由运维手动用同一入口准备演示数据，Jenkins 不执行。账号为 `student@example.test`、`admin@example.test`，各自的随机密码只写到命令返回路径指向的私有 manifest。正式管理员命令见 [README](../../../../README.md#本地-postgresqlredis-和示例数据)。开发环境初始化无需执行统一 `reset`，不要指向正式生产库。

## 4. 最小验收

真实登录用本次 seed 的私有 manifest，不用假 API 响应代替。账号与会话端点完成后，任选一端跑通登录 → 刷新恢复身份 → 退出 → 再访问受保护入口被拒。若选择管理端，用演示管理员账号；换端调试前清除本地 Cookie 或使用独立浏览器会话。两端的假 API 浏览器测试仍各自执行。

- 用 [README 的开发启动方式](../../../../README.md#本地开发)：macOS 执行 `./scripts/daemon.sh start --env-file=backend/.env.dev`，Windows 执行 `.\scripts\daemon.ps1 start --env-file=backend/.env.dev`。同一 JAR 按角色启动：API 与 Worker 默认各 2 实例，Scheduler 固定 1；每个进程由启动器在进程环境提供 `APP_ROLE` 和独立 `APP_BACKEND_PORT`。手工单独启动某角色时显式传 `APP_ROLE=api|worker|scheduler`；缺失或非法角色应启动失败，不得依赖文件默认角色，也不得同时启动两个 Scheduler。
- 核对 API 的 `http://127.0.0.1:<APP_BACKEND_PORT>/actuator/health` 为 UP（样例端口 8080），双端 `3000`／`3001` 能访问；仅 API 暴露 `/api/v1/` 业务入口，Worker、Scheduler 只在各自回环 `APP_BACKEND_PORT` 开放健康检查。开发启动器按 `/readyz` 判定就绪。各 JVM 的 `/readyz` 检查生命周期、PG 运行门和 Redis。Worker 还要求全部必需队列已订阅，Scheduler 要求持有独占锁、LISTEN 已连接且 RabbitMQ 发布通道可用。未就绪返回 HTTP 503。健康接口通过不能代替 RabbitMQ、ES 的独立验证。
- 角色隔离最小核对：无角色、错角色、重复 Scheduler 均拒绝启动或停机；停旧启新不得 Scheduler 重叠；停止 Worker 时停领后等待 ACK、未完成交 broker 重投；在隔离环境核对运行门和依赖故障下的就绪状态。实际部署及回退演练归 [I03-05](../iteration-03/05-release.md#生产发布与发布后验证)。
- 在实际启动后端的环境记录测试提交、各依赖版本、地址与端口、原生／WSL／容器方式及 ES 堆，不记密码。退出用对应脚本 `stop`，保留依赖数据；隔离集成测试用自己的测试库、前缀、vhost 或测试节点，不直接指向当前日常开发数据。

实测范围见[阶段验收记录](../03-阶段准入与验收安排.md)。
