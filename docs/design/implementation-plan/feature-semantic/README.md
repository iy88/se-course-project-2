<!--
Version: 0.1.2
Version-Datetime: 2026-12-23T21:49:10+08:00
-->

# Feature：语义推荐与课程知识网络

[设计 PR #126](https://github.com/iy88/se-course-project-2/pull/126) 已合入 main。[实现 PR #130](https://github.com/iy88/se-course-project-2/pull/130) 已对齐合入 [#128](https://github.com/iy88/se-course-project-2/pull/128) 后的 main（7d632c20）。部署步骤、已验证场景和限制见[实现记录](delivery.md)。原设计输入为 main@348fc997。关联 [Q-06](../../decisions/questions/Q-06-语义推荐与跨课程知识网络.md)。独立于 I03 与 #111 运行角色重构；不阻塞现有课程、检索、问答和发布验收。

## 目标与非目标

- 登录用户在个人 Dashboard 看到基于本人近期学习内容的课程推荐，点击进入现有课程阅读；推荐结果可延迟更新，不能把访问解释为掌握。
- 登录用户从顶栏「课程网络」浏览全站课程关系，在课程主页直接查看本课的章节网络。可以展开课程，查看同课与跨课的节关联并打开正文。
- 课程/节之间的关系由已有内容向量的余弦相似度得到；归属结构来自现有 TOC。非传统知识图谱的实体消歧、先修推理、知识掌握评定、自动组题。
- 共享持久化原始 Embedding、聚合向量、批量近邻计算和 Redis 可淘汰式临时查询缓存。推荐和知识网络 API 请求链路禁止任何语义计算、同步回源计算或触发即算。
- 无新模型、无额外常规 Embedding 调用、无独立向量数据库/图库/计算平台/调度服务；既有检索与 RAG 不改变。未来优化 ANN、MMR、多兴趣等另行定标。

## 设计交付

| 文件 | 内容 |
| --- | --- |
| [计算与架构](semantic-compute.md) | 聚合、EMA、三类近邻、增量更新、缓存、后台节流、容量 |
| [公共契约](contracts.md) | 存储、版本、模块 Port、MQ、API、配置与安全 |
| [前端 UI](ui-design.md) | Dashboard、全站课程网络、章节展开、桌面/移动交互与异常 |
| [实施与验证](implementation.md) | 独立切片、共享契约封板、测试矩阵、上线/恢复 |

## 设计时核对的实现（348fc997）

- frontend/apps/user-web/src/pages/DashboardPage.tsx 和 components/PersonalLearning.tsx：React + TypeScript + TanStack Query/Router；继续学习/最近浏览由 PersonalLearning 承担，发现课程由 discovery 传入。
- frontend/apps/user-web/src/pages/CoursePage.tsx：课程 Banner、TOC、独立节路由，课程访问确认与节访问确认分开。
- backend/search/.../index/SnapshotStore.java 和 IndexDocumentBuilder.java：search_vector_snapshot 是带 publicationEpoch、modelGeneration、chunkKey、locator、projectionDocument 的 PG 可重建向量快照，未建 ANN；节正文 SECTION_BODY 与 OUTLINE 有 sectionId、chapterId 定位。
- backend/statistics/.../LearningVisits.java、V44__statistics_create_learning_tables.sql：仅显式确认写 learning_visit，(account_id,visit_id) 唯一，预加载/接口读取不记访问。现有同步确认事务需增量接入 Outbox，不重新定义统计口径。
- [异步任务与可靠事件](../../detailed-design/key-designs/异步任务与可靠事件.md)：available_at、稳定事件去重、Outbox 唤醒、重投、恢复代次、低频补偿。以此实现批处理，不另造轮询任务框架。
- [首页与课程发现](../../detailed-design/key-designs/业务端首页与课程发现.md)：公开发现不做个性化排序，保持原入口和规则。

## 设计提交时的决策边界

本提案提交后先评审，确认再定正式 Feature/Issue 编号与负责人，合入共享 OpenAPI、生成 TS、Java Port、路由、消息、迁移及测试替身；本 PR 仅文档，不假称生产实现、测试、截图或发布完成。候选设计参数不是实测结论。
