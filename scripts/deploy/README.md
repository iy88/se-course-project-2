# Project2 Jenkins 发布

关联 [#57 第二阶段](https://github.com/iy88/se-course-project-2/issues/57)。参照 [Project1 生产部署拓扑](https://github.com/iy88/se-course-project-1/blob/main/docs/design/architecture/05-部署与运行架构.md) 与 [Jenkinsfile](https://github.com/iy88/se-course-project-1/blob/main/Jenkinsfile)：GitHub 做质量门禁，Jenkins 从只读 Git 来源稀疏检出，在 Linux 构建后以 SSH 交付源站；源站用 systemd 管理应用，Nginx 承载双域静态资源和同源 API。Project2 用同一个 Spring Boot 进程承载 HTTP、邮件和异步职责，以 18080、18081 作为交替使用的回环槽位。

```text
GitHub main + Actions ── 同 SHA 门禁 ── Jenkins Linux agent
                                      │ SSH（只读 SCM）← GitHub 或 Gitea 镜像
                                      └ SSH（版本包）→ Linux 源站
                                                       ├ Nginx: 业务端 / 管理端
                                                       ├ systemd: 回环槽位 18080 / 18081
                                                       └ PostgreSQL、Redis、RabbitMQ、ES 等独立基础服务
```

## 配置 Jenkins

- 用可信 `main` 的根目录 Jenkinsfile 配置单一 Pipeline Job。Agent 标签 `project2-linux`；安装 JDK 27、跟随 `.node-version` 的 Node、按 `frontend/package.json` 固定的 pnpm、Git、Python 3.12+、SSH、curl。Jenkins 安装 Pipeline、SSH Agent 和 Credentials Binding 插件，并预先配置 SCM 与部署主机的 SSH 主机密钥。
- Job 的受管环境设置 `PROJECT2_SCM_URL` 为只读仓库的 SSH URL；Gitea 镜像先同步 GitHub 的 main。为部署 Job 另设 `PROJECT2_DEPLOY_HOST`、`PROJECT2_DEPLOY_USER`；验证 Job 可只配只读 SCM。发布权限只给受权人员；用于演练和生产的 Job、主机及凭据分开。
- Jenkins 凭据：`project2-scm-readonly`（SSH 私钥）、`project2-github-actions-read`（仅需此仓库 Actions 读取权限）、`project2-deploy-ssh`（目标部署账户的 SSH 私钥）、`project2-postgres-init`（仅首次建库用的临时 Secret Text）。真实应用和维护配置留在源站。
- 默认运行 `MODE=validate`：实际执行稀疏构建，前后端检查并行，打包不上传。Jenkins 后端跑 Maven verify；浏览器回归、真实基础服务 IT、完整覆盖率门禁以 GitHub Actions 为准。构建产物随工作区清理，日志记录 SHA、检查、包摘要和发布结果。
- 发布由运维手动选 `MODE=release`，填当前 main 的完整 `RELEASE_SHA`，指定 `DB_MODE=migrate` 或首次库的 `init`。流水线核对 checkout、GitHub main push CI 和包内三者的 SHA。任一门禁失败即停。目标用本机文件锁串行接收发布；不同 Job 也不会同时修改同一源站。

## 配置 Linux 源站

1. 建立 `project2`、`project2-maintenance` 两个非登录服务账号，以及独立的 SSH 部署账户。安装 JDK 27（`/usr/bin/java`）、Python 3.12+、Nginx（systemd 服务）和 curl；`/usr/local/sbin/project2-release` 使用已评审的 `activate-release.py`，由 root 所有且权限 0755。sudoers 仅授予部署账户以 root 非交互运行这个固定入口；运行后端和数据库维护分别使用各自的非 root 身份。
2. 创建 root 管理的 `/srv/project2/{releases,slots,bootstrap}` 和 `/etc/nginx/project2`，目录权限 0755。创建仅部署账户可写的 `/var/lib/project2-upload`（0700）。在 `/etc/project2` 安装 `release.json`、应用配置 `application.env` 和维护配置 `maintenance.env`；后两个分别只开放给对应服务账号读取（按现有生产／维护样例填写）。真实域名与应用激活 origin 须相同。安装 unit 后运行 `systemctl daemon-reload`。
3. 首次将 `nginx/bootstrap.conf` 分别安装为 `/etc/project2/maintenance-nginx.conf` 和 `/etc/nginx/project2/active.conf`；配置两个站点与证书，安装 API 和 SPA 片段，运行 `nginx -t`。保留现有默认虚拟主机拒绝未知 Host，公网 HTTP 跳转 HTTPS。每端的深链、静态资源和 API 由本站源站处理。
4. 直接终止 TLS 时，Nginx 使用连接来源；若项目的上游网关终止 TLS，网关以真实客户端地址覆盖 `X-Forwarded-For`，用可信 TLS 连接回源。按 `nginx/trusted-edge.conf.example` 对每个站点精确配置网关地址，并由防火墙限制源站公网入口。脚本用源站回环 HTTPS 验证两站，证书须覆盖对应域名且受本机信任。两种方式均由源站覆盖转发头，由回环 Tomcat 接受；浏览器提交的转发头不作为地址来源。
5. 由运维先配置 MQ、ES、Redis、OSS 和 SMTP 等依赖（见[项目运行说明](../../docs/design/运行与部署说明.md)）。Jenkins 只运行数据库 `db init` / `db migrate`。首次 `init` 的管理员密码走 Jenkins 受管凭据、SSH 标准输入和维护进程环境，不写入配置文件。演示 seed 与正式管理员由运维手动操作，manifest 仅交给授权人员。

## 维护窗口与回退

- 运维确认维护窗口、现有版本与候选迁移双向兼容、依赖探针及可用数据库备份后，由 root 在目标机的 `/etc/project2/approved-release` 写入一行 `<完整 SHA> <init|migrate>`。每次发布审批绑定此主机、SHA 和数据库操作。有不向后兼容的迁移时另行安排备份恢复或前向修复，不走自动应用回退流程。
- 进入维护窗口后，双域先返回 503，旧进程优雅退出，开始数据库维护；候选进程健康及回环账号接口冒烟通过后，Nginx 一次加载候选双端目录和 API 上游。随后再通过双域 HTTPS 验证匿名会话响应、根路径和深链。成功后启用新 unit 的开机启动，保留旧发布目录和上一份路由配置。初始化已完成时 `db init` 自身跳过，现存库日常更新以 `db migrate` 为准。
- 冒烟或候选启动失败时保持维护页，重启上一槽位并复核健康后恢复旧路由；若旧版本不能恢复健康则保持维护。Flyway 不倒退。人工回退由运维停发后依次恢复维护页、停止当前槽位、启动并检查旧槽位、恢复 `/srv/project2/previous.conf` 到 active.conf、运行 `nginx -t` 并 reload、复核双域，再启用旧槽位并禁用另一槽位。硬中断后先核对当前 nginx 路由、两个 unit 与数据库迁移记录，确认状态后再释放流量。

## 验收

1. 干净 Linux Agent 运行 `validate`；另造一次构建失败，确认没有进入发布。一次写错 SHA、一次目标未审批，均应在写入环境前停止。
2. 受控非生产环境先用 `init` 建库，再用正常 `migrate` 发布；核对已初始化时 `init` 的跳过行为、同 SHA 的制品和双域。使候选健康或冒烟失败，核对恢复上一版本、Flyway 未倒退及维护页保底。重启源站验证只启动当前活跃槽位。
3. 真实代理链上以两个不同公网连接分别测登录、入口签名和邮件申请的 IP 桶；用受控账号改写请求头，确认计数来源仍是真实连接。最后用目标 `.env` 中的限额校准 NAT 共享出口的体验。没有执行实机演练时，记录为待验证。
