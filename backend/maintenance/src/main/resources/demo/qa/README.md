# I03 教学演示数据（QA 会话、附件、引用反馈与额度）

本目录的附件均为合成的教学演示文件，不含个人信息、凭据或业务秘密；它们随维护 JAR 打包，仅由 `maintenance db seed` 上传到配置的私有 `OSS_QA_BUCKET` 对象键。对象键与数据库行均由 `DemoQaSeed` 的确定性 UUID 生成，重跑不会产生重复对象或重复业务行。

## 在线采集与离线重放

`responses.json` 的 7 条成功回答来自本机通过项目问答接口向 `qwen3.8-flash` 发起的一批真实请求。使用本目录的教学附件与主课资料，按课堂场景选取回答。首次提问和重新生成共用一个问题。保留学生、教师两个视角，以及临时附件仍有效时生成、之后因附件失效而归档的历史。

入库前对照原件校订了引用。节问答将模型返回的表格单元格改为实际讨论的讲义第 1 页和温度曲线图，保留 14 时广场 36.4 ℃、林下 31.6 ℃ 的对照。编辑分支摘录实测回答中可由讲义及观测表 B5、C5 核对的两点比较，删去未召回水岸单元格的段落，问题同步缩小到两点。引用编号按每条回答的来源数组从 1 开始。没有收录请求标识、账号、模型内部推理、签名地址或真实账单。

5 个会话的 `generatedTitle` 均由 `qwen3.8-flash` 预先生成。更新演示首轮问答时，用最终入包的 `question` 和 `answer` 构造 `QaSessionTitles.Input`，经正式的 `QaModelCallGateway.title` 调用模型，按 `QaSessionTitles.clean` 清洗后将标题保存到同一条记录。重新生成和编辑分支不采集新标题。

seed 将标题绑定到首问的原始版本，模拟归档和额度耗尽之前已经生成标题的状态。后续失败、编辑和重新生成保留原标题。重跑 seed 不覆盖已存在的会话。

维护 JAR 从类路径读取问答，以本次 seed 生成的资料和文件标识重新绑定引用。生成失败、思考区的教学示例、附件失效、反馈流转和额度窗口是合成场景。执行 seed 无需调用 LLM，首次上传附件和封面仍需 OSS，后续发布索引由 Worker 执行。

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
  - `qa-session:course`：SECTION 入口（课程 0 第二章第一节），历史含一次成功回答（带教学示例、两处资料引用）和一次失败回答（`QA_GENERATION_FAILED`，保留已提交前缀）。
  - `qa-session:branch`：资料入口，同一逻辑问题有编辑版本（`version_no=2`）与重新生成版本（answer `version_no=2`）分支。
  - `qa-session:archived`：DIRECT 入口，绑定过期与缺失对象两条失效附件，`archived_at`/`archive_reason=ATTACHMENT_UNAVAILABLE`，只读可查。
- **课程入口**：另有学生 `field5@example.test` 和教师 `field0@example.test` 各一个本人 COURSE 会话，均含成功回答。前者带讲义引用，可追溯到反馈异议。
- **问答原文**：每个回答恰有一条 `qa_llm_message`，`message_id = answer_version_id`、`source=ASSISTANT_OUTPUT`，已完成/失败均已封存；不调用模型、`model_attempt` 保持 0 行，不产生费用。
- **生成与活动**：`qa_generation` 为终态记录并冻结默认选项；`qa_generation_context` 保存当时上下文顺序；7 个问题版本、8 个回答版本对应 6 个逻辑提问。全部写 `qa_question_activity`，仅 5 个学生提问进入 `student_question_projection`（EDIT/REGENERATE 不新增提问计数）。
- **引用与反馈**：成功回答的 `qa_citation`/`qa_answer_basis` 指向已批准并进入索引流程的课程资料；共 8 条引用。原学生的 3 条引用/回答反馈带 `qa_feedback_evidence`（回答反馈已回复，引用反馈含待处理和处理中各一条），证据指纹与正式域算法一致。第 4 条为 `field5` 的回答反馈，保留证据、处理结论、异议和管理员通知。
- **额度展示**：为 `student`、`field5`、`field0` 分别写入 `account_llm_quota_state` 与 5 小时/7 天两个当前有效窗口（若策略已存在则按其 revision/epoch/限额；否则对齐应用首次引导的 revision=1/epoch=1 与默认限额）。维护配置显式提供 `APP_LLM_QUOTA_*` 时，seed 按与正式引导相同的校验与默认规则初始化 `llm_quota_policy` 及 `llm_quota_policy_change`；未提供时留给应用启动引导。七日窗比五小时窗早 6 小时开启，长窗累计包含短窗用量。按 5 小时／7 天顺序，常规配置下三个账号的目标已用比例分别为 5%／10%、100%／40%、35%／20%。在窗口到期或管理员重置前，`field5` 可查看历史，新生成受五小时限额约束。短窗已用受长窗目标约束，耗尽示例保留全部短窗用量并相应提高长窗累计。只写展示窗口，最近消费时间留空，不写模型调用、预留或计费回执。
- **OSS 对象**：3 个上传对象键位于 `<OSS_PREFIX>/qa/attachment/original/<objectId>`（有效 PDF、有效 PNG、已过期 PDF）；上传前用 HEAD 核对长度与内容类型，已存在相同对象时不重复 PUT。

## 重跑策略与隔离要求

1. 成功 seed 后重跑 `maintenance db seed` 会命中课程存在检查，返回 `No new demo accounts; existing credentials unchanged`，不修改任何业务行、附件元数据、额度窗口或已有凭据清单。
2. 数据库事务失败时整笔回滚所有关系数据（会话、消息、引用、附件元数据、反馈、额度窗口、通知等）；已上传的 OSS 对象保留为孤儿，重跑使用同一确定性对象键并按 HEAD 复用/补齐，不需要清理桶。
3. 只含旧 I02 Demo 的库按发布规程重建后再 seed，不在已有生产 Demo 库上执行删除、篡改或破坏性测试；测试只在隔离环境的新库/隔离 OSS 前缀运行同一份 seed。
