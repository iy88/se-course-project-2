# 教学问答、练习与模型回执

本目录与 [课程内容](../academy/) 配套。课程正文、讲义、习题和临时附件均为教学示例。原始课件不随维护工具发布，也不作为问答附件发送。先在独立环境中用正式 API、Worker、Scheduler 和示例账号在线采集，随后在新库由 `maintenance db seed` 离线恢复。重放不调用模型，上传原件和发布索引仍需要私有 OSS 及正常运行的后台服务。

## 在线采集与离线重放

| 用途 | 成功调用数 | 模型 |
|---|---:|---|
| 课程、资料索引 | 31 + 27 | qwen3.7-text-embedding-flash，1024 维 |
| 问答查询向量化、重排 | 16 + 10 | qwen3.7-text-embedding-flash、qwen3.7-text-rerank |
| 查询规划、生成、标题 | 2 + 10 + 7 | qwen3.8-flash |

`capture.json` 保留 103 次成功请求的供应商请求 ID、实测用量、费用依据、消息顺序、流事件和教学业务记录。账号映射为逻辑名称，时间使用相对微秒。移除许可引用及运行实例信息，不携带密钥、凭据或签名下载地址。需要更新语料或生成结果时，在获准的隔离范围重走正式调用，检查关联关系与脱敏结果。不得用本地编号补填供应商请求 ID。

`vectors.json.gz` 保存课程 478 块和资料 208 块。维护工具按发布候选重新绑定内容 ID 与摘要。Worker 核对分块键、文本、向量模型和维度，复用向量写入 Elasticsearch，核验后按正式流程发布。练习不会成为索引分块。修改语料、分块或模型后需要重新采集匹配的快照。

### 运行资源与回放包

`replay-inputs.json` 按正文、资料、问答附件分别记录离线包输入摘要。`python3 quality/check_resources.py` 在仓库根目录读取课程目录引用的正文与封面，核对回放输入，另查应用图标和实验文本。仅修改这些输入不触发应用全量构建。内容变更后先核对影响范围，更新有关的向量与实际回执，再执行 `python3 quality/check_resources.py --record` 随回放包提交摘要。单独改写摘要无法更新离线向量或模型回执。

### 核验

在专用空库、独立对象前缀中执行 seed 并启动应用。8 门公开课程与 25 份可用资料应各有通过核验的索引，作废的历史尝试不计入当前索引。未发生新调用时，后台处理前后的模型记录总数应相同。按用途核对非空供应商请求 ID 和回执用量。

```sql
SELECT purpose, count(*) AS attempts,
       count(NULLIF(btrim(provider_request_id), '')) AS provider_ids,
       sum(tokens_in) AS input_tokens, sum(tokens_out) AS output_tokens
FROM public.model_attempt
GROUP BY purpose ORDER BY purpose;
```

## 演示附件

| 文件 | 类型 | 用途 |
| --- | --- | --- |
| `heat-island-notes.pdf` | `application/pdf`，单页可提取文本 | 有效临时附件，绑定到学生从「数学期望与平方损失」小节发起的会话首问，可签名打开并用于回答 |
| `observation-chart.png` | `image/png`，640×360 | 有效临时图片附件，与 PDF 绑定到同一问题，形成文档/图片组合 |
| `expired-notice.pdf` | `application/pdf` | 过期元数据对应的真实对象：对象仍上传但 `expires_at` 已过，应用按过期拒绝打开 |

另有一条失效附件元数据 `qa-demo-missing-handout.pdf`：对象状态为 `DELETED`、`qa_attachment.object_missing_at` 已设置且不向 OSS 上传，用于验证原件缺失与不可用展示。

## 演示路径

- `student@example.test` 有五个会话。小节入口的首问同时带 PDF 和图片，追问沿用前文。资料入口保留编辑、重新生成和分支。独立问答带过期与缺失附件，归档后只读。两个练习会话分别针对《概率论基础》的课程练习整卷和「全概率公式与贝叶斯推断」小节练习的第 1 题。
- `field0@example.test` 与 `field5@example.test` 各有一个课程入口会话。后者的回答反馈保留处理结果、异议及通知，另有三条学生反馈覆盖回答和两处实际引用。
- 共 7 个会话、8 个逻辑问题、9 个问题版本、10 个回答版本、7 个标题。编辑与重新生成不新增逻辑提问。7 次学生提问进入学习投影。13 条引用及 13 条回答依据按采集时的资料版本回放。
- 45 条已结算问答预留对应查询、规划、重排、生成和标题。三个账号的 5 小时、7 天窗口分别统计同一批调用，不能相加。页面用两位小数展示 credits，原始计量精度保留。
- 3 个实际上传的附件对象位于 `<OSS_PREFIX>/qa/attachment/original/<objectId>`，包括已过期的 PDF。缺失对象只保留元数据。

## 重跑策略与隔离要求

1. 成功 seed 后重跑 `maintenance db seed` 会命中课程存在检查，返回 `No new demo accounts; existing credentials unchanged`，不修改任何业务行、附件元数据、额度窗口或已有凭据清单。
2. 数据库事务失败时整笔回滚所有关系数据（会话、消息、引用、附件元数据、反馈、额度窗口、通知等）；已上传的 OSS 对象保留为孤儿，重跑使用同一确定性对象键并按 HEAD 复用/补齐，不需要清理桶。
3. 已有旧版结构的演示库按发布规程重建后再 seed，不在已有生产 Demo 库上执行删除、篡改或破坏性测试；测试只在隔离环境的新库/隔离 OSS 前缀运行同一份 seed。
