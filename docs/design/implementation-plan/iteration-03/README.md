# I03 实施计划：问答、模型执行与学习反馈闭环

**I03 已结案。** [阶段记录](../03-阶段准入与验收安排.md#i03-验收结论)和[总清单](https://github.com/iy88/se-course-project-2/issues/116)记录交付内容和实测结果。

以 #114 合并后的 `main@a9d1ff56` 核对实际 I02 实现与契约。[#112](https://github.com/iy88/se-course-project-2/issues/112) 已结案，[#76](https://github.com/iy88/se-course-project-2/issues/76) 保留生产验收交接；[I03-05](05-release.md#生产发布与发布后验证)统一承担 I02 和 I03 的生产发布及发布后验收。[#111](https://github.com/iy88/se-course-project-2/issues/111) 独立交付角色重构，I03-05 承接三角色部署、发布及回退验证。

## 范围

交付本人会话/历史分支、问答工作区、临时附件、资料引用、真实百炼 GENERATION/RERANK、复用 I02 的 BM25/kNN/Embedding 和既有向量快照、流式持久化/SSE、答案/引用反馈、双窗口账号额度管理、问答与模型统计。RAG 归 03，只做既有切片检索的消费与证据选择、最终 messages 数组组装及必要接缝，不另造索引、向量库、课程搜索或新检索系统。图文输入以可验证现有素材为基础，缺失的派生图关系只做最小增量。无上下文压缩、自动摘要替代、自动截断、模型切换、停止生成、联网搜索、个性化推荐。现有系统/课程功能回归。

| 切片 | 唯一负责人 | 交付 |
|---|---|---|
| [01](01-conversation-and-chat.md) | 金婉怡 @GALAXY-JIN | QA 会话、版本、受理、历史、工作区、SSE 客户端 |
| [02](02-attachments-and-citations.md) | 张新悦 @sourmoon-peekaboo | 临时附件、图文读取、引用打开、课程入口及组件 |
| [03](03-model-and-generation.md) | 袁尚峰 @iy88 | Model、RAG、QA 生成执行及 SSE 服务端 |
| [04](04-feedback-quota-statistics.md) | 孙含佳 @shjj11 | 反馈、额度管理、统计、通知业务接入 |
| [05](05-release.md) | 袁尚峰 @iy88 | 串行合流、Demo seed、隔离验收、统一生产发布与发布后验证 |

## 各模块交付范围

各模块按[共享契约核对记录](contract-closure-checklist.md)衔接接口、事务、角色权限和异常处理。联合发布及回归结果见[阶段验收单](../../acceptance/阶段验收单.md)。

| 切片 | 交付内容 |
|---|---|
| 01 | QA 会话、课程与直接入口、问题／回答版本、历史分支、归档删除、证据留存及断线续接；冻结 QA HTTP 和客户端 SSE 游标契约。 |
| 02 | 临时附件签发、确认、过期清理、图文派生证据与引用授权；冻结对象归属、定位和访问凭证，覆盖换版／撤下／跨账号。 |
| 03 | 拟答任务、Embedding／重排／生成实际调用、证据选择与上下文计量、任务代次和流式终态恢复；冻结调用事实、费率快照和运行拓扑。 |
| 04 | 回答与引用反馈、通知、提问和模型统计、账户管理及额度 reset；沿用本人额度接口，冻结管理端 A-29～A-32 和 A-13／A-14 扩展。 |
| 05 | 固定合流候选，完整迁移、隔离真依赖、生产发布与停机 seed、上线后双端回归、性能与安全验收、恢复切流。 |

I02 合并后的具体契约差异见 [封板门禁](contract-closure-checklist.md#114-合并后契约对齐)。01–04 按[三角色运行契约](../09-运行角色隔离.md)接线，部署证据统一记入 #121。

## 开工规则

先评审 [公共契约](00-public-contract.md)、[跨切片端口](cross-slice-contracts.md)、[持久化](storage-contract.md)、[运行时](runtime-dependencies-contract.md)、[UI](qa-ui-design.md) 和 [夹具](contract-fixtures.json)。**当前设计源已按 D1—D7 与公共契约 v3 回收**：唯一原文 `thinking:string|null`/`content:string`、delta `{answerVersionId,channel,textAppend}`、sources 依据分离、真实 callId/对象引用和 A-32 D7 基线见公共契约；测试夹具 v3 覆盖空思考、双通道、跨帧 cite、稀疏编号、多轮、旧版、失败回放与 D7 正反例。本设计 PR 不声称已经生成 OpenAPI/TS、Java 接口或编译通过；在最终 I02 SHA 上由 K 同一共享基线 PR 一次写入实际 OpenAPI、TS、端口、消息编解码、共享路由/组件 props、合同测试和测试替身，按 [封板清单](contract-closure-checklist.md)核验后，01–04 从同一合并 SHA 开分支。无需等待其他业务切片完成。仅共享接口已合入不代表业务已实现。

各负责人前后端、测试和证据端到端负责；03 是以服务能力为产物的后端切片，不人为增加 UI。独立测试使用共同 fixture + 测试源集替身、各自真实 PG 迁移；不得把生产 placeholder、固定结果或绕过权限提交。缺契约先开 issue，暂停受影响工作，03 统一修订并合入后恢复。禁止跨模块直写表、重复实现；共享文件单人维护。按 [业务 PR SOP](../06-业务实现PR提交SOP.md) 顶层评论记录候选 SHA、业务行为/失败分支和真实运行截图，纯后端明确无 UI。CI 不连真实 OSS/LLM，行 85% / 分支 65% 门禁不变。设计合入并不关闭 I02 或自动建实施 issue；待确认后建 I03 父 issue、01–05 子 issue。
