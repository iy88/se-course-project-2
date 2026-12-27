<!--
Version: 0.1.47
Version-Datetime: 2026-12-27T10:37:05+08:00
-->

# 课笺（Kejian）

课笺（Kejian）是面向课程学习的智能检索与问答系统。课程搜索将关键词匹配与语义检索结合，帮助用户从课程、章节和关联资料中找到相关内容。知识图谱将内容相近的课程和小节连接起来，方便跨课程阅读。智能问答通过检索增强生成（RAG）提供带引用的回答，支持查询改写和上传附件提问。

## 技术栈

| 模块 | 主要技术 | 用途 |
| --- | --- | --- |
| 双端前端 | React 19、TypeScript 7、Rsbuild、TanStack Router / Query | 构建业务端和管理端，管理路由与服务端数据 |
| 内容与交互 | Tiptap、KaTeX、assistant-ui | 编辑 Markdown 与 LaTeX 公式、呈现多轮对话 |
| 后端服务 | Java 27、Spring Boot 4.1、Spring MVC、Spring Data JPA | 提供 REST API，通过 SSE 流式推送问答结果 |
| 数据持久化 | PostgreSQL、pgvector、Flyway | 保存业务数据、账号额度与用量、向量快照，管理数据库迁移 |
| 混合检索 | Elasticsearch、BM25、kNN、RRF | 结合关键词与向量检索，融合多路排名 |
| 知识图谱 | EJML、Cytoscape.js | 查找相似课程和小节，展示同课与跨课关联 |
| 智能问答 | 阿里云百炼（DashScope）、应用内 RAG、JMustache | 查询改写、文本向量化、证据重排与回答生成 |
| 异步处理与限流 | RabbitMQ、Redis | 分发后台任务，跨实例协调模型服务的请求速率和并发数 |
| 文件存储 | 阿里云 OSS | 存储课程资料、封面和问答附件，支持签名直传与访问 |
| 测试与交付 | JUnit、Playwright、GitHub Actions、Jenkins、Nginx | 自动化测试、持续集成、部署与反向代理 |

## 多路融合搜索

登录后，系统并行检索三类内容。每一路都用 **BM25** 匹配关键词，同时用 **kNN 向量检索**查找语义相近、措辞不同的内容。三路检索共享同一个查询向量。

| 检索来源 | 检索范围 |
| --- | --- |
| 课程信息 | 课程名称、简介 |
| 章节内容 | 章标题、节标题、小节正文 |
| 关联资料 | 已上线小节绑定的可用资料标题及从文件中提取的正文 |

系统采用两级倒数排名融合（RRF），按名次合并不同来源的结果。

1. **同一路内融合**。在关键词榜和语义榜中，每门课各保留排名最高的命中，再合并两张榜单。这样，同一门课不会因为正文切分出的片段多而重复得分。
2. **跨来源融合**。将课程、章节和资料三路的排名合并，每门课只展示一张结果卡。卡片保留命中摘要，方便定位到具体小节或资料。

未登录时，检索范围限于公开的课程名称、简介和章节标题。

## 知识图谱

登录后，进入「课程网络」查看课程之间的联系。选中一门课，点击「展开章节」查看相关小节。开启「跨课关联」还可以找到其他课程中讨论相似内容的小节，选中小节后点击「打开正文」即可阅读。

系统复用已上线课程的正文和目录向量，按节、章、课程逐级聚合，由 Worker 使用 EJML 分块计算余弦相似度，保留达到阈值的近邻。pgvector 负责向量存储和个人推荐的精确距离查询。图中用箭头表示课程与小节的归属关系，用无向连线表示内容相似。相似度不代表先修顺序。详见[学习推荐与知识网络](docs/design/detailed-design/key-designs/学习推荐与知识网络.md)。

## 课程练习与个人学习

课程和小节都可以配一份练习。维护教师与管理员在课程编辑器里增删、排序单选题和判断题，指定标准答案。草稿可随课程审核，也可以只提交练习。上线前，学生继续看到原版。没有练习的课程或小节隐藏练习入口。

在作答页提交全部选择后，系统给出正确、错误数量和逐题核对结果。学习空间按课程展示最近作答、收藏和错题。收藏跟随当前公开内容，历史记录保留当时的试卷。把错题加入错题本会保存题目、所选答案和标准答案，移除错题不影响提交记录。

## 智能问答

### 检索增强生成（RAG）

系统在当前问答范围内，用 BM25 和 kNN 检索正文及资料片段，通过 RRF 合并候选片段，再根据问题对片段进行相关性重排（Rerank）。系统复核资料版本与访问权限后，将选中的片段和对话上下文一起交给模型生成回答。

展开引用可查看来源文件和位置。点击「打开资料」核对原文。表格引用会标出工作表和单元格。

### 练习问答

学生可在作答页针对整卷或一道题提问。系统按试卷版本取题干和选项，省略标准答案。课程练习可检索所有小节正文及整门课程的资料，小节练习只检索本节正文和本节资料，同时带入课程名称和简介。练习题不作为普通检索语料。生成、规划、重排、标题和上下文的[模板及字段说明](backend/qa/src/main/resources/prompts/README.md)可独立审阅。

### 查询改写（Query Rewrite）

查询改写默认关闭，可在提问时开启。开启后，模型结合对话上下文补全追问中的指代，或将复杂问题拆成多个检索子问题。原问题与改写后的查询共同参与检索，结果合并后再重排。改写结果格式无效时，系统回退到原问题检索。

### 上传附件问答

支持上传 PDF、Word（DOCX）、PowerPoint（PPTX）、Excel（XLSX）、TXT、Markdown、CSV 和图片（PNG、JPEG）。可以要求模型解释图表、比较表格数据，或结合课程资料分析上传的文档。

多份附件可以一起上传。点击文件名可打开原件，输入区上方横向浏览待发送文件，发送后在问题下方按行排列。PDF 按文件大小限制，不设页数上限。

同一对话中，后续追问可继续使用仍然有效的历史附件。系统优先为本轮上传的文件分配上下文空间。

## 系统架构

### 应用架构

[![课笺应用架构图，展示双端入口、检索与问答模块及底层服务](docs/design/architecture/diagrams/application-architecture.png)](docs/design/architecture/diagrams/application-architecture.svg)

### 生产部署拓扑

下图展示演示站点的部署方式。API、Worker 和 Scheduler 共用同一个应用包，分别处理请求、消费异步任务和调度任务。新环境可按[部署架构参考](docs/design/architecture/diagrams/production-deployment.png)配置站点入口和应用实例。

[![课笺演示站点部署拓扑图，展示公网入口、反向代理、后端进程与数据服务](.github/readme/production-deployment.png)](.github/readme/production-deployment.svg)

## 生产部署

从零搭建请按[生产部署指南](docs/生产部署指南.md)准备依赖、配置权限、初始化数据并验收双站。发布前分别核对[应用配置](backend/.env.prod.example)和[维护配置](backend/.env.maintenance.example)，Jenkins 不会同步源站配置文件。主机安装、首次发布和冒烟检查见[Jenkins 首次发布手册](scripts/deploy/README.md)。

<a id="启动与停止"></a>

## 本地开发

首次运行请按[环境初始化指南](docs/design/implementation-plan/development-environment/SOP.md)准备 JDK 27、Node.js 26.15.1、pnpm 12.26.0 和依赖服务，参照[配置样例](backend/.env.dev.example)填写 `backend/.env.dev`，按指南完成构建、依赖安装和数据库、消息队列、搜索服务的初始化。

环境就绪后，在仓库根目录启动后端和两个前端（macOS）。

```sh
./scripts/daemon.sh start --env-file=backend/.env.dev
```

打开[业务端](http://127.0.0.1:3000/login)或[管理端](http://127.0.0.1:3001/sign-in)。同时登录两端时请使用独立浏览器会话。运行 `./scripts/daemon.sh stop` 停止服务。

<a id="本地-postgresqlredis-和示例数据"></a>
<a id="统一重置-postgresqlrabbitmqredisoss-和-elasticsearch"></a>
<a id="sk-05-共享-api"></a>
<a id="sk-06-质量门禁"></a>

## 相关文档

- [完整课堂演示](docs/开发指南.md#完整课堂演示) · [推荐与知识网络演示](docs/开发指南.md#课程章节与知识网络) · [问答示例与附件](backend/maintenance/src/main/resources/demo/qa/README.md)
- [开发指南与 Windows 启动方式](docs/开发指南.md) · [数据库与示例数据](docs/开发指南.md#本地-postgresqlredis-和示例数据) · [统一重置](docs/开发指南.md#统一重置-postgresqlrabbitmqredisoss-和-elasticsearch)
- [需求规格说明书](docs/需求规格说明书.md) · [设计基线索引](docs/design/基线索引.md) · [共享 API](docs/开发指南.md#sk-05-共享-api) · [质量门禁](docs/开发指南.md#sk-06-质量门禁) · [生产部署指南](docs/生产部署指南.md)
- [本地性能汇总](docs/design/evidence/本地性能验证.md) · [压测明细](docs/design/evidence/loadtest/测试报告.md) · [复现命令](loadtest/README.md)
