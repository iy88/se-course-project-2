<!--
Version: 0.1.10
Version-Datetime: 2026-12-26T19:54:10+08:00
-->

# TASK-001 问答与技术验证及发布存储

| 字段 | 任务约定 |
|---|---|
| 负责人／决定权 | 袁尚峰负责问答与历史、LLM／RAG 验证、OSS 对象层与 CI/CD 的全部设计决定。 |
| 阶段与追踪 | D0，FR-04—06，工程交付及文件存储约束见 ADR-01。交付类型为详细设计。实验依据见 [Q-01](../decisions/questions/Q-01-LLM与RAG选型.md)。 |
| 目标 | 形成可供资料、反馈和前端对接的问答契约，登记 Q-01 选型结论与剩余验证，交付 OSS 与 CI/CD 设计。 |
| 输入基线 | [RB-01](../../requirements/08-基线与人机协作.md)、[架构讨论稿](../../软件架构设计方案_讨论稿.md)及[公共契约清单](../detailed-design/03-公共契约交付清单.md)。合并版本见本表的分支与 PR 记录。 |
| 独立设计输入 | 使用公共清单里的资料状态、身份及构建入口样例。用自建课程资料验证 Q-01，流水线可引用逻辑入口，OSS 用假回执描述边界。 |
| 交界归属 | 负责切片及关联图像索引、RAG、会话附件、问答产生的学习活动和 LLM 原始调用记录。资料提取和检索资格由张新悦定义，袁尚峰负责问答侧消费。 |
| 事务、权限与幂等 | 同一会话生成中拒绝并行提交；整会话软删拒绝活动生成，消息软删不得影响其锁定上下文；自动重试仅新增调用记录，手动重试沿用重新生成；资料当前可用性与历史引用分别判断。OSS 对象关联须反映实际上传结果。覆盖率缺报告或任一门槛未达时应阻止合并。 |
| 变更评审触发条件 | SSE、版本关联、模型或索引选型、OSS 对象契约、门禁口径或发布迁移顺序变化。 |
| 分支与 PR | `docs/task-001-detailed-design` 经 [PR #16](https://github.com/iy88/se-course-project-2/pull/16) 合入主线，合并提交 `dc80648e`。 |
| 协作入口与状态 | [Issue #11](https://github.com/iy88/se-course-project-2/issues/11)、[Issue #33](https://github.com/iy88/se-course-project-2/issues/33)。既有设计草案以 `08ec936` 为初始输入；Elasticsearch 统一检索调整见 [ADR-03](../decisions/adr/ADR-03-应用内RAG编排与模型服务适配.md) 和 [Elasticsearch 检索投影与恢复](../detailed-design/key-designs/Elasticsearch检索投影与恢复.md)。 |

## 交付范围

本卡仅限 D0 详细设计。交付设计文档、流程或状态图、接口、数据与表设计、测试设计及评审记录。表设计包含本包的数据归属、字段、键、约束、读写事务、索引与迁移验证。张新悦负责资料设计，金婉怡负责身份设计，孙含佳负责反馈状态及统计聚合设计。业务代码、实际迁移脚本、CI 配置与部署脚本、云资源开通和环境发布均在实现阶段另行安排。

在本包范围内使用[关键设计模板](../detailed-design/key-designs/模板.md)和[接口模板](../detailed-design/interfaces/模板.md)。涉及其他工作包时按公共契约清单引用输入，用本包样例完成设计。

| 批次内容 | 交付及范围 |
|---|---|
| 问答与历史 | 在关键设计与接口目录交付检索、SSE、上下文、问题／回答版本、引用、失败重试、历史访问和有限保留设计。覆盖后台生成、快照恢复、多标签页同步、消息版本校验、唯一原文 `thinking:string\|null`/`content:string`、模型思考折叠与 Markdown 交互。按 I03 公共契约 D2 保存供应商返回的正文和思考原文。模型未返回思考内容时，`thinking` 为 null。验证依据见 Q-01。 |
| LLM／RAG | 由问答、检索和模型模块编排 RAG，Elasticsearch 统一 BM25/kNN；PostgreSQL 保存业务权威状态和 `vector` 类型向量快照，不建 pgvector ANN 索引。百炼提供多模态 LLM、Embedding 和 Reranker。切片关联资料图片作为回答依据；Q-01 登记实验，实际 ES 版本、发布恢复、召回质量和参数在实现阶段验证。 |
| OSS 存储 | 交 OSS SDK V2 集成方案和应用存储接口文档，细化对象标识、后端签名与前端直传、服务端确认、读取授权衔接、失败补偿和清理接口。问答图片和文档使用独立私有 Bucket，附件到期后历史文本仍可查看，续作校验发现依赖失效则归档。资料业务规则采用 RB-01 和公共契约清单中的资料样例。 |
| CI/CD | 交 GitHub Actions 与 Jenkins 流水线方案文档，明确前后端测试、Playwright、后端行覆盖率 85%／分支覆盖率 65% 门禁、Flyway 发布顺序、产物追溯与回退。 |

## 验证与完成标准

Q-01 的隔离实验允许实测，结果用于技术选型。其余用例在 D0 交付设计和判据。

正常用例覆盖独立问答跨课召回、课程与节及资料入口限定、引用与 SSE 完成。拒绝用例覆盖索引滞后仍排除撤下资料及 OSS 越权访问。拒绝场景覆盖活动生成及其依赖与软删除冲突；失败用例覆盖流中断与重试、上传及确认失败、覆盖门槛未过与发布迁移失败。计划分别核对 API 样例、实验原始记录和流水线检查条件。

问答、OSS 和 CI/CD 设计列明契约及占位输入，Q-01 附实测结果及建议，关键失败场景有可观察判据。设计评审以文档、接口样例和预期测试判据为依据。

## 设计草案交付

- [问答与历史接口](../detailed-design/interfaces/问答与历史.md)及[关键设计](../detailed-design/key-designs/问答与历史.md)交付给资料、反馈与前端。
- [OSS 对象存储接口](../detailed-design/interfaces/OSS对象存储.md)交付给课程与共享资料包。
- [CI/CD 与发布回退](../detailed-design/key-designs/CI-CD与发布回退.md)消费公共工程逻辑入口。
- [本包数据与表设计](../detailed-design/key-designs/TASK-001-数据与表设计.md)及[问答前端与组件选型](../detailed-design/key-designs/问答前端与组件选型.md)登记本包数据库设计、框架选择和实际接入判据。
- [详细设计验证](../test-cases/TASK-001-详细设计验证.md)登记正常、拒绝和失败恢复的预期判据。

2026-12-04 按 TASK-003 第二轮复核统一来源粒度为 `materialVersionId＋materialFileId＋unitRef`。随 [Issue #25](https://github.com/iy88/se-course-project-2/issues/25) 按 DEC-111 承接 PDF／Office 嵌图及必要 PDF 矢量页图，并同步 Q-01、图文索引、候选证据覆盖与 TC-QA-13／14／20。

#40 D0 接入依据为 [ADR-06](../decisions/adr/ADR-06-公共运行时与模块专用执行适配.md)。任务阶段、Model 路由、ES 发布/重建、OSS 到期和恢复接入 ADR-06 公共 Outbox/MQ；联调执行 TC-RUN-27—32 及流式和投影用例。
