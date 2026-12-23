<!--
Version: 0.1.8
Version-Datetime: 2026-12-05T18:00:00+08:00
-->

# Q-01 LLM 与 RAG 技术选型

| 字段 | 内容 |
|---|---|
| 状态与负责人 | 选型已收口。袁尚峰已完成 D0 选型并采用 Elasticsearch 路线，见 [ADR-03](../adr/ADR-03-Spring-AI自实现RAG.md) 与 [Issue #33](https://github.com/iy88/se-course-project-2/issues/33)。MVP 候选方案实验作为实现参考，真实 ES、发布恢复和多实例集成检查纳入实现阶段。 |
| 已定方案 | Spring AI 自实现 RAG，Elasticsearch 统一 BM25 与 kNN 混合召回；PostgreSQL 保存业务事实、发布指针和 `vector` 类型向量快照，不建 pgvector ANN 索引；阿里云百炼通用多模态 LLM、Embedding、Reranker API 提供推理；阿里云 OSS 保存原件和图像。 |
| 需求依据 | [RB-01 功能清单](../../../requirements/02-用户需求.md) FR-04／05／06。多模态回答和会话附件纳入 TASK-001 本轮设计。 |
| 实现阶段验证 | 模型配置、Spring AI 与项目 Java／Spring Boot 组合、目标 Elasticsearch/Java Client 兼容、索引发布与恢复、解析与切片、BM25/kNN/重排参数、图文回答质量、流式表现与费用。 |

## 已有实验

百炼 Knowledge 隔离库使用三版同名合成资料和一份对照资料。只上传到数据集时，实验未观察到文档进入索引。显式导入后，多个文件版本可同时召回。重复提交同一个 V3 文件 ID 产生新任务，切片数和 ID 未变。旧 V1 晚到后，无过滤查询可将其排到第一，文档 ID 和标签过滤均能排除旧版。已确认实验库开启类目同步，源文件删除后可观察到索引与召回联动。此证据适用于该实验配置。[实验结论、复现脚本和合成样本](../../../../experiments/q01-knowledge/README.md)已归档。

## Issue #25 实验证据与设计承接

| 观察 | D0 承接 | 待验证 |
|---|---|---|
| `queues.pdf` 提取嵌图、定位页与区域、关联图题和附近文字，Figure 1／2 实际出站携带相应图片，模型回答 BLUE QUEUE／RED QUEUE | DEC-111、KD-03 规定冻结提取和显式来源关系；问答关键设计规定重排后选图与原文引用 | 正式文件、不同版式、实际 OSS、权限及预算；MVP 本地存图与正式 OSS 链路有差异 |
| MVP 能为部分无正文、无可用嵌图的矢量 PDF 页生成页图；仅图片页可通过页码定位。DOCX、PPT／PPTX、XLS／XLSX 有格式解析测试，DOC 有解析路径 | 首版 PDF 有条件生成一页预览，Office 提取可用嵌图 | 页图的目录、相邻页和跨页正文关联、按主题召回及实际模型输入，全部 Office 格式端到端验证、DOC 定位样例 |
| 复合题单查询遗漏评分比例；手工拆为时长和实现分值后，两个目标片段在各自子查询首位 | 问答关键设计承接检索规划、候选来源保留、去重与按事实覆盖安排上下文 | 自动规划、合并重排后实际出站覆盖、部分缺证提示和附加时延 |
| 语义近邻可落到错误校区或学期；编号等词面信号有效。ES `cross_fields` 与 HNSW/Lucene 对照为合成语料；不同实现的候选集合差异较大 | ADR-03 与 #33 承接 ES 统一召回、资格、去重、发布及恢复；定位与限定随候选保留 | 真实语料的证据覆盖、匹配策略、候选数、字段权重和容量。MVP Top-8、前 4 条生成及参数只作为实现参考 |

[MVP 实验记录](../../../../experiments/rag-mvp/benchmark/实验记录与结论.md) · [解析样例测试](../../../../experiments/rag-mvp/document/src/test/java/edu/project2/rag/document/DocumentParserTest.java) · [PDF 提取实现](../../../../experiments/rag-mvp/document/src/main/java/edu/project2/rag/document/PdfParser.java) · [PR #20](https://github.com/iy88/se-course-project-2/pull/20) · [PR #23](https://github.com/iy88/se-course-project-2/pull/23)

## 实现阶段验证

| 验证 | 通过判据 |
|---|---|
| 模型与框架接入 | 在项目 Java／Spring Boot 环境验证直接调用官方 DashScope Java SDK，分别跑通多模态流式回答、Embedding、Reranker 和超时，核对目标 Reranker 的 SDK 入口。按 ADR-03 验证启动连接池配置、实际连接复用和并发行为。逐一覆盖三个模型 ID，核对实际请求、调用记录及索引代次。按 D2 核对供应商明确返回的模型思考原文（缺失为 null、不造摘要）、回答正文唯一原文、用量字段及 SSE 双通道首段/中断/重连行为；按 D3/D4 核对 Query Rewrite 独立调用追溯、真实重试和使用有序对象引用而无二进制/签名。 |
| Elasticsearch 检索及版本 | 固定 Elasticsearch 版本和官方 Java Client 兼容组合。验证 CJK mapping、`cross_fields`、dense vector kNN、稳定 ID 和 RRF；用跨课程、独立资料、同义问法、专业词和含冲突版本的样本测 Recall@k，比较重排前后；检查旧版、待审、撤下资料和过期问答附件均不进入推理。 |
| ES 投影发布与恢复 | 按 TC-QA-14 验证 Bulk 逐项成功、`refresh=wait_for`、manifest 摘要、PG 条件发布、旧任务晚到、空目标、ES 回退旧快照和跨存储恢复隔离。此项留待实现阶段，不以既有 MVP 压测代替。 |
| 图文上下文（首版验收） | 按 [TC-QA-13](../../test-cases/TASK-001-详细设计验证.md#自实现-rag-与临时附件) 检查独立图片、带图文档及符合条件的 PDF 矢量页图。用必须看图的题核对真实出站输入及原文件定位，覆盖同页码不同文件、两版文字相似但图不同、替换、撤下、权限拒绝、延迟派发时撤下以及单图缺失、降级与恢复；核对共享图像以应用内联字节出站。 |
| 按格式验证 | PDF 的 Figure 1／2 有真实模型输入和回答证据；DOCX、PPT／PPTX、XLS／XLSX 有 MVP 解析与定位测试，DOC 有解析路径但缺少针对样例。正式用每种格式各自核对图文关系、真实 OSS、模型实际输入、引用及权限。 |
| 检索证据覆盖 | 用真实标注题对照单查询和检索规划，核对各子查询的召回、合并与重排后仍在上下文的事实、缺项提示，以及规划、Embedding、召回、重排、媒体准备和首段时延。MVP 手工拆问复测止于召回。 |
| 问答附件 | 验证图片、文档上传和真实模型输入；覆盖有效、逻辑到期但对象仍在、以及提前缺失三种情形。读取历史保留原问题和回答文本，追问、编辑、重生成和手动重试发现任一上下文依赖已失效时归档；编辑不修改原消息或创建新版本。 |
| 质量与成本 | 记录有效引用比例和错误出处、重排收益、各阶段耗时、首段 p95、超时与实际用量。按 RB-01 的首轮首段 p95 ≤ 5 秒及正式比较每组至少 30 次有效测量对照，预热与失败另计。 |

用量实测结果用于实现阶段填写 [Q-02](Q-02-LLM业务预算范围与额度.md) 的生产 `.env` 账号 7 日和 5 小时 credit 额度（按实际部署的模型费率折算）；Q-01 实验只记录单次与聚合用量，不把实验样本外推为生产额度。

反馈追溯、SSE 和附件权限的设计判据见 [TASK-001 详细设计验证](../../test-cases/TASK-001-详细设计验证.md)。[质量要求](../../../requirements/06-质量要求.md)
