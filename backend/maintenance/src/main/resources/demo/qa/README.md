# I03 教学演示数据（QA 会话、附件、引用反馈与额度）

本目录的附件均为合成的教学演示文件，不含个人信息、凭据或业务秘密；它们随维护 JAR 打包，仅由 `maintenance db seed` 上传到配置的私有 `OSS_QA_BUCKET` 对象键。对象键与数据库行均由 `DemoQaSeed` 的确定性 UUID 生成，重跑不会产生重复对象或重复业务行。

## 在线采集与离线重放

在专用空库中用正式 API、Worker、Scheduler 和教学附件完成一次在线采集。课程和资料先走正常发布、向量化与索引核验。随后以学生和教师身份提问，覆盖章节首问和追问、资料首问及重新生成和编辑、两个课程入口，以及临时附件有效时的直接提问。编辑与追问开启查询改写。标题由首轮完成后的正式标题任务生成。

| 采集内容 | 成功调用数 | 重放依据 |
| --- | ---: | --- |
| 课程与资料向量化 | 43 + 11 | 52 个发布候选共 239 个分块，使用 qwen3.7-text-embedding-flash，1024 维 |
| 问答查询向量化与重排 | 13 + 8 | 查询调用、重排调用和生成阶段记录 |
| 查询规划、回答和标题 | 2 + 8 + 5 | qwen3.8-flash 的实际输入输出、回执和流事件 |

`capture.json` 保存 90 条成功调用和关联业务行，覆盖 5 个会话的 8 条成功回答。失败回放由独立测试覆盖。采集账号替换为逻辑名称，实例标识改为演示标识，时间保存为相对微秒，移除供应商请求标识与许可引用。仅保留入选会话及其完整调用链。用量和费用按这些调用各自的回执统计，保留模型原答、返回的思考内容和实际引用。附件过期、原件缺失、反馈处理与异议属于后续教学场景。素材不含登录凭据、签名地址或对象访问密钥。

`vectors.json.gz` 保存 PostgreSQL 分块快照。维护工具按本次发布候选重新绑定内容 ID 与输入摘要。Worker 复核分块键和文本，复用向量写入 Elasticsearch，正常生成发布回执。重放时保持教学内容、分块规则、向量模型与维数一致。更改这些输入需重新采集匹配的素材。OSS 上传和索引服务仍需可用。

### 验证方法

用新库和隔离 OSS 前缀执行 `maintenance db seed`，再启动后台角色。核验 52 个索引均为 VERIFIED，启动前后模型调用总数保持 90。执行下列查询核对每种用途的实际输入与输出。向量化、重排没有生成输出，保持空值。

```sql
SELECT purpose, count(*), sum(tokens_in), sum(tokens_out)
FROM public.model_attempt
GROUP BY purpose ORDER BY purpose;
```

回答下方汇总本轮所有已出站调用，排除独立标题。章节追问的累计输入为 6400 个 Token，其中最终生成输入为 1948 个，缓存命中的 1024 个已包含在输入中。圆环只取分支末次成功生成的回执。章节追问关闭思考，输入加输出为 1948 + 125，显示 2073 / 1000000。资料会话的编辑分支关闭思考，占用 872 个 Token。原回答和重新生成版本开启思考，扣除思考用量后分别为 883 − 229 = 654 和 751 − 130 = 621 个 Token。重放前校验章节追问的消息前缀、上一轮回答和图片对象及位置。

## 演示附件

| 文件 | 类型 | 用途 |
| --- | --- | --- |
| `heat-island-notes.pdf` | `application/pdf`，单页可提取文本 | 有效临时附件，绑定到学生课程会话的第一个问题，可签名打开并用于回答 |
| `observation-chart.png` | `image/png`，640×360 | 有效临时图片附件，与 PDF 绑定到同一问题，形成文档/图片组合 |
| `expired-notice.pdf` | `application/pdf` | 过期元数据对应的真实对象：对象仍上传但 `expires_at` 已过，应用按过期拒绝打开 |

另有一条失效附件元数据 `qa-demo-missing-handout.pdf`：对象状态为 `DELETED`、`qa_attachment.object_missing_at` 已设置且不向 OSS 上传，用于验证原件缺失与不可用展示。

## seed 可复验对象

数据库使用逻辑键经 `UUID.nameUUIDFromBytes("project2.demo:" + key)` 得到稳定 ID；运维可在隔离环境用只读 SQL 核对：

- **本人会话（共 5 个，其中以下 3 个归属 `student@example.test`）**
  - `qa-session:course`：SECTION 入口（课程 0 第二章第一节），首问带两份临时附件，引用定位到观测表第 1 张工作表的 B10 和 C5。追问只引用 C5。B10 是观测条件说明。核对 14:00 的气温时，请查看原表 B5（广场 36.4 ℃）和 C5（林下 31.6 ℃）。
  - `qa-session:branch`：资料入口，同一逻辑问题有编辑版本（`version_no=2`）与重新生成版本（answer `version_no=2`）分支。
  - `qa-session:archived`：DIRECT 入口，绑定过期与缺失对象两条失效附件，`archived_at`/`archive_reason=ATTACHMENT_UNAVAILABLE`，只读可查。
- **课程入口**：另有学生 `field5@example.test` 和教师 `field0@example.test` 各一个本人 COURSE 会话，均含成功回答。前者带讲义引用，可追溯到反馈异议。
- **问答原文**：每个回答恰有一条 `qa_llm_message`，`message_id = answer_version_id`、`source=ASSISTANT_OUTPUT`，8 条回答均已封存。
- **生成与活动**：`qa_generation` 为终态记录并冻结各轮实际选项；`qa_generation_context` 保存当时上下文顺序；7 个问题版本、8 个回答版本对应 6 个逻辑提问。全部写 `qa_question_activity`，仅 5 个学生提问进入 `student_question_projection`（EDIT/REGENERATE 不新增提问计数）。
- **引用与反馈**：采集数据含 7 条引用记录（`qa_citation`）和 6 条回答与资料版本的关联记录（`qa_answer_basis`）。同一回答可以引用同一资料版本的多个位置。原学生的 3 条引用/回答反馈带 `qa_feedback_evidence`（回答反馈已回复，引用反馈含待处理和处理中各一条），证据指纹与正式域算法一致。第 4 条为 `field5` 的回答反馈，保留证据、处理结论、异议和管理员通知。
- **额度展示**：按 36 条已结算的问答预留记录核对 5 小时和 7 天窗口，包含查询向量化 13 次、重排 8 次、查询规划 2 次、回答生成 8 次和标题生成 5 次。限额按目标环境策略绑定，两个窗口包含同一批调用，不能相加。没有预置的额度耗尽账号。
- **OSS 对象**：3 个上传对象键位于 `<OSS_PREFIX>/qa/attachment/original/<objectId>`（有效 PDF、有效 PNG、已过期 PDF）；上传前用 HEAD 核对长度与内容类型，已存在相同对象时不重复 PUT。

## 重跑策略与隔离要求

1. 成功 seed 后重跑 `maintenance db seed` 会命中课程存在检查，返回 `No new demo accounts; existing credentials unchanged`，不修改任何业务行、附件元数据、额度窗口或已有凭据清单。
2. 数据库事务失败时整笔回滚所有关系数据（会话、消息、引用、附件元数据、反馈、额度窗口、通知等）；已上传的 OSS 对象保留为孤儿，重跑使用同一确定性对象键并按 HEAD 复用/补齐，不需要清理桶。
3. 只含旧 I02 Demo 的库按发布规程重建后再 seed，不在已有生产 Demo 库上执行删除、篡改或破坏性测试；测试只在隔离环境的新库/隔离 OSS 前缀运行同一份 seed。
