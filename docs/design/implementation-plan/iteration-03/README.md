# I03 实施计划：问答、模型执行与学习反馈闭环

状态：设计评审候选，非开工批准。分析基线 main@0b648b6a；规划假设 [#76](https://github.com/iy88/se-course-project-2/issues/76)、[#112](https://github.com/iy88/se-course-project-2/issues/112) 的实现和隔离验收完成。以实际 I02 合入 SHA 重新核验后才封板；[I03-05](05-release.md#生产发布与发布后验证)统一承担 I02 和 I03 的生产发布及发布后验收。[#111](https://github.com/iy88/se-course-project-2/issues/111) 单列，不是本轮依赖；不引入 ZooKeeper、微服务或运行角色重构。

## 范围

交付本人会话/历史分支、问答工作区、临时附件、资料引用、真实百炼 GENERATION/RERANK、复用 I02 的 BM25/kNN/Embedding 和既有向量快照、流式持久化/SSE、答案/引用反馈、双窗口账号额度管理、问答与模型统计。RAG 归 03，只做既有切片检索的消费与证据选择、最终 messages 数组组装及必要接缝，不另造索引、向量库、课程搜索或新检索系统。图文输入以可验证现有素材为基础，缺失的派生图关系只做最小增量。无上下文压缩、自动摘要替代、自动截断、模型切换、停止生成、联网搜索、个性化推荐。现有系统/课程功能回归。

| 切片 | 唯一负责人 | 交付 |
|---|---|---|
| [01](01-conversation-and-chat.md) | 金婉怡 @GALAXY-JIN | QA 会话、版本、受理、历史、工作区、SSE 客户端 |
| [02](02-attachments-and-citations.md) | 张新悦 @sourmoon-peekaboo | 临时附件、图文读取、引用打开、课程入口及组件 |
| [03](03-model-and-generation.md) | 袁尚峰 @iy88 | Model、RAG、QA 生成执行及 SSE 服务端 |
| [04](04-feedback-quota-statistics.md) | 孙含佳 @shjj11 | 反馈、额度管理、统计、通知业务接入 |
| [05](05-release.md) | 袁尚峰 @iy88 | 串行合流、Demo seed、隔离验收、统一生产发布与发布后验证 |

## 开工规则

先评审 [公共契约](00-public-contract.md)、[跨切片端口](cross-slice-contracts.md)、[持久化](storage-contract.md)、[运行时](runtime-dependencies-contract.md)、[UI](qa-ui-design.md) 和 [夹具](contract-fixtures.json)。本设计 PR 不声称已经生成 OpenAPI/TS、Java 接口或编译通过；在最终 I02 SHA 上由 03 同一共享基线 PR（可在本 PR 后续提交补齐）一次写入实际 OpenAPI、TS、端口、消息编解码、共享路由/组件 props、合同测试和测试替身，按 [封板清单](contract-closure-checklist.md)核验后，01–04 从同一合并 SHA 开分支。无需等待其他业务切片完成。仅共享接口已合入不代表业务已实现。

各负责人前后端、测试和证据端到端负责；03 是以服务能力为产物的后端切片，不人为增加 UI。独立测试使用共同 fixture + 测试源集替身、各自真实 PG 迁移；不得把生产 placeholder、固定结果或绕过权限提交。缺契约先开 issue，暂停受影响工作，03 统一修订并合入后恢复。禁止跨模块直写表、重复实现；共享文件单人维护。按 [业务 PR SOP](../06-业务实现PR提交SOP.md) 顶层评论记录候选 SHA、业务行为/失败分支和真实运行截图，纯后端明确无 UI。CI 不连真实 OSS/LLM，行 85% / 分支 65% 门禁不变。设计合入并不关闭 I02 或自动建实施 issue；待确认后建 I03 父 issue、01–05 子 issue。
