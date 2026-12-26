# 问答提示与上下文模板

生产问答通过 JMustache 编译本目录的 UTF-8 资源。修改措辞、标点、换行或字段排列，直接编辑对应文件即可。打包并重启 API 和 Worker 后生效。保留 LF，尤其是历史消息之间的边界。已封存的消息按原文回放。

| 环节 | 入口与字段 | 编辑时的约束 |
|---|---|---|
| 生成 | [系统规则](generation/system.mustache)、[仅附件](generation/attachment-only.mustache) | 两份静态文本分开维护，后者仅用于附件路径 |
| 查询规划 | [规划](retrieval/plan.mustache) 的 `maxSubqueries` | 输出必须能被查询规划器解析。评估脚本也读取此文件 |
| 练习检索 | [用户问题与主题](retrieval/practice-query.mustache) 的 `question`、`topic` | 仅检索使用扩展问题，学生消息保持原文 |
| 重排 | [候选文档](retrieval/rerank-document.mustache) 的 `title`、`text` | 一份候选对应一段文本，顺序与候选 ID 一致 |
| 会话标题 | [系统规则](title/system.mustache)、[首轮内容](title/turn.mustache) 的 `question`、`answer` | 只使用已完成的首轮问答 |
| 练习题 | [题目](context/practice.mustache) 的 `questions`、`number`、`stem`、`options` | 题号从 1 起，选项使用 `label`、`text`。输入对象没有答案和学生选择 |
| 入口 | [来源](context/origin.mustache) 的 `kind`、`courseTitle`、`sectionTitle`、`materialTitle`、`intro`、`practice` | 练习题文本作为字段值在此处转义一次 |
| 检索依据 | [正文和资料](context/rag.mustache) 的 `sections`、`entries`、`allowed`、`example`、`missing` 及可用性标志 | 章节正文不分配资料引文号，弱相关、无依据和部分缺失各自有提示 |
| 附件 | [附件与提示](context/attachments.mustache) 的 `attachments`、`notices` | 序号、文件名、媒体类型、提取文本、图片序号与实际发送对象对应 |
| 消息 | [外层结构](context/message.mustache) 的 `version`、`origin`、`rag`、`attachments` | 只拼接已渲染的内部片段。不要直接加入外部输入 |

`{{name}}` 取字段，`{{#items}}…{{/items}}` 处理条件或列表，`{{^available}}…{{/available}}` 处理反向条件。模板不读实体、凭据、请求对象或任意文件。入口、资料和附件中的动态 XML 字段统一转义。禁止三重大括号、取消转义、变更分隔符和模板包含。模板空缺或语法错误会阻止正常渲染。

新增字段时同时修改 `qa.prompt` 下的 `QaPrompts` 或 `ContextPrompts`。新增文件在 `PromptTemplate` 登记，指定转义与结尾换行规则。资源内容计入生成配置摘要。权限、检索范围、预算、裁剪、历史选择和引用校验仍由对应业务模块决定。

评审时对照发送给供应商的消息顺序、逐轮前缀、XML 转义和引用编号。调整查询或上下文后，旧演示采集只能说明旧输入的结果。需要演示新结果时，重新走隔离采集和脱敏重放流程。

压测专用的合成输入与回放文本见仓库的 `loadtest/resources/prompts/`。两套独立 RAG 实验使用各自 `server/src/main/resources/prompts/` 下的 Spring AI 模板。实验基准问题位于 `experiments/rag-mvp/benchmark/question.txt`。
