# I03-01 会话、历史及问答工作区

负责人：金婉怡 @GALAXY-JIN；负责后端 QA 会话域及前端整体工作区。交付 QA-01/02/04/05/06/07/09/13，不写 QA-03 服务端、模型任务/增量仓储、资料读取或反馈/额度表。依赖 [公共契约](00-public-contract.md)、[端口](cross-slice-contracts.md)、[UI](qa-ui-design.md)。

## 实施顺序与独立输入

1. qa_session/question/answer/activity/context ownership 相关迁移（实际 qa_generation_context 归03），本人历史稳定分页、入口授权、空会话不列；Fake SourceAccess。
2. 受理三操作、版本树/分支/活动指针、固定路径、请求重放及单活动槽；调用 Fake GenerationIntake/EventPort/BudgetPrecheck/DependencyAccess，真实 PG 验证事务和行锁；实现 QaMutationPort/ReadPort。
3. 删除与归档、反馈绑定/受限读证据，Fake 02/04；验证整会话/祖先删除、已删 target、跨 session FK、反馈与删除竞争。
4. 问答 UI：history/header/message list/composer/branch/edit/delete/read-only renderer；Fake 02/04 props 及同源 QA fixture；使用 Fetch SSE parser、连接代次、游标/快照、增量、断线重连；不把 assistant-ui 当权威历史。共用 Markdown、动态行高、键盘/移动。
5. 上下文圆环、Token 投影（消费 03），挂载 02/04 组件，不改 shared router/AppShell；03 按共享 props 一次接线。

## 独立验收

真实 PG 两连接：同 requestId 同负载只一条，异负载 409；不同请求竞争单槽；旧路径 ASK 更新提示不重发；EDIT/REGENERATE 同级、父链、失败内容不进下一轮；删除/归档与受理/反馈互斥、事务回滚无事件；跨用户/待批教师/管理员本人权限；引用失效/附件过期归档而未知 503。前端 fixture 验证新会话、历史分页、版本导航、旧 snapshot 丢弃、delta 缺口重连、失败保留、附件忙/额度拒绝/超限/只读、移动端和长历史滚动。提交运行截图与后端证据；03 真流及 02/04 真端口在 05 复验。
