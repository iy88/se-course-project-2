<!--
Version: 0.1.40
Version-Datetime: 2026-12-24T23:42:43+08:00
-->

# 课笺（Kejian）

课笺（Kejian）是面向课程学习的智能检索与问答系统。课程搜索将关键词匹配与语义检索结合，帮助用户从课程、章节和关联资料中找到相关内容。知识图谱将内容相近的课程和小节连接起来，方便跨课程阅读。智能问答通过检索增强生成（RAG）提供带引用的回答，支持查询改写和上传附件提问。

## 技术栈

| 模块 | 主要技术 | 用途 |
| --- | --- | --- |
| 双端前端 | React 19、TypeScript 7、Rsbuild、TanStack Router / Query | 构建业务端和管理端，管理路由与服务端数据 |
| 内容与交互 | Tiptap、assistant-ui | 编辑 Markdown 正文、呈现多轮对话 |
| 后端服务 | Java 27、Spring Boot 4.1、Spring MVC、Spring Data JPA | 提供 REST API，通过 SSE 流式推送问答结果 |
| 数据持久化 | PostgreSQL、pgvector、Flyway | 存储业务数据与向量快照，管理数据库迁移 |
| 混合检索 | Elasticsearch、BM25、kNN、RRF | 结合关键词与向量检索，融合多路排名 |
| 知识图谱 | Worker、EJML、Cytoscape.js | 查找相似课程和小节，展示同课与跨课关联 |
| 智能问答 | 阿里云百炼（DashScope）、应用内 RAG | 查询改写、文本向量化、证据重排与回答生成 |
| 异步处理与限流 | RabbitMQ、Redis | 分发后台任务，跨实例共享模型调用配额 |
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

登录后，进入「知识网络」查看课程之间的联系。选中一门课，点击「展开章节」查看相关小节。开启「跨课关联」还可以找到其他课程中讨论相似内容的小节，选中小节后点击「打开正文」即可阅读。

系统复用已上线课程的正文和目录向量，按节、章、课程逐级聚合，由 Worker 使用 EJML 分块计算余弦相似度，保留达到阈值的近邻。pgvector 负责向量存储和个人推荐的精确距离查询。图中用箭头表示课程与小节的归属关系，用无向连线表示内容相似。相似度不代表先修顺序。详见[学习推荐与知识网络](docs/design/detailed-design/key-designs/学习推荐与知识网络.md)。

## 智能问答

### 检索增强生成（RAG）

系统在当前问答范围内，用 BM25 和 kNN 检索正文及资料片段，通过 RRF 合并候选片段，再根据问题对片段进行相关性重排（Rerank）。系统复核资料版本与访问权限后，将选中的片段和对话上下文一起交给模型生成回答。

回答中的引用可以展开查看原文片段和来源位置。对于表格数据，引用可定位到工作表和单元格，方便核对数值。

### 查询改写（Query Rewrite）

查询改写默认关闭，可在提问时开启。开启后，模型结合对话上下文补全追问中的指代，或将复杂问题拆成多个检索子问题。原问题与改写后的查询共同参与检索，结果合并后再重排。改写结果格式无效时，系统回退到原问题检索。

### 上传附件问答

支持上传 PDF、Word（DOCX）、PowerPoint（PPTX）、Excel（XLSX）、TXT、Markdown、CSV 和图片（PNG、JPEG）。可以要求模型解释图表、比较表格数据，或结合课程资料分析上传的文档。

多份附件可以一起上传。点击文件名可打开原件，输入区上方横向浏览待发送文件，发送后在问题下方按行排列。PDF 按文件大小限制，不设页数上限。

同一对话中，后续追问可继续使用仍然有效的历史附件。系统优先为本轮上传的文件分配上下文空间。

## 系统架构

### 应用架构

[![课笺应用架构图，展示双端入口、检索与问答模块及底层服务](docs/design/architecture/diagrams/项目详细架构.png)](docs/design/architecture/diagrams/项目详细架构.png)

### 生产部署拓扑

后端使用同一个应用包，按进程角色分别运行 API、Worker 和 Scheduler，负责处理请求、消费异步任务和调度任务。

[![课笺生产部署拓扑图，展示公网入口、反向代理、后端进程与数据服务](docs/design/architecture/diagrams/生产部署架构.png)](docs/design/architecture/diagrams/生产部署架构.png)

## 演示账号

**演示账号的密码在提交作业时单独附上。**

| 入口 | 登录邮箱 | 显示名 |
| --- | --- | --- |
| 业务端 | `student@example.test` | 示例学生 |
| 业务端 | `field0@example.test` | 林知夏 |
| 管理端 | `review@example.test` | 陈晓舟 |
| 业务端 | `field1@example.test` | 周砚 |
| 业务端 | `field2@example.test` | 沈禾 |
| 业务端 | `guest@example.test` | 郑雨青 |
| 业务端 | `field3@example.test` | 顾小满 |
| 业务端 | `field4@example.test` | 许宁 |
| 业务端 | `field5@example.test` | 韩舟 |
| 业务端 | `field6@example.test` | 江澄 |
| 业务端 | `field7@example.test` | 叶芷 |
| 业务端 | `field8@example.test` | 方言 |
| 业务端 | `field9@example.test` | 宋晓（已停用） |
| 管理端 | `admin@example.test` | 示例管理员 |
| 管理端 | `dean@example.test` | 许明远 |

<a id="用选课系统演示推荐和知识网络"></a>

[问答示例与附件](backend/maintenance/src/main/resources/demo/qa/README.md) · [完整演示说明](docs/开发指南.md#完整课堂演示)

## 生产部署

首次搭建和版本升级请按[生产部署指南](docs/生产部署指南.md)准备依赖、配置权限、初始化数据并验收双站。发布前分别核对[应用配置](backend/.env.prod.example)和[维护配置](backend/.env.maintenance.example)，Jenkins 不会同步源站配置文件。主机安装、切流与回退见[Jenkins 发布手册](scripts/deploy/README.md)。

<a id="启动与停止"></a>

## 本地开发

首次运行请按[环境初始化指南](docs/design/implementation-plan/development-environment/SOP.md)准备 JDK 27、Node.js 26.15.1、pnpm 12.26.0 和依赖服务，参照[配置样例](backend/.env.dev.example)填写 `backend/.env.dev`，按指南完成构建、依赖安装和数据库、消息队列、搜索服务的初始化。需要本地演示账号时，先按[课堂演示说明](docs/开发指南.md#完整课堂演示)导入数据，本地密码由初始化命令随机生成。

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

- [开发指南与 Windows 启动方式](docs/开发指南.md) · [数据库与示例数据](docs/开发指南.md#本地-postgresqlredis-和示例数据) · [统一重置](docs/开发指南.md#统一重置-postgresqlrabbitmqredisoss-和-elasticsearch)
- [需求规格说明书](docs/需求规格说明书.md) · [设计基线索引](docs/design/基线索引.md) · [共享 API](docs/开发指南.md#sk-05-共享-api) · [质量门禁](docs/开发指南.md#sk-06-质量门禁) · [生产部署指南](docs/生产部署指南.md)
