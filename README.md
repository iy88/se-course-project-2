<!--
Version: 0.1.28
Version-Datetime: 2026-12-05T17:00:00+08:00
-->

# 面向课程学习的智能问答与知识检索系统

Project2 面向课程资料的组织与检索，为学生提供基于资料的问答，为教师和管理员提供维护与审核入口。当前处于工程骨架实施阶段，SK-01 提供可构建、可启动的后端和两个前端入口。后续工作与验收进度见 [Issue #43](https://github.com/iy88/se-course-project-2/issues/43) 和 [工程骨架实施计划](docs/design/implementation-plan/05-工程骨架实施计划.md)。

## 本地开发

安装 **JDK 27**、**Node.js 26.13.1** 和 **pnpm 12.21.0**。从仓库根目录执行以下命令。Maven Wrapper 会自动获取 Maven 3.10.1，`verify` 会运行后端测试并打包启动脚本所需的 JAR。也可使用已安装的 Maven 3.10.1 执行相同目标。

```sh
./backend/mvnw -f backend/pom.xml clean verify
pnpm --dir frontend install --frozen-lockfile
pnpm --dir frontend typecheck
pnpm --dir frontend build
```

在 Windows 原生 PowerShell 中使用 `& ./backend/mvnw.cmd -f backend/pom.xml clean verify`，pnpm 命令相同。单独构建某一端时，执行 `pnpm --dir frontend --filter user-web build` 或 `pnpm --dir frontend --filter admin-web build`。产物位于各应用的 `dist/` 目录。

生产拓扑沿用 Project1 的双域名模式。业务端和管理端各在自己的 HTTPS 主机名根路径部署，并将本域的 `/api/v1/` 转发至同一个后端。详见 [双端部署与路由](docs/design/detailed-design/key-designs/双端前端与质量门禁.md#部署与路由)。

### 启动与停止

默认配置可直接启动。后端按连接 URL 分别启用 PostgreSQL 和 Redis 适配器。空值或仅含空白字符的 URL 视为未配置。需要覆盖后端配置时，将 [配置样例](backend/.env.example) 复制为 `backend/.env` 后编辑。后端配置优先使用进程环境变量，`backend/.env` 由 Git 忽略。

完成上面的构建后，从仓库根目录按需执行以下后台命令。

**macOS**

```sh
./scripts/daemon.sh start   # 启动
./scripts/daemon.sh status  # 查看状态
./scripts/daemon.sh stop    # 停止
```

**Windows PowerShell**

```powershell
.\scripts\daemon.ps1 start   # 启动
.\scripts\daemon.ps1 status  # 查看状态
.\scripts\daemon.ps1 stop    # 停止
```

需要在终端直接查看日志时，可前台运行 `./scripts/dev.sh`（macOS）或 `.\scripts\dev.ps1`（Windows PowerShell），按 Ctrl+C 停止。

后台启动在后端和两个 SPA 均能响应后返回，日志写入 `.project2/dev.log`。退出码 `0` 表示成功，`1` 表示失败，状态查询返回 `3` 表示已停止。若进程管理器被强制终止后遗留 `.project2/control-token`，确认该工作区的服务进程均已退出，再删除该文件并重启。

前端安装、构建和独立启动均无需 `.env`。前端和本地进程管理的端口通过启动脚本的进程环境覆盖。开发脚本会将实际后端端口传给两端的开发代理。同一工作区的四个端口须互不相同，取值范围为 `1–65535`。

| 默认入口 | 地址 | 端口变量 |
| --- | --- | --- |
| 后端健康检查 | `http://127.0.0.1:8080/actuator/health` | `PROJECT2_BACKEND_PORT` |
| 业务端 | `http://127.0.0.1:3000/` | `PROJECT2_USER_WEB_PORT` |
| 管理端 | `http://127.0.0.1:3001/` | `PROJECT2_ADMIN_WEB_PORT` |
| 本地进程管理 | `127.0.0.1:3002` | `PROJECT2_CONTROL_PORT` |

两个本地 SPA 共用 `127.0.0.1`，不同端口用于验证构建产物及启停。Cookie 的主机范围不含端口，主机级会话隔离在账号功能交付后用两个不同的 HTTPS 测试主机名按 TC-A-36 验收。


### 本地 PostgreSQL、Redis 和示例数据

安装 PostgreSQL 18、pgvector 和 Redis 8，创建独立开发库，例如 `project2_dev`。使用具备建表和安装 `vector` 扩展权限的迁移账号。将连接配置写入 `backend/.env`，格式见 [配置样例](backend/.env.example)。维护 CLI 的文件使用无引号的 `KEY=value` 和独立的 `#` 注释行。密码含转义字符时通过进程环境传入。进程环境变量优先于文件。

在仓库根目录构建维护 JAR 并显式执行迁移。迁移完成后，可手动插入固定的合成向量记录。

```sh
./backend/mvnw -f backend/pom.xml -pl maintenance -am package -DskipTests
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar db migrate --env-file=backend/.env
java -jar backend/maintenance/target/maintenance-0.0.1-SNAPSHOT.jar db seed --env-file=backend/.env
```

seed 仅接受 `PROJECT2_ENV=dev` 或 `test`、环回 IP、显式端口和对应的 `project2_dev` 或 `project2_test` 数据库名。数据库名可加下划线和小写字母或数字组成的后缀。重跑 seed 会保留已存在的记录。Flyway 由维护 CLI 单独执行。

真实集成验证需要一份独立环境文件，设置 `PROJECT2_ENV=test`，指向空的 `project2_test_*` PostgreSQL 数据库及带显式端口的本地 Redis 8。每次重跑都使用新的空库。两个适配器也可单独运行。

```sh
./backend/mvnw -f backend/pom.xml verify -Pintegration "-Dit.envFile=/absolute/path/to/test.env"
./backend/mvnw -f backend/pom.xml -pl maintenance -am verify -Pintegration "-Dit.envFile=/absolute/path/to/pg-test.env"
./backend/mvnw -f backend/pom.xml -pl adapter-redis verify -Pintegration "-Dit.envFile=/absolute/path/to/redis-test.env"
```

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
