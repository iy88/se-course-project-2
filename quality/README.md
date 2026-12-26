# CI 与质量门禁操作说明

[Project2 CI](../.github/workflows/ci.yml) 对 PR 和主分支推送按路径安排检查，手动运行执行全量检查。同一 PR 的新提交会取消旧运行，其他 PR 和独立运行各自保留。合并前核对最新提交的 `Quality Gate`。

## 选取检查

在 `Detect changed areas` 的 Summary 查看比较范围、基线和各项检查的执行计划。路径按 NUL 分隔，跨目录改名同时检查旧路径和新路径。变更范围取并集。质量脚本和部署工具共用一个任务，独立控制其中的源码度量步骤。按路径选取时，先按文件类型排除文档和媒体，再按应用路径选择源码度量。强制全量和兜底全量均包含源码度量。空差异、未知代码路径、工作流和其他质量脚本变更按全量处理。

- PR 首次打开或重新打开时，比较本次合并结果和实际目标分支提交。若事件中的基线已经落后，核对合并提交的两个父提交、来源分支头及基线祖先关系后，采用实际检出的第一父提交。
- PR 更新时，使用只读 Actions 权限在同仓库、同分支的最近 100 次成功 PR 运行中查找本 PR 的上一轮成功门禁。按运行自身的 `head_sha` 定位代码。门禁步骤 `Verify plan` 记录两个父提交和合并结果的树 ID。目标分支提交相同且旧分支头是当前头的祖先时，用 `git merge-tree --write-tree` 重建旧合并结果并核对树 ID，再比较两次合并结果。中间失败或取消的运行不会推进基线。
- 未找到历史成功记录、旧门禁缺少树 ID 或实际目标分支变化时，重新按整个 PR 计算。历史查询失败、父提交不可信、分支历史改写或合并树无法验证时全量执行。只复用比较基线，不下载或复用历史测试报告。
- 主分支推送比较推送前后的提交。

**强制全量验证**

- PR 仅在打开、重新打开和推送新提交时触发检查。增删任何标签都不会启动或取消运行，也不会改变当前提交已有的门禁结果。
- 需要全量检查时，在推送前添加 `full-ci`。下一次 PR 事件读取当时的标签，保留标签期间每次提交都执行全量检查。移除后，下一次触发恢复按路径选取。重跑旧任务沿用原事件，无法刷新标签。可在 `Detect changed areas` 的 Summary 核对实际范围。
- 要独立检查分支 HEAD，在 Actions → Project2 CI → Run workflow 选择分支，或执行 `gh workflow run ci.yml -R iy88/se-course-project-2 --ref integration/i03-05`。手动运行全量检查，验收 PR 合并结果仍以该 PR 最新提交对应的有效 `Quality Gate`为准。

| 改动范围 | 计划执行的检查 |
| --- | --- |
| 普通后端代码、测试、构建 | 后端全部检查和源码度量 |
| 用户端或管理端单独改动 | 前端检查、对应端的 E2E 和源码度量 |
| `frontend/` 下的共享包、锁文件和开发工具 | 前端检查、双端 E2E 和源码度量 |
| OpenAPI、后端契约样例 | 全部检查 |
| 数据库迁移、Java 与浏览器共用的 `citation-cases.tsv` | 后端全部检查、前端检查（含引用契约测试）和源码度量 |
| 由前端直接执行的设计样例 `contract-fixtures.json` | 前端检查和工具测试 |
| 根目录 Node 版本、`scripts/dev/`、`scripts/dev.sh`、`scripts/dev.ps1` | 前端检查、双端 E2E 和工具测试 |
| `scripts/test-search-rabbit-acceptance.sh` | 后端全部检查和工具测试 |
| 仓库根目录的 `Jenkinsfile`、`scripts/deploy/` 下的发布工具 | 只跑工具测试 |
| `quality/ci_paths.py`、`quality/test_ci_paths.py` | 只跑工具测试 |
| 课程正文和配套资源、应用图标、压测提示词、检索实验语料和提示词 | 工具检查（含[资源校验](check_resources.py)），不作源代码变更处理 |
| `docs/`、`bits/` 内的其他文件，以及其他 Markdown、图像、文档、媒体 | 范围判定与最终门禁，含文档引用与契约样例校验 |

文件扩展名比较忽略大小写。单独修改节正文 `.md` 或示例图片 `.png` 时，不启动该目录对应的应用构建、源码度量或浏览器任务。`requirements.txt`、`CMakeLists.txt` 仍按构建输入处理，问答模块的 `.mustache` 触发后端检查。压测目录的 `.txt`、`.mustache` 和两套检索实验的 `.txt`、`.st` 提示词只触发工具检查。工具逐个读取运行时所需的文件，核对非空 UTF-8 文本、模板参数和压测规划响应中的子查询。跨目录改名分别检查旧名和新名。若课程正文或资料内容发生变化，需要同步核对[离线回放包](../backend/maintenance/src/main/resources/demo/qa/README.md)与输入摘要。

凡选择前端或后端检查，均保留工具测试。完整规则见 [ci_paths.py](ci_paths.py)。后端构建、测试分片和覆盖率共用同一开关。无后端影响时 Summary 标明未测量，不复用历史报告。涉及后端时必须对当前提交全量聚合，不能按模块或改动行降低分母。

## 执行顺序

原来的 `backend-test` 在一个 runner 上依次准备四种服务、运行全量 Maven 测试并检查覆盖率。现在范围判定完成后，选中的静态构建、7 个后端测试分片、前端检查、两个 SPA 的 E2E 和工具测试同时启动。覆盖率聚合等待 7 个分片成功。最终门禁用 `always()` 检查范围判定和全部 13 项任务结果，并核对源码度量步骤是否按计划执行或跳过。范围判定必须成功，输出必须完整有效。只有计划外的 Job 应为 `skipped`，计划内的 Job 必须成功。结果缺失、失败、取消或意外跳过都会阻断。

| 检查 | 范围 |
| --- | --- |
| Backend build and lint | 全 Reactor 打包及 Checkstyle、Spotless、PMD，包含测试源码 |
| Backend unit | Surefire，无外部服务 |
| Backend it-postgres-1 / 2 / 3 | 独立 PostgreSQL 实例，分散迁移、数据库初始化和持久化测试 |
| Backend it-redis | PostgreSQL、Redis，含会话、限流和跨实例读写 |
| Backend it-search | PostgreSQL、启用认证的 Elasticsearch，含索引与重置 |
| Backend it-messaging | PostgreSQL、Redis、RabbitMQ，含统计投递、Outbox 和 Worker |
| Backend coverage aggregation | 分片对账、必跑 IT、统一 JaCoCo 报告和阈值、各分片覆盖贡献 |
| Frontend checks | 开发脚本回归、lint、格式、契约、测试、类型和构建 |
| Frontend E2E | user-web 与 admin-web 各自运行 Playwright，各自阻塞门禁。使用托管 runner 的浏览器运行库，独立缓存 Chromium 和文泉驿正黑字体，启动前验证中文字体可用 |
| Quality and deployment checks | 质量脚本回归、部署工具检查，以及按需执行的 Java 和 TypeScript 源码度量 |

## 增改测试

1. 在[分片清单](backend_shards.tsv)中为每个 Maven 测试类登记一行。模块与全限定类名共同标识测试类，嵌套测试跟随外层类。新增测试没有历史数据时，后三个字段均填 `-`。依赖按真实访问的服务填写，替身不计。修改依赖后同步修改工作流和测试清单。
2. 先按服务组合选择分片，再比较近期 Summary 中的类耗时。首版依据 [#390 attempt 2](https://github.com/iy88/se-course-project-2/actions/runs/51073487302/attempts/2)，将纯 PostgreSQL 测试分配到已有 PostgreSQL 的分片，每个 IT 分片历史类耗时合计约 243–245 秒。并发类耗时有重叠，实际耗时以 Job 起止时刻为准。旧版最慢的 `QaAttachmentPersistenceIT` 用时 103.5 秒，每个用例都新建数据库、运行 Flyway 和装配上下文，已与 `IndexExecutionStoreIT`、`QaGuardsIT` 分开。
3. 在仓库根目录用 Python 3.13 安装 `quality/requirements.txt`，运行下列检查。清单与源码的重复、缺失、过期记录，以及分片服务、工作流依赖和门禁状态异常都会导致检查失败。

```sh
python3 -m unittest discover -s quality -p 'test_*.py'
python3 quality/backend_shards.py --modules it-search
python3 quality/backend_shards.py it-search
```

历史基准为 Surefire 294 类、1,739 例，Failsafe 70 类、287 例。原有 `SearchRabbitWakeIT` 因缺少隔离环境，在初始化时退出且记录 0 例。本次为它准备专用数据库和 RabbitMQ vhost，增加 4 例实际执行。原有 12 个需要另行配置的套件共跳过 21 例。新增的 `RecoveryLiveIT` 使用隔离的 PostgreSQL、真实 OSS 与 Elasticsearch，按[联测说明](../docs/design/test-cases/reports/百炼与跨存储恢复实测.md)显式启用 `it.recoveryLive=true`。百炼图文注入验证与其余五项供应商测试共同由 `qa.live.config` 启用。问答投递测试现在使用 CI 已提供的隔离环境，默认 CI 合计 12 个套件允许跳过 22 例，各套件仍须生成 XML。允许跳过的模块、类及精确数量见 [KNOWN_SKIPS](shard_reports.py)，含真实邮件、OSS、模型和专用 RabbitMQ 环境探针。历史耗时表不会自动授权新的跳过。任何新增例外都须单独评审。全套本地运行见[仓库说明](../README.md)。

问答消息集成测试必须使用独占的本机 RabbitMQ 环境。通过 `-Dit.envFile` 指定测试配置，分别提供管理员、发布者和消费者账号。主机限 `127.0.0.1` 或 `::1`，CI 使用 `sk03-ci`，本地使用 `sk03-qa-it-<唯一后缀>`。后缀以小写字母或数字开头，只含小写字母、数字和短横线，最长 64 位。可用 `it.testRabbitPort`、`it.testRabbitVhost` 额外校验目标。测试会创建和删除任务队列，连接前即拒绝其他目标。发布回执测试使用环境预建的 `project2.event` 交换机，CI 为 direct，部署拓扑为 topic，测试使用精确路由键。

## Maven 和覆盖率

- 打包检查使用 `./mvnw -B -ntp -T 2 -DskipTests clean package checkstyle:check spotless:check pmd:check`。每个测试分片在独立干净的 checkout 上使用相同的 Maven Wrapper、POM 和 Temurin 27。只缓存依赖，不缓存测试结果。
- [分片入口](backend_maven.sh)通过 `-pl <模块> -am` 构建所需依赖。单元测试走 `test -Dtest=<全限定类名列表>`。集成测试走 `-Pintegration test-compile failsafe:integration-test failsafe:verify -Dit.test=<全限定类名列表>`。集成环境变量和 JVM 属性见工作流。上游模块允许匹配零个选定测试，清单中每个类都必须有非空执行报告。测试分片省去全量打包和重复静态检查。Reactor 并发为 2，IT 类并发为 2，类内方法串行。
- 每片临时上传移除运行属性与输出正文的测试 XML、Maven 日志、各模块执行数据、摘要和文件清单。只使用 CI 隔离夹具，禁止混入真实凭据和配置文件。聚合在新 checkout 中逐片核对提交 SHA、文件清单、SHA-256、执行数据头、用例身份和结果。缺文件、陈旧文件、重复报告或异常跳过都会阻断恢复。
- 默认分支上的[清理工作流](../.github/workflows/cleanup-ci-artifacts.yml)在实际执行的 Project2 CI 结束后删除该次运行的全部 artifacts，包括失败分片。成功、失败、取消及聚合跳过均执行。清理独立于 Quality Gate，结果见清理工作流日志。若清理未执行或失败，上传时设置的 1 天过期策略兜底。运行日志和 Job Summary 继续保留。
- [必跑套件检查](check_required_it.py)读取还原的 Failsafe XML。`StatisticsMaterialOpenRabbitIT`、`QuestionActivityMessagingIT`、`ElasticsearchIndexIT` 和 `ElasticsearchResetIT` 均须有实际执行且失败、错误、跳过全为零。
- `bash quality/backend_maven.sh aggregate` 在同一提交编译生产类，JaCoCo 一次读取所有模块的 `target/jacoco-<分片>.exec`，合并同一类的探针数据。`maintenance` 的测试贡献计入生产模块，维护代码不进分母。[覆盖率门禁](check_coverage.py)核对完整 21 个生产模块及汇总计数，按原始命中数要求行 ≥ 85%、分支 ≥ 65%。逐片覆盖率用同一分母独立展示，不能相加或取平均。

## 复验一轮聚合

以下命令仅适用于全部成功分片已上传且 CI 仍在运行时。运行结束清理后需要完整重跑。请在该次运行对应的干净检出目录执行，先设定 `RUN_ID` 并准备与工作流一致的 JDK。PR 的 `GITHUB_SHA` 取 Actions 实际检出的合并提交，不能把 PR 分支头或其他运行的 SHA 写入清单。

```sh
reports=$(mktemp -d)
gh run download "$RUN_ID" --pattern 'it-*' --pattern unit --dir "$reports"
export GITHUB_SHA="$(git rev-parse HEAD)"
python3 quality/shard_reports.py restore "$reports" &&
  python3 quality/check_required_it.py &&
  bash quality/backend_maven.sh aggregate &&
  python3 quality/check_coverage.py
```

## 失败诊断和重跑

| 现象 | 排查入口 |
| --- | --- |
| 初始化服务或夹具失败 | 先看对应 Job 的 Initialize containers、健康检查及 Prepare isolated integration fixtures。未进入测试时可能没有分片产物。 |
| 测试失败、数量异常或意外跳过 | 先看分片 Summary 的错误与最慢 10 类，再对照 Job 中的 Maven 日志及清单中的服务条件。 |
| 运行时间突增 | 对照服务初始化和 Maven 分段时长，检查数据库锁等待、反复迁移、连接和内存限制，单独复现慢类后再调度。 |
| 聚合失败 | 按报错的分片、模块和文件检查下载结果、SHA 和校验值，再检查四个必跑报告、模块集合与原始覆盖计数。 |
| 超时、取消或基础设施异常 | 区分 Job 超时、同一 PR 被新提交取代以及 runner、网络或缓存故障。查看 Actions 注解和失败步骤，整次取消的运行不能作为通过证据。 |

只在已确认的临时故障下重跑，保留首次运行的链接、原因及 attempt 编号。若需重新聚合覆盖率，选择 **Re-run all jobs**，以重新生成全部分片。失败产物以 `failed-<分片>-<attempt>` 命名，聚合只读取同一运行的成功分片。代码问题通过新提交修正。性能对比只统计完整的首次运行，记录各 Job 耗时、从创建到结束的墙钟时间及样本数，故障演练和重跑另列。
