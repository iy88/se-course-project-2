# Project2 Jenkins 发布

关联 [#57 第二阶段](https://github.com/iy88/se-course-project-2/issues/57)。沿用 [Project1 legacy 的发布方式](https://github.com/iy88/se-course-project-1/blob/legacy/本次生产部署说明.md)：GitHub 用于日常开发和 CI；发布负责人手工把待发布的 main 推到内网 Gitea，再由 Jenkins 从 Gitea 构建并经 SSH 发布到 `ubuntu-pve`。

```text
开发：GitHub → 负责人手工 push Gitea main → Jenkins Linux → SSH → ubuntu-pve
访问：浏览器 HTTPS → ESA → ECS Nginx（HTTP）→ 本机 FRPS :6363 → ubuntu-pve Nginx :80
                                                          ├ 业务端 kejian.iy88.site
                                                          ├ 管理端 admin.kejian.iy88.site
                                                          └ API 上游 127.0.0.1:18180 / 18181（轮换槽位）
```

## Jenkins 与发布输入

- 由负责人核对要发布的提交，然后在本地执行 `git push gitea main`。在 Jenkins 配置 Pipeline script from SCM：Gitea SSH 仓库 `git@192.168.3.223:iy88/se-course-project-2.git`，分支 `*/main`，脚本 `Jenkinsfile`，凭据 `project2-gitea-readonly`。Jenkinsfile 使用相同的内网地址；Job 不需要另设环境变量。GitHub Actions 独立跑开发检查；Jenkins 不读 GitHub、不查 Actions 状态。
- 使用 Jenkins 当前可用的 Linux 节点，不要求专用标签。复用 Project1 已注册的 Jenkins Tools：`jdk-27`、`maven-3.10.1`、`node-latest`。Agent 须有 Git、SSH 和 `frontend/package.json` 指定版本的 pnpm；Node 与 `.node-version` 一致。启用 Pipeline、SSH Agent、Generic Webhook Trigger 插件，预先登记 Gitea 与 `ubuntu-pve` 的 SSH 主机密钥。
- Jenkins 检出任务开始时的 Gitea `main`，前后端并行构建、打包并自动部署；不执行单测、IT 或 E2E。后端执行 Jenkins Tools 提供的 `mvn -Dmaven.test.skip=true clean package`，前端执行冻结锁文件安装及生产构建。两端 SPA、应用和维护 JAR 绑定同一个 Gitea SHA，工作区产物随构建结束清理。
- Jenkins 记录实际检出的 SHA，并用 Jenkinsfile 指定的 `deploy@192.168.3.221`（`ubuntu-pve`）和 Jenkins 凭据 `project2-deploy-ssh` 上传同一 SHA 的发布包。任务与目标机分别串行；多次推送时以每次任务实际检出的 `main` 为准。首次初始化完成后，Job 的 **Build Now** 也走同一条发布路径。

### 配置部署触发

按 [Project1 main 发布配置](https://github.com/iy88/se-course-project-1/blob/main/bits/v2首发与发布配置.md#jenkins) 把触发器设在 Jenkins Job 界面，首次读取 Jenkinsfile 之前即可保存。

| 位置 | 配置 |
| --- | --- |
| Jenkins → Build Triggers | 启用 **Generic Webhook Trigger**。Post content parameter：变量 `webhook_ref`，JSONPath `$.ref`；Optional filter Text 填 `$webhook_ref`，Expression 填 `^refs/heads/main$`。 |
| Jenkins → Token | 使用 Project2 独立的高熵 token 或对应的 Secret Text 凭据；关闭请求正文与变量输出。限制 webhook 入口只对 Gitea 可达。 |
| Gitea → Webhooks | 类型 **Gitea**，URL 为 Jenkins 基地址加 `/generic-webhook-trigger/invoke`，JSON、仅 **Push Events**、Branch Filter 填 `main`。Authorization Header 填 `Bearer <Project2 token>`，不把 token 放到 URL。 |

完成下方的首次环境准备和手动 `db init` 后再启用 webhook。保护 Gitea `main`，仅发布负责人可推送；推送即发布，不再逐次填写 SHA 或在目标机审批。验收时用非生产 Job 和独立 token，先核对非 main 推送不触发，再确认 main 推送只触发本项目。

## ESA、ECS 和 FRP

1. ESA 为两个域名终止 TLS，通过 HTTP 回源现有 ECS 公网地址，保留公开域名作为回源 Host，API 请求绕过缓存。启用 [ESA 托管真实 IP 请求头](https://www.alibabacloud.com/help/en/edge-security-acceleration/esa/user-guide/managed-conversion) `ali-real-client-ip`，以及[覆盖入站同名头的静态规则](https://www.alibabacloud.com/help/zh/edge-security-acceleration/esa/user-guide/modifying-inbound-request-header)：仅匹配课笺两个域名，添加 `X-Project2-Origin-Verify`，值用 `openssl rand -hex 32` 独立生成。
2. ECS 公网 Nginx 安装 [ECS 站点模板](nginx/project2-ecs.conf.example)，在课笺虚拟主机引用的 `/etc/nginx/project2/esa-origin-verify.conf` 中用 `if ($http_x_project2_origin_verify != "<同一个密钥>") { return 403; }` 校验。文件归 root、权限 0600，密钥不提交、不写访问日志或响应。校验成功后才将 ESA 的 `ali-real-client-ip` 写入 `X-Project2-Client-IP`，并剥掉回源密钥、原 ESA 头和外部转发头。采用该规则不需要 ESA 回源 IP 列表；同机其他虚拟主机保持现状。静态密钥认证不加密明文回源传输。
3. FRP 只透传 TCP 字节流。FRPS 转发业务端口须隔离为 ECS 本机可访问（绑定回环，或用防火墙达到同样效果）；复用 Project1 v2 的 FRPC 路由到 `ubuntu-pve` Nginx 的 `80`，无需新建隧道。课笺只新增两个虚拟主机，沿用已有默认站点。
4. [Ubuntu 站点模板](nginx/project2-sites.conf.example)复用已有 HTTP 80 监听，按 Host 提供两套静态资源并代理至 `project2_api` 上游。课笺虚拟主机只信任 FRPC 最后一跳提供的内部 IP 头；同机用回环，跨主机只加实际 FRPC 的单个地址（当前为 `192.168.3.125/32`），其余来源拒绝。随后再覆盖发往 Spring 的 XFF 与 `X-Real-IP`，并按两个公开 HTTPS 站点设置转发 Host、scheme、port。Spring 只处理同机 Nginx 的转发头，`Secure` Cookie 和 origin 校验仍使用公网 HTTPS。Project1 v2 现场 ECS 配置使用 `ali-real-client-ip` 并保留 Host；课笺也用该 ESA 头，先验证回源密钥，再由 Ubuntu 重建 XFF。

课程关键词搜索（`/api/v1/public/courses` 和 `/api/v1/courses` 带 `keyword`）的应用排名期限最多 24 秒，浏览器等待 28 秒。ESA 对这两条路径的关键词请求保留至少 30 秒的回源 HTTP 请求超时，Nginx 两跳模板的 300 秒读超时已覆盖该期限。发布时核对 ESA 是否有更短的匹配规则，并用实际回源链路验证超过 10 秒的同词并发。[ESA 回源规则](https://help.aliyun.com/zh/edge-security-acceleration/esa/user-guide/back-to-source-rule-overview/) · [ESA 回源超时说明](https://help.aliyun.com/zh/edge-security-acceleration/esa/support/http-status-code-description)

## ubuntu-pve 发布准备

1. 建立 `project2`、`project2-maintenance` 非登录服务账号和独立的 SSH 部署账号。在 `/opt/project2/java` 安装 JDK 27，或由 root 将该目录设为指向已安装 JDK 27 的符号链接。`ubuntu-pve` 可复用可读的 `/opt/project1-v2/java`，不改全局 Java。以 `project2` 和 `project2-maintenance` 分别执行 `/opt/project2/java/bin/java -version` 核对。另需 Python 3.12+、systemd Nginx、curl。由 root 安装 `activate-release.py` 到 `/usr/local/sbin/project2-release`（0755）；sudoers 只允许部署账号非交互运行这一固定入口。应用和数据库维护分别使用非 root 身份。
2. 创建 root 管理的 `/srv/project2/{releases,slots,bootstrap}`、`/etc/nginx/project2`。沿用 Project1 的 `incoming/` 命名：`/srv/project2/incoming` 归 SSH 发布账号（如 `deploy`）所有，权限 0700；`releases/` 和 `slots/` 仍由 root 管理。在 `/etc/project2` 安装应用配置 `application.env` 和维护配置 `maintenance.env`；后两个只授权对应服务账号读取。应用里的激活 origin 按角色使用 `https://kejian.iy88.site`（教师）和 `https://admin.kejian.iy88.site`（管理员）。安装 unit 并执行 `systemctl daemon-reload`。检查回环端口 `18180` 和 `18181` 未被其他服务占用；Project1 v2 保留 `18081` 和 `18082`。
3. 配置两台 Nginx 并运行 `nginx -t`。在 Ubuntu 将 `bootstrap.conf` 分别装到 `/etc/project2/maintenance-nginx.conf` 和 `/etc/nginx/project2/active.conf`（仅首次），再安装 FRP 源站、SPA 与 API 片段。
4. 启用 webhook 前，运维配置 MQ、ES、Redis、OSS 和 SMTP 等依赖（见[项目运行说明](../../docs/design/运行与部署说明.md)），在源站用已审阅的维护 JAR 手动建库：

   ```sh
   sudo -u project2-maintenance /opt/project2/java/bin/java -jar /path/to/maintenance.jar db init \
     --env-file=/etc/project2/maintenance.env --interactive
   ```

   Jenkins 的数据库步骤固定为 `db migrate`。演示 seed 与正式管理员另由运维准备，凭据 manifest 只交给授权人员。

## I02 发布前重建与恢复

1. 记录候选提交、当前槽位、迁移版本及 Project2 专属资源的实际标识。数据库按库名和专用角色，RabbitMQ 按 vhost，Redis 按命名空间，ES 按索引前缀，OSS 按桶内项目专属前缀确认边界。共享实例、整桶及其他项目的资源继续独立管理。
2. 在隔离空库用候选维护 JAR 的 `db init` 应用完整 Flyway 链。迁移 SQL 随 JAR 一次执行和记录，后续 Jenkins 的 `db migrate` 使用同一链校验版本与校验和。记录成功条数及最高版本，并检查应用角色只拥有业务读写权限。I02 的发布路径是空环境重建。
3. 在非生产目标用候选维护 JAR 执行 `mq init` 和 `es init`，核对项目 vhost、队列、索引前缀和运行账号权限。配置独立 Redis 命名空间及 OSS 专属前缀；确认 Redis 为 `maxmemory-policy noeviction`，运行期不得驱逐或局部删除该命名空间。同组实例共享 `REDIS_NAMESPACE` 与 `EMBEDDING_QUOTA_GROUP`；Redis 重启、切换或键丢失后由应用共享隔离屏障等待一个完整计数窗及最长许可生命周期再恢复准入，禁止手工改键绕过。逐项复验真实 OSS 正式打开的 302、浏览器 GET 和撤下后的拒绝，以及审核经 Embedding、ES 到可检索。
4. 使用非生产 Jenkins Job 验证分支过滤、构建、迁移和槽位健康。记录 GitHub 候选提交、Gitea 提交、Jenkins 运行链接、实际槽位及业务验收环境。停写并备份上一个发布的数据库、配置、发布包和应保留的对象，再由发布负责人切换。
5. 恢复演练使用隔离目标。先进入维护态，暂停写入和消费者，核对数据库备份、对象版本或备份、配置和发布包来自同一恢复点；失败激活的切流前路由保存在 `/srv/project2/recovery.conf`，维护态普通重试会被拒绝并保留该槽。恢复至独立数据库和 OSS 前缀，按恢复后的业务事实重建 ES 投影和缓存，核对 MQ 未完成任务后恢复投递。使用上一发布包验证健康、双端登录与候选相关业务，再切回路由。记录恢复点、操作结果和仍待处理的任务。涉及删除的操作须单独确认实际目标与授权。

## 下一次 Demo 更新清单

由 #77 发布负责人在维护窗口手动执行。先记录候选提交、当前槽位、库版本、未完成任务和资源边界。停止写入并保持维护页，等待在途上传及签名过期，停止旧服务、发布器与消费者。备份数据库、Demo 素材、配置和发布包，核实可恢复性。保留域名证书、签名密钥、账号、凭据、资源名称、其他部署的数据和备份。

1. 对照候选版本的 `backend/.env.prod.example` 和 `backend/.env.maintenance.example` 补齐必填项。运行文件新增 `SEARCH_INDEX_SCAN_INTERVAL_MS` 和 `ELASTICSEARCH_INDEX_PREFIX`。将索引兜底扫描间隔设为 `60000` 毫秒，正常任务由消息唤醒，自动重试按到期时间调度。核对 `DASHSCOPE_BASE_URL`、`DASHSCOPE_API_KEY`、`DASHSCOPE_EMBEDDING_MODEL`、`EMBEDDING_DIMENSIONS`、`EMBEDDING_QUOTA_GROUP`、`EMBEDDING_REQUESTS_PER_MINUTE`、`EMBEDDING_INPUT_UNITS_PER_MINUTE`、`EMBEDDING_MAX_IN_FLIGHT` 和 `EMBEDDING_CALL_TIMEOUT_MS`。首次初始化账户预算时按新键名填写经确认的 `APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT`、`APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT` 和 `APP_LLM_QUOTA_PRICING_VERSION`；额度单位为 credit，Token 按 `APP_LLM_QUOTA_*_CREDITS_PER_MILLION_TOKENS` 的模型费率折算，按实际百炼地域和部署范围填写费率。两份配置的 ES 地址、索引前缀、运行账号和密码须对应现有部署，并填写 `ELASTICSEARCH_TIMEOUT_MS`。保留已有配置和凭据（签名密钥、数据库与 MQ 运行账号、Redis 命名空间）以及域名证书；本轮不复用旧业务数据。
2. 确认本次只重建已核对的 Project2 专属资源：数据库按库名与专用角色，RabbitMQ 按 vhost，Redis 按命名空间，ES 按索引前缀，OSS 按已确认的 Demo 前缀。I02 采用空环境重建，不做旧版兼容或原地升级；在隔离空库用候选维护 JAR 执行 `db init` 应用完整 Flyway 链，旧角色与所需权限不符时暂停，由管理员核实归属并重建专用角色。

   **统一 reset 会清数据。** 仅在全部目标均已明确获准丢弃时使用交互预演并逐项核对。它删除整个专属数据库（包括自建 schema 和迁移历史）、重建专属 vhost（含消息）、清除 Redis 命名空间和指定前缀的 ES 索引。两个 OSS 目标均限已确认的 Demo 专用前缀，选择 `--oss-mode=prefix`。整桶模式会删除桶内所有对象，Demo 不使用。任一边界不清立即停止。单项不兼容时只处理该项，重建数据库或索引后同步使旧排名失效。

   使用候选维护 JAR 和对应维护文件初始化并核对以下资源。

```bash
java -jar maintenance.jar mq init --env-file=/etc/project2/maintenance.env --interactive
java -jar maintenance.jar es init --env-file=/etc/project2/maintenance.env --interactive
```

3. 在 RabbitMQ Management 按候选 `mq init` 核对项目专属 vhost、交换机、下表 quorum 队列、绑定与运行账号权限：发布账号只能写 `project2.task`（direct）和 `project2.event`（topic），消费账号只能读 `project2.(task|event|dead).*` 队列。逐项确认消费者在线且无积压；对资料提取／清理、头像清理、站内通知与资格变化等本轮新增或变更链路，至少各做一次真实投递并核对结果。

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
| `project2.event` | `project2.event.identity.changed.course.0` | `identity.changed.course.0` |
| `project2.event` | `project2.event.identity.changed.feedback.0` | `identity.changed.feedback.0` |
| — | `project2.dead.quarantine` | 隔离队列（`mq init` 创建，无绑定） |

4. 用 ES 运行账号确认仅部署前缀内具备 `create_index`、`index`、`read`、`maintenance`、`view_index_metadata`、`delete`、`delete_index`。教学演示按下节手动准备。启动后核对 OSS 对象与业务引用、课程搜索和资料下载。需重建的投影在启动后由当前候选重新索引并核验。
5. 由发布负责人手动触发候选 Jenkins 发布，确认迁移校验、新槽位健康和双站可用。检查上表全部队列的消费者和积压。用受控课程与资料走审核、自动投递、核验、上线、检索与退役，核对只移除退役范围。匿名与登录分别搜同一词并跳页，验证同版复用、同代更新后重搜、回填并返回第 1 页、过期后自动重建并继续翻页。失败时停止放量，保持维护态，按 [I02 发布前重建与恢复](#i02-发布前重建与恢复)使用同一恢复点恢复。

## 切换与回退

推送前由发布负责人确认维护窗口、可用备份与恢复点。I02 只使用空环境重建后的数据库，不做旧版兼容或原地升级；Jenkins 的 `db migrate` 仅校验由 `db init` 建立的完整迁移链。发布脚本先确认两个服务账号都能运行 Java 且候选端口空闲，再让源站进入维护态，旧进程退出，使用维护账号运行 `db migrate`，再启动新槽位。**应用发布只检查新槽位的 `/actuator/health` 是否为 `UP`**，通过后 Nginx 一并切换双站目录和 API 上游。

进入维护态前将切流前路由写入并 fsync 落盘到 `/srv/project2/recovery.conf`，成功切流后清理；首次空机部署没有旧槽，不生成该标记。未做真实主机掉电演练；掉电后先人工核对 `/srv/project2/slots`、`/etc/nginx/project2/active.conf` 与 `recovery.conf`，不要直接重跑发布。候选健康或 Nginx 加载失败时保持维护态，不自动启动旧槽或恢复公网路由。维护态下再次触发普通发布会被拒绝并保留恢复槽，需按恢复步骤还原匹配的数据与发布包、核验健康并恢复路由（恢复切回后删除 `recovery.conf`，下一次成功发布也会自动清理）后再发布。Flyway 不倒退。成功后，仅启用新槽位开机启动，保留旧包和 `/srv/project2/previous.conf` 供运维参考。硬中断后先核对 Nginx 指向、两个 unit 与迁移记录。

上线前的独立运维验证：在非生产 Jenkins 证实 webhook 分支过滤、首次手动初始化、`db migrate` 校验和恢复流程；在实际 ESA 链路用两个公网来源核对真实 IP 及账户限流，确认客户端自填头不会改变计数来源。这些验证不属于 Jenkins 发布步骤。

## 教学演示数据

由运维在应用停机窗口手动执行，Jenkins 只执行数据库迁移。如果 Jenkins 已启动候选，先保持维护页并暂停切流，停止连接目标库的所有槽位应用、发布器和消费者，确认在途任务结束且无应用连接后，使用与候选提交一致的维护 JAR。先按上文完成专用空环境的 `db init`、`mq init` 和 `es init`。使用同一版本的维护 JAR 与后端。已有旧基线的数据库按 I02 重建流程处理。

```sh
sudo -u project2-maintenance /opt/project2/java/bin/java -jar /path/to/maintenance.jar db seed \
  --env-file=/etc/project2/maintenance.env \
  --output-dir=/var/lib/project2-maintenance/demo
```

核对维护文件中的数据库、拓扑版本、资料桶和专属 OSS 前缀，确保与部署目标一致，并给维护账号提供可写的私有输出目录。命令离线运行，无需 API 地址或 Node。工具拒绝冲突的数据库地址、未开放或拓扑不符的运行状态、无效的桶和前缀，以及已有其他课程或资料的库。命令先在事务外上传演示原件和真实课程封面并同步准备提取结果，再在单笔 PostgreSQL 事务中写入账号、课程及其封面引用、资料、审核记录、冻结摘要和待执行索引任务；数据库写入失败整笔回滚，重跑按确定性对象键复用已上传文件并保留首次凭据。

seed 已完成主课与随附资料的联合送审和批准。若命令失败，保持停机并排查。成功后恢复同版候选应用、发布器和消费者，核对健康状态，等待 Worker 完成双方索引核验和联合发布。用学生账号搜索“城市热岛”并打开各节资料，切换教师和管理员查看事项与通知。验证通过后再恢复对外流量。按 [#76](https://github.com/iy88/se-course-project-2/issues/76) 记录目标环境实测，记录中不含凭据。
