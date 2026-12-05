<!--
Version: 0.1.2
Version-Datetime: 2026-12-05T21:35:00+08:00
-->

# ADR-06 公共运行时契约与模块专用执行适配

| 字段 | 内容 |
|---|---|
| 编号／标题 | ADR-06／公共运行时契约与模块专用执行适配 |
| 协作入口 | [Issue #32](https://github.com/iy88/se-course-project-2/issues/32)／PR #39；[Issue #40](https://github.com/iy88/se-course-project-2/issues/40) 修订执行与投递 |
| 背景 | 多阶段问答和多类后台工作共用原数据库扫描、租约、重试和可靠事件协议，应用自行调度的开销随工作种类增长。 |
| 比较 | A. 保留 PG 轮询和时间租约；B. RabbitMQ + Spring AMQP 与 PG Transactional Outbox；C. 引入单独的任务服务／工作流引擎。 |
| 决定 | 采用 B。模块化单体和业务状态留在 PostgreSQL，公共 Outbox 用 LISTEN/NOTIFY 和启动、重连、低频补偿驱动发布。RabbitMQ Direct/Topic、持久 quorum queue、手动 ACK 与稳定分片提供执行分配；PG 业务回执、执行代次和条件写回隔离迟到。采用 PG 到期 Outbox 延迟投递和 quorum at-least-once DLX。 |
| 理由 | 采用 broker 投递与故障重投，减少阶段调度等待；以同库持久意图保护业务提交和发消息之间的窗口。各模块保留业务任务表、永久唯一键、事务、锁序、状态、幂等和外部副作用规则。 |
| 代价 | 增加单节点原生 RabbitMQ 的运行、磁盘和拓扑管理。运维处理路由、积压、死信及与 PG 的恢复对账。单节点丢盘时依据 PG 对账重建；恢复期间异步处理暂停。 |
| 生效范围 | 替代 #32 的常规 PG 调度领取、租约续期及超时接管。SSE、供应商许可、学习统计同步事务与 #33 恢复 ledger 保留，具体见[异步任务与可靠事件](../../detailed-design/key-designs/异步任务与可靠事件.md)。 |
| 验证 | [TC-RUN](../../test-cases/公共运行时与资源.md) 和各模块验收在实现后执行；版本补丁、资源数值与容量按目标环境实测登记。 |
| 确认 | 2026-12-05 按 Issue #40 与袁尚峰指示确定，作为 DB-01 架构修订。 |
