# Q-08 RAG 编排实现与架构决定

## 决定与实现

[ADR-03](../adr/ADR-03-应用内RAG编排与模型服务适配.md) 于 2026-12-24 修订，Q-08 已关闭。FR-04、FR-05 由问答、检索和模型模块共同编排，百炼适配器直接调用官方 SDK。以下实现依据后端提交 `c4c3f270` 核对。

| 环节 | 实现与职责 |
|---|---|
| 任务推进 | [GenerationWorker](../../../../backend/qa/src/main/java/io/github/iy88/project2/qa/generation/GenerationWorker.java) 驱动生成阶段，处理执行期限、重试与完成回执 |
| 证据召回 | [EvidenceSearchService](../../../../backend/search/src/main/java/io/github/iy88/project2/search/query/EvidenceSearchService.java) 根据当前开放课程和绑定关系筛选检索证据 |
| 供应商调用 | [模型适配器依赖](../../../../backend/adapter-llm/pom.xml)和 [DashScopeGenerationProvider](../../../../backend/adapter-llm/src/main/java/io/github/iy88/project2/llm/DashScopeGenerationProvider.java) 对接百炼 SDK 的重排与多模态生成 |

## 决策依据

DB-01 最初选用 Spring AI。现有任务流程已经把证据授权、调用计量和回答版本关联起来，跨实例续接依赖持久化的快照和事件。沿用这些接口可将供应商协议集中在适配器内，并保持阶段重试、引用定位与结算规则一致。

流程与验收条件见 [I03-03](../../implementation-plan/iteration-03/03-model-and-generation.md)和[接口验收表](../../implementation-plan/iteration-03/05-api-acceptance.md)。[双站验收记录](../../acceptance/最终部署验收记录.md)列出双实例问答和引用打开结果。[阶段回溯](../../acceptance/阶段准入与合并回溯.md)单列后续额度结算修订的测试范围。
