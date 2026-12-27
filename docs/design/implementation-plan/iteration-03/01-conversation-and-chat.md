# I03-01 会话、历史及问答工作区

负责人：金婉怡 @GALAXY-JIN；负责后端 QA 会话域及前端整体工作区。交付 QA-01/02/04/05/06/07/09/13，不写 QA-03 服务端、模型任务/增量仓储、资料读取或反馈/额度表。依赖 [公共契约](00-public-contract.md)、[端口](cross-slice-contracts.md)、[UI](qa-ui-design.md)。

## 实施顺序与独立输入

1. qa_session/question/answer/activity 与消息附件绑定、反馈证据相关迁移（qa_generation_context 归03），回答原文/思考只通过唯一 raw message 指针（`thinking:string|null`、`content:string`）保存。本人历史稳定分页、入口授权、空会话不列；Fake SourceAccess。
2. 受理三操作、版本树/分支/活动指针、固定路径、请求重放及单活动槽；按 D1 区分首次新选失效附件（仅拒绝本次输入、不归档）与历史依赖失效（整会话归档，含目标旧附件及实际送入依据），清空/替换附件和残留缓存不得绕过，未知 503 不归档。调用 Fake GenerationIntake/EventPort/BudgetPrecheck/DependencyAccess/AnswerBasisReader，真实 PG 验证事务和行锁；实现 QaMutationPort/ReadPort/raw reader。
3. 删除与归档、反馈绑定/受限读证据，Fake 02/04；验证整会话/祖先删除、已删 target、跨 session FK、反馈与删除竞争。
4. 问答 UI：history/header/message list/composer/branch/edit/delete/read-only renderer；Fake 02/04 props 及同源 QA v3 fixture；Fetch 订阅增量 SSE，按连接代次排除旧回调，重连用 `sync` 核对水位，落后时用 QA-05 补页；解析 `thinking/content` 唯一原文、delta `{channel,textAppend}`、来源增删变化与稀疏 ordinal，思考缺失隐藏而不是造摘要；不把 assistant-ui 当权威历史。共用 Markdown、动态行高、键盘/移动。
5. 上下文圆环、Token 投影（消费 03），挂载 02/04 组件，不改 shared router/AppShell；03 按共享 props 一次接线。

QA-02 写入事务仅在 PostgreSQL 死锁（`40P01`）或序列化冲突（`40001`）且已确认回滚时重试一次。再次尝试前重新读取计划和探测依赖。重试耗尽或等待中断时返回 503 `TRANSACTION_RETRY_EXHAUSTED`。浏览器重发同一请求复用原 requestId。QA-14 由工作区在创建会话前请求，返回配置摘要、生成选项和附件限制；首次发送或上传才申请会话 ID。

## 独立验收

真实 PG 两连接：同 requestId 同负载只一条，异负载 409；不同请求竞争单槽；旧路径 ASK 同步后不重发，仅确认漏看问答时提示；EDIT/REGENERATE 同级、父链、失败正文/思考前缀保留但不进下一轮供模；删除/归档与受理/反馈互斥、事务回滚无事件；跨用户/待批教师/管理员本人权限；历史依赖失效/附件过期归档而首次新选失效附件仅拒绝本次输入、未知 503 不归档。前端 fixture 验证新会话、历史列表分页、会话内按轮上翻、旧页与用量事件乱序、版本导航、旧 snapshot 丢弃、delta 缺口重连、双通道、空思考、跨帧 cite、稀疏编号、失败保留、附件忙/额度拒绝/超限/只读、移动端和长历史滚动。提交运行证据；03 真流及 02/04 真端口在 05 复验。
