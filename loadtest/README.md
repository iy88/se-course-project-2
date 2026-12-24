<!--
Version: 0.1.4
Version-Datetime: 2026-12-24T11:23:33+08:00
-->

# Project2 接口与异步链路压测

从仓库根进入 `loadtest/`。Rust 控制器管理环境、进程和清理，独立的 Rust 驱动只拿本轮学生账号，通过 HTTP、Session、CSRF 和 SSE 访问 API。测试专用 Java 入口复用已有的 maintenance 初始化、教学 seed 和 Spring 应用。所有测试类与模型资源都在此目录，生产构建不包含这些文件。

[本机压测结果与 26 档容量数据](../docs/design/evidence/loadtest/capacity-2026-12-24.md)

## 首次运行

使用本机 JDK 27、Maven、Rust 1.95 或更高版本及 Cargo。需要已启动的 PostgreSQL（含 vector）、Redis（noeviction）、RabbitMQ（启用 Management）和 Elasticsearch，以及可用的两个开发 OSS 桶。服务地址与 OSS 授权取自开发配置。数据库、Redis、MQ 和 ES 使用回环地址，OSS 使用真实的阿里云 HTTPS 服务。运行会消耗机器资源和 OSS 流量。

```sh
cd loadtest
cp -n .env.admin.example .env.admin
chmod 600 .env.admin
```

在本机填写 `.env.admin` 的六个值，按 Java properties 语法保存。PostgreSQL 需要可创建数据库、角色和扩展的超级用户，RabbitMQ 需要 Management 管理员，ES 需要管理角色、用户与索引的权限。已有文件可直接沿用。保留开发配置同目录的 `.env.dev.example` 作为配置键清单。

```sh
./cli test
./cli build
./cli preflight
./cli run --suite smoke --users 2
./cli run --suite verify --users 2 --apis 2 --workers 2
```

`test` 执行两套 Rust 测试和 Java 环境、回放测试。`build` 构建发布版。两者均通过 Maven 打包后端依赖并跳过后端业务测试。应用代码、压测代码更新后重新构建，运行过程中不要替换构建产物。

`cli` 的相对路径以本目录为准，默认读取 `../backend/.env.dev` 和 `.env.admin`。在单独的 Git worktree 中可以直接指定主工作区配置，无需复制文件。

```sh
./cli --dev ../../project2/backend/.env.dev preflight
./cli --dev ../../project2/backend/.env.dev run --suite verify --users 2 --apis 2 --workers 2
```

## 场景与判定

每轮创建独立资源并执行 seed，启动指定数量的 API、worker 和一个 scheduler，检查各进程的 `/readyz`。默认最多各等 240 秒完成启动和发布。发布就绪要求主课程发布、至少 43 门已发布课程、9 份可用资料、52 次核验且索引零失败。教学 seed 在写入事务内核对 43 门待发布课程的节正文及索引任务，Worker 负责后续建图。就绪时要求同一活动投影的网络修订追上语料修订，记录 `ejml-f32-v1` 和三族 K，至少覆盖 43 门有向量的当前课程，且含有效节向量。隔离环境将向量、网络、个人和语料任务的静默窗口缩至 1 秒，后台调度耗时仅适用于本套件。课程数量由 DemoSeed 和 LoadSeed 共享。压测前串行登录和定位课程，准备耗时不计入压测分位数。账号按顺序分配到不同 API，同一学生保持在同一 API。

| 套件 | 负载和断言 |
| --- | --- |
| `smoke` | 每人一次 QA，再执行课程搜索、阅读、历史、通知、学习统计。阅读校验课程详情、目录和小节的一致性。最后逐项检查推荐、课程网络、章节网络和节点搜索。 |
| `steady` | 闭环并发，默认循环搜索、阅读、历史、通知、学习统计。可用 `--operation` 选择单项。 |
| `mixed` | 按序号在 QA 和五种普通操作之间交替。各类操作耗时不同，实际完成比例见报告。 |
| `capacity` | 以固定速率启动场景。用户忙或错过调度时记录丢弃，不补发突发流量。每轮验证一个档位。 |
| `race` | 并发提交相同 requestId，要求两次接受指向同一答案。换问题复用 ID 必须返回 409，最终只有一个回答。 |
| `resilience` | 默认断开 SSE，携带上次序号重连，核对快照或增量与最终历史。指定预期错误码时改验失败终态。 |
| `sse` | 每人保持一个空闲流，默认 20 秒内至少收到一次心跳。 |
| `materials` | 观测教学 seed 触发的资料处理、课程发布与索引核验，不启动 HTTP 发压。数据量由 seed 决定。 |
| `verify` | 在一套环境内依次短跑 smoke、race、resilience、mixed、capacity、sse。每组使用独立学生，避免上一组断开的连接占用下一组租约。 |

```sh
./cli run --suite steady --operation browse --users 8 --warmup-secs 5 --duration-secs 30
./cli run --suite capacity --operation search --users 12 --target-rps 8 --duration-secs 30 --ordinary-p95-ms 500
./cli run --suite mixed --users 10 --duration-secs 30 --workers 2 --qa-first-content-p95-ms 5000
./cli run --suite race --users 4
./cli run --suite sse --users 20 --duration-secs 35 --sse-min-heartbeats 2
./cli run --suite materials --workers 2
./cli run --help
```

### 推荐和知识网络

`--network-memory-mb` 设置本轮语义网络的估算预算，默认 512 MiB，范围 1–1024 MiB，写入 `run.json` 的 `network_memory_mb`。在同一教学数据集上降低预算可以覆盖分批路径。

```sh
./cli run --suite smoke --users 4 --workers 2 --replay-speed 0 --network-memory-mb 1 --min-samples-per-operation 4
```

`publication.json` 和 `drain.json` 记录活动网络的算法、课程和节数量、三族 K、有向边数及 `network_execution_epoch`。执行代次也会因重试增长，不能单独作为源批数。发布等待包含索引、调度及投影，独立的构建计时见[知识网络构建对照](../docs/design/evidence/loadtest/知识网络构建对照.md)。

`smoke` 和 `verify` 的 smoke 阶段覆盖下表四项。用 `steady` 或 `capacity` 的 `--operation` 可以单测一项，均支持 `--ordinary-p95-ms` 和 `--min-samples-per-operation`。原有 `ordinary` 和 `mixed` 的轮换顺序保持不变。

| 操作 | 检查内容 |
| --- | --- |
| `recommendations` | 最多四门，排名递增、无重复。smoke 排除刚访问的课程。新账号允许空榜或更新中，单独读取不触发学习。 |
| `course-network` | 全站图必须已有投影，非空且只含课程节点，边的两端均在本页。 |
| `section-network` | 关闭跨课展开，图中必须包含节，所有节点属于指定课程，检查边的两端。 |
| `node-search` | 搜索「选课」，结果非空且各节点标题命中关键词。 |

例如 `./cli run --suite steady --operation section-network --users 4 --duration-secs 30`。图和节点搜索依赖已发布课程，不能与 `--overlap` 同用。回放向量只能用于流程和负载验证，不能据此判断推荐相关性。

[语义接口压测记录](../docs/design/evidence/loadtest/语义接口压测.md)汇总四项读操作的样本、时延和运行环境。

### 连续问答与连接限流

`mixed` 和 `steady --operation qa` 默认每位学生在同一会话和 SSE 连接内连续提问，满 8 轮后换新会话。可用 `--qa-turns 1` 恢复逐次新建，取值范围 1–100。报告的 `qa_turns` 表示每个会话的轮数上限。预热和测量共享会话，分开统计耗时。每轮沿用上一轮经历史接口确认的回答 ID 和历史版本，连续检查事件序号，分别比对本轮回答正文及思考内容。任一步失败都丢弃该会话，保留失败样本。其他套件每次独立建会话，重连仍使用原会话的事件序号。

闭环用户收到 HTTP 429 后，下一次操作前至少等待 1 秒。若 SSE 返回 `MODEL_PROVIDER_RATE_LIMITED`，至少等待 5 秒。连续限流时等待时长翻倍，最多 16 秒，其他结果重置退避。等待计入场景吞吐的总时长，单次请求延迟不含退避。固定到达率套件仍按原计划发压。对比不同轮数时需同时看 `qa`、`qa_sse_open` 和 `qa_first_content`，多轮上下文会改变负载。

需要在后台索引期间开始压测时，可对不依赖已发布课程的场景使用 `--overlap`，例如 `--suite steady --operation qa --overlap`。

以上阈值仅为命令示例。默认要求无失败、无丢弃且至少一个成功场景。`--max-error-rate` 使用 0 到 1 的比例，分子为失败与丢弃之和。`--min-samples` 和 `--min-samples-per-operation` 分别控制总数和每项成功数。普通操作 P95 逐项判断，QA 首内容延迟从提交计至第一段正文，不以思考事件代替正文。分位数只统计成功样本。预热与测量分开记录。闭环指定 `--iterations` 时按每人次数结束，固定速率的单位是每秒场景启动数，一个场景可能包含多次 HTTP 请求。

`verify` 用于连通性和断言检查，不能用于推断容量上限。持续压测仍会触发真实的登录限流、SSE 连接上限和额度约束。出现丢弃时先检查发压机调度和用户池。两次对比应保持拓扑、回放文件、时间倍率、数据和负载一致。

## 回放与故障

`run` 只读取 [固定回放](resources/replay/profile.json)。测试入口替换 embedding、生成与重排所用的 Bean，也拦截邮件投递。运行配置中的模型地址指向回环，密钥使用占位值。缺少资源、Bean 名称不匹配或发现受检成功调用缺少回放回执时，本轮失败。

[采集记录](resources/replay/provenance.json) 来自六次固定公开输入的模型调用，覆盖回答、规划、标题、重排、文档向量与查询向量。`--replay-speed` 是延时乘数，1 沿用采集节奏，0 跳过等待，0.5 将等待减半。回放会按当前请求适配向量、候选排序和引用，思考片段为合成数据。第 2 版回放按 SDK 数据块保存供应商的累计用量，输入、输出、缓存命中和思考计数以实收字段为准。向量与重排用量按测试请求模拟。它可用于测量应用的调度、存储和流式处理开销，无法评估模型质量、供应商网络延迟或真实计费。

故障可选 `--fault rate-limit|generation-timeout|mid-stream|embedding-unavailable|rerank-unavailable`。每个进程按对应调用计数，`--fault-every N` 每 N 次触发一次，默认每次。向量故障可能在索引准备期间触发。`--suite resilience --expected-qa-failure-code` 需要填写应用返回的最终错误码，驱动同时核对 SSE 与历史。以下两条命令分别验证首段正文后中断和首包前超时。

```sh
./cli run --suite resilience --users 2 --workers 2 --fault mid-stream --expected-qa-failure-code GENERATION_IDLE_TIMEOUT
./cli run --suite resilience --users 2 --workers 2 --fault generation-timeout --expected-qa-failure-code GENERATION_FIRST_RESPONSE_TIMEOUT
```

### 复现旧后端问题与验证修复

常规 `verify` 可以在未修改的后端上独立运行。两条超时命令还会验证后端的额度结算。旧版后端（`9805b852`）在首包超时时可能留下未结束的 `PREPARED` 和占用额度的 `RESERVED`，此时门禁应失败。可在 `model-attempts.json` 查看发送与结束状态，在 `quota-audit.json` 核对每次调用及窗口余额。

验证[问答额度修复 #135](https://github.com/iy88/se-course-project-2/pull/135) 时，在包含该修复和本套件的工作树重新执行 `./cli build`，再分别运行上述两条命令。沿用相同的回放样本和错误码，检查两次运行的 `audit.json` 与 `status.json`。两组都应成功，未结束的调用和窗口预留均应为零。

启用故障后，各个 JVM 退出时分别写出触发次数。缺少任一进程的计数，或总触发次数为零时，整轮失败。`audit.json` 记录注入总数和观测结束时仍处于 PREPARED 且没有结束时间的模型调用数。发送前已取消的调用保留 PREPARED 和结束时间，不计入在途调用，也不能作为已注入超时的回执。排空开始 5 秒后若仍有这类记录或残留额度预留，整轮失败。两种超时都要核对触发次数、调用结果和预留余额。流中断按首个非空正文块的已知用量结算，首包超时应无回执、无扣费并释放预留。接口判定单独保存在驱动报告，较晚的后台恢复不计入本轮结果。

两种超时的对账以 `quota-audit.json` 为准。报告逐次保留本轮学生的调用、预留和对应的五小时及七天窗口。金额为 10⁻¹² credit 的整数倍，费率按每个 Token 的同一单位记录。控制器按首个非空正文块的输入、输出和缓存命中 Token 与调用时的费率快照重算流中断费用。首包超时的 Token 与调用费用为 `null`，账本扣费为 0。每个窗口的预留都必须清零，结算额须等于归属该窗口的全部调用费用之和，包含检索和重排。对账失败时 `audit.json` 的 `accounting_complete` 为 `false`。

只有主动执行 `./cli record` 才会使用开发模型配置发起真实采集。结果写到新的 `var/<id>/`，不会覆盖正式资源。更新时先审核内容和来源，再一并替换两个 JSON 文件并运行 `./cli test`。

## 隔离、报告与恢复

每轮使用随机 16 位十六进制 ID。管理凭据仅由环境工具使用，不注入应用。控制器在权限为 0700 的 `var/<id>/` 下生成独立的 `.env.loadtest` 与测试账号清单。开发配置保持不变。

| 服务 | 本轮范围 |
| --- | --- |
| PostgreSQL | 独立的 `p2lt_<id>` 库、owner 和 app 角色 |
| RabbitMQ | 独立的 `/p2lt_<id>` vhost、发布者和消费者账号，沿用现有拓扑初始化 |
| Elasticsearch | 独立角色、用户及 `rag-chunks-glt-<id>-` 索引前缀 |
| Redis | `p2lt_<id>:` 命名空间，按归属标记核对后删除 |
| OSS | 两个桶内的 `project2-loadtest/<id>/` 前缀 |

`run.json` 记录拓扑和回放摘要。`publication.json` 与 `drain.json` 记录课程、资料、索引、待发消息与 QA 任务。对已终态回答尚未到期的超时检查单独计数，其他待发消息和未结束的回答、标题仍须排空。`processes.jsonl` 在系统允许时记录各服务进程的 CPU 和 RSS。`model-attempts.json` 汇总受检调用及回放回执。`report.json` 或 `report-<suite>.json` 给出准备、预热、测量、错误分类和延迟。`status.json` 分别记录本次运行和清理结果。

正常退出、门禁失败和可处理的中断都会尝试停止进程并回收资源。回收后删除本轮环境和账号文件，写入 `cleanup.ok`。强制杀进程、服务断连或归属不匹配时，保留现场并使用相同的开发及管理配置恢复。不要手工删掉未完成清理的目录，也不要分享整个运行目录或归属文件。

```sh
./cli gc
./cli cleanup "$RUN_ID"
./cli gc --apply
```

将 `RUN_ID` 设为要恢复的轮次 ID。`gc` 默认只列出有归属记录、未完成且未被占用的轮次。`cleanup` 重试指定 ID，`gc --apply` 逐个重试。若曾指定 `--dev` 或 `--admin`，恢复时沿用相同参数。
