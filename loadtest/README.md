<!--
Version: 0.1.11
Version-Datetime: 2026-12-27T16:49:30+08:00
-->

# Project2 接口与异步链路压测

从仓库根进入 `loadtest/`。Rust 控制器管理环境、进程和清理，独立的 Rust 驱动只拿本轮学生账号，通过 HTTP、Session、CSRF 和 SSE 访问 API。测试专用 Java 入口复用已有的 maintenance 初始化、教学 seed 和 Spring 应用。所有测试类与模型资源都在此目录，生产构建不包含这些文件。

[最新压测报告](../docs/design/evidence/loadtest/测试报告.md) · [性能汇总](../docs/design/evidence/本地性能验证.md)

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
```

`test` 执行两套 Rust 测试和 Java 环境、回放测试。`build` 构建发布版。两者均通过 Maven 打包后端依赖并跳过后端业务测试。应用代码、压测代码更新后重新构建，运行过程中不要替换构建产物。

`cli` 的相对路径以本目录为准，默认读取 `../backend/.env.dev` 和 `.env.admin`。在单独的 Git worktree 中可以直接指定主工作区配置，无需复制文件。

```sh
./cli --dev ../../project2/backend/.env.dev --admin ../../project2/loadtest/.env.admin preflight
```

## 单机验收

构建、预检通过后，使用正式应用的模型准入与消费者参数启动一次隔离验收。测试使用原速模型回放，不调用线上模型。

基础验收使用以下命令。

```sh
./cli run --suite acceptance
```

需要额外检查连接池、队列、SSE 投递和发送分段时，使用以下命令。两种模式使用相同的账号数、六档计划、应用参数和回放速度。每次执行都会创建独立环境。

```sh
./cli run --suite acceptance --model-study e-combined
```

驱动、两个 API、两个 Worker、一个 Scheduler 与本地中间件共用一台机器。HTTP 直连回环地址，模型按原速离线回放。账号准备使用同一来源 IP，隔离进程的入口与登录 IP 限额各设为 500。先串行完成 500 个学生的登录与课程定位，任何一个失败均停止验收。登录不在吞吐统计内。只改压测子进程参数，不写部署配置。

| 参数 | 取值 |
|---|---|
| API / Worker / Scheduler 单实例数据库连接池上限 | 16 / 22 / 8，合计 84 |
| 单实例堆上限与 ActiveProcessorCount | 1,024 / 1,792 / 768 MiB，4 / 5 / 2 |
| 单个 API 同时读取 SSE 的任务数 | 2 |
| 问答分片数 / 每路 Outbox 批量 | 1 / 40 |
| 每 Worker 的编排、超时、查询向量、重排和完成回执 | 每条队列 2 个消费者，预取 1 |
| 每 Worker 的 `model.generate` / `qa.title` | 8 / 1 个消费者，预取 1 |
| 发送窗口 | `MODEL_SEND_WINDOW_MS`、`RERANK_SEND_WINDOW_MS`、`EMBEDDING_SEND_WINDOW_MS` 各 5,000 毫秒 |
| 生成（规划、正文、标题共享） | 每分钟 5,000,000 Token，最多 16 个在途，其中标题最多 1 个 |
| 重排 | 每分钟 2,400 次、7,200,000 Token，最多 8 个在途 |
| 向量 | 每分钟 6,000 次、5,000,000 字节 UTF-8 输入，最多 16 个在途 |

三路准入由各实例共享。生成按 Token 和并发准入，保留供应商 429 退避。连接、首响应、流空闲、执行租约分别为 15、120、90、60 秒。验收限制一次模型尝试，最大输出 131,072 Token。[开发样例](../backend/.env.dev.example)和[生产样例](../backend/.env.prod.example)按实际入口流量配置登录限额，模型在安全重试条件下最多尝试两次。

| 阶段 | 场景 | 普通用户 | 问答用户 | 发压秒数 | 用途 |
|---|---|---:|---:|---:|---|
| P-00 | 预热 | 50 | 10 | 20 | 单独统计 |
| P-01 | 普通 | 300 | 0 | 60 | 必测达标 |
| P-02 | 核心混合 | 100 | 20 | 120 | 必测达标 |
| P-03 | 进阶混合 | 200 | 40 | 90 | 进阶目标 |
| P-04 | 集中问答 | 0 | 30 | 60 | 必测达标 |
| P-07 | 降压恢复 | 100 | 20 | 40 | 按 P-02 判定 |

驱动按教学目录的完整课名搜索，在返回的列表中定位同名课程。缺少该课程会导致准备或操作失败。各阶段复用账号和已累积数据，限流窗口可能跨阶段。每名用户在同一档内固定执行一种操作，闭环连续发压，问答与普通用户均分布在两个 API 上。每 100 名普通用户中，搜索 20 人，阅读 25 人，历史、通知、统计、推荐各 10 人，课程网络、章节网络、节点检索各 5 人。问答每连接最多 8 轮，各阶段结束等待在途操作完成并释放会话。

六档共发压 390 秒。P-01、P-02、P-04、P-07 必须逐档达标。P-03 单独报告，任一档出现 HTTP 5xx 或一致性错误均令整轮失败。驱动最多用 565 秒。从预热到排空、停服和审计结束不得超过 600 秒，初始化、发布、登录及资源回收另计。

逐档门槛见[质量要求 §6.4](../docs/requirements/06-质量要求.md#64-系统总体性能)。`report.json` 的 `plan` 列出计划，`phases` 记录各档完成情况。吞吐只计发压窗口内完成的成功场景（`window_successes`）。成功率计入收尾，时延分位数仅取对应的成功样本。问答受理时延参与判定，首段正文和完整回答时延用于诊断。

## 验收核对

1. 核对 `run.json` 中的启动参数，查看 `acceptance.json` 中的 `failed_checks`。进一步检查 `budget.json` 的耗时、`drain.json` 的排空状态、`audit.json` 的额度审计和 `status.json` 的运行与清理结果。
2. `outbox.jsonl` 每约 5 秒记录各路由待发、到期、最老到期等待、确认和重试。总待发包含未来定时任务。`qa_stages` 记录阶段及模型任务状态与最老在途年龄，`qa_titles` 记录未完成标题数及最老等待时间。
3. `qa-diagnostics.json` 记录阶段结果、阶段创建至首次发送和最后一次回执的耗时、首轮成功回答的标题状态及写回耗时。`qa-audit.json` 汇总两个 Worker 的准入统计，核对每个成功首轮恰有一次标题发送、可对应的成功回执和正确的会话写回。缺报告、少写、重发、未完成均失败。`waited` 按等待过的调用计数，同一调用可经历多种 `wait.*` 原因，不能直接相加。`wait_ms` 是各调用等待时间之和。控制器还核对逐次费用和账号的五小时、七日窗口。
4. [回执核对规则](../docs/design/detailed-design/key-designs/接口与异步链路压测.md#单机混合验收)按启动前保存的调用 ID 区分教学种子历史索引，其他成功调用须有回放回执。排空导出失败直接计入验收失败。只分享脱敏统计。

基础验收保留准入、应用内发送计时、进程、Outbox、问答、标题和额度核对。启用附加观测后，`study-profile-worker-*.json` 保存两个 Worker 的 19 项生效值。`study-dispatch-*.json` 按进程、模型用途和出站结果保存许可窗口与分段耗时，单位为微秒。按用途和结果分别核对实际许可窗口、总数和是否截断，合并同一分段的原始样本后计算分位数。确认、过期和拒绝分开统计，不对各进程的分位数取平均。成功样本须有提交后的 Redis 复核记录和正的窗口余量。`study-audit.json` 还核对学生调用的发送截止、许可失效时间、账号预留和发送记录。

## 隔离、报告与恢复

每轮使用随机 16 位十六进制 ID。管理凭据仅由环境工具使用，不注入应用。控制器在权限为 0700 的 `var/<id>/` 下生成独立的 `.env.loadtest` 与测试账号清单。开发配置保持不变。

| 服务 | 本轮范围 |
| --- | --- |
| PostgreSQL | 独立的 `p2lt_<id>` 库、owner 和 app 角色 |
| RabbitMQ | 独立的 `/p2lt_<id>` vhost、发布者和消费者账号，沿用现有拓扑初始化 |
| Elasticsearch | 独立角色、用户及 `rag-chunks-glt-<id>-` 索引前缀 |
| Redis | `p2lt_<id>:` 命名空间，按归属标记核对后删除 |
| OSS | 两个桶内的 `project2-loadtest/<id>/` 前缀 |

`run.json` 记录拓扑和回放摘要。`publication.json` 与 `drain.json` 记录课程、资料、索引、待发消息与 QA 任务。对已终态回答尚未到期的超时检查单独计数，其他待发消息和未结束的回答、标题仍须排空。`processes.jsonl` 在系统允许时记录各服务进程的 CPU 和 RSS。`model-attempts.json` 汇总受检调用及回放回执。`report.json` 给出准备、预热、测量、错误分类和延迟。`status.json` 分别记录本次运行和清理结果。

正常退出、门禁失败和可处理的中断都会尝试停止进程并回收资源。回收后删除本轮环境和账号文件，写入 `cleanup.ok`。强制杀进程、服务断连或归属不匹配时，保留现场并使用相同的开发及管理配置恢复。不要手工删掉未完成清理的目录，也不要分享整个运行目录或归属文件。

```sh
./cli gc
./cli cleanup "$RUN_ID"
```

将 `RUN_ID` 设为要恢复的轮次 ID。`gc` 默认只列出有归属记录、未完成且未被占用的轮次。`cleanup` 重试指定 ID。若曾指定 `--dev` 或 `--admin`，恢复时沿用相同参数。
