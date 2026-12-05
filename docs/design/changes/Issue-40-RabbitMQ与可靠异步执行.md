<!--
Version: 0.1.1
Version-Datetime: 2026-12-05T21:54:12+08:00
-->

# Issue #40 RabbitMQ 与可靠异步执行

2026-12-05，按 [Issue #40](https://github.com/iy88/se-course-project-2/issues/40) 和袁尚峰指示修订 DB-01 的 [ADR-06](../decisions/adr/ADR-06-公共运行时与模块专用执行适配.md)。确定 RabbitMQ 4.4 系列（初始 4.4.1）、Spring AMQP、PG Transactional Outbox 与提交后 NOTIFY、专用 PG 会话选主、持久 quorum queue、分片单活动消费者、手动 ACK、PG 延迟投递和至少一次死信转发。常规业务任务由 MQ 投递；PostgreSQL 保存业务和恢复事实。协议与接口见[公共异步设计](../detailed-design/key-designs/异步任务与可靠事件.md)及[公共运行时](../detailed-design/interfaces/公共运行时.md)。

| 同步位置 | 核对范围 |
|---|---|
| [设计基线与架构](../基线索引.md) | 基线版、讨论稿、决策索引、技术选型、总体／协作／数据／部署／质量与应用边界 |
| [共享契约](../../接口与关键设计说明书.md) | COM-EVT、COM-TASK、Outbox 数据、事务与锁序、配置、观测、受控重投、共享工程入口和标识 |
| [TASK-001](../tasks/TASK-001-问答与技术验证及发布存储.md) | Model、QA、索引恢复、OSS、SSE、表设计、CI/CD 和模型预算边界 |
| [TASK-002](../tasks/TASK-002-账号教师资格与公共工程骨架.md) | A-17、独立身份订阅、邮箱轮次、Session 撤销清理和公共工程 |
| [TASK-003](../tasks/TASK-003-课程与共享资料.md) ／ [TASK-004](../tasks/TASK-004-反馈与学习统计.md) | 课程搜索投影、提取和派生修复、资料清理、资格交接、站内通知和同步统计 |
| [运行与部署](../运行与部署说明.md) | Linux/macOS 原生单节点、vhost 与权限、启动／降级／优雅停机、#33 恢复闸门与 #34 消息安全 |
| [分阶段计划](../../分阶段实现与测试计划.md) ／ [TC-RUN](../test-cases/公共运行时与资源.md) | 依赖和准入、各包故障判据、性能与目标环境验收；#31 的 SSE 继续按 ADR-05 验证 |

按 [PR #41 评审](https://github.com/iy88/se-course-project-2/pull/41#issuecomment-7438887281) 对齐 COM-COST-02／03／05、Q-02 和 TC-QM-19。常规释放凭未发送或未计费的证据，恢复释放随失败终态提交。回执和维护对账共用终态后的诊断约束。

本轮为架构与契约设计。开发后执行目标环境测试并登记补丁版、分片数、负载与时限定标、恢复实测和实际阶段准入。
