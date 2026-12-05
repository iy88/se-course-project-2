# Project2 RAG 实验台 · Elasticsearch

实验目录为 `experiments/rag-mvp-elasticsearch/`。后端使用 Java 27、Spring Boot 4.1.2、Spring AI、官方 DashScope Java SDK、PostgreSQL 18 / pgvector 和 Elasticsearch 9.5.x。页面由 Rsbuild 构建，直接由本地 Spring Boot 进程提供。

## 1. 配置检索和模型服务

在实验目录创建或打开 `.env`。如果刚检出分支，可以先运行 `cp .env.example .env`。

```dotenv
DASHSCOPE_WORKSPACE_ID=你的业务空间ID
DASHSCOPE_API_KEY=你的APIKey
DASHSCOPE_REGION=cn-beijing
```

在百炼控制台切换到目标业务空间，在「业务空间详情」复制 Workspace ID，在「API Key」获取同地域的 Key。每行一个 `KEY=value`，值两边无需加引号。后端根据空间和地域生成 `https://<空间ID>.<地域>.maas.aliyuncs.com/api/v1`，启动时读取 `.env`。实际凭据文件已加入 Git 忽略规则。

默认模型为 `qwen3.8-flash`、`qwen3.7-text-embedding-flash` 和 `qwen3.7-text-rerank`。如果业务空间在其他地域，请将 `DASHSCOPE_REGION` 改成对应地域代码。 [百炼业务空间地址和模型 API](https://help.aliyun.com/zh/model-studio/qwen-api-via-dashscope)

Embedding 通过官方 SDK 的底层同步接口接收原始输出。Flash 模型返回 `index`，适配器兼容旧接口的 `text_index`，按输入序号把向量分配给切片。

在同一个 `.env` 中加入 Elasticsearch 配置。开发验证使用 9.5.7 原生单节点，Java 接入使用 Elastic REST 5 Client 9.5.0。首次启动会创建索引，账号需要目标索引的创建、读写和刷新权限。每个 MVP 数据库实例使用独立索引名。

```dotenv
RAG_ES_URL=http://127.0.0.1:9200
RAG_ES_USER=elastic
RAG_ES_PASSWORD=本地账号密码
RAG_ES_INDEX=project2-rag-mvp-v2
```

## 2. 启动

从本目录执行。先启动 Elasticsearch 和 PostgreSQL，并安装 pgvector（本机 Homebrew 环境为 `brew install pgvector`）；首次建库时运行 `bash database/init.sh`。默认连接 `127.0.0.1:5432/project2_rag_es`，用当前 macOS 用户登录。如果本地 PostgreSQL 要求其他角色或密码，请在 `.env` 填 `RAG_DB_USER`、`RAG_DB_PASSWORD`。

```bash
pnpm --dir web install --frozen-lockfile
pnpm --dir web build
mvn -B install
java -jar server/target/rag-server-0.1.0-SNAPSHOT.jar
```

在 VS Code 中打开实验目录，使 Java 扩展从顶层 `pom.xml` 导入三个 Maven 模块。`mvn -B install` 会先构建各模块并将模块 JAR 安装到本机 Maven 仓库。已有项目提示 POM 变更时，刷新 Maven 项目以加载新的类路径。

打开 [本地实验台](http://127.0.0.1:8092/)。实验台初次启动会从 classpath 读取六份虚构课程资料，按二级标题切片，批量生成 1024 维向量。语料或 Embedding 配置有变化时会创建新的语料代次。PostgreSQL 用 `vector(1024)` 保存切片向量，但不创建 pgvector 向量索引；启动时把向量发布到 Elasticsearch kNN 索引。新版 MVP 使用独立的 `project2_rag_es` 数据库，从内置语料和本次上传的文件建立索引。已有 `.env` 若设置了 `RAG_DB_URL`，请将它指向新数据库。

重新打包前先在运行后端的终端按 `Ctrl+C`。Spring Boot 进程在运行期间会继续从启动时的 JAR 读取类和资源。

想先测试界面，可以用 `RAG_MODE=demo java -jar server/target/rag-server-0.1.0-SNAPSHOT.jar`。演示模式使用同一套 PostgreSQL、Elasticsearch 和 SSE 路径，以本地字符向量、重叠打分和固定格式回答验证交互。

## 3. 业务流程

打开 [本地实验台](http://127.0.0.1:8092/) 后，可以直接用内置课程资料提问，也可以先上传自己的文件。页面右上角显示当前可检索的切片总数。

### 资料入库

1. **选择文件。** 在「资料入库」选择一份 PDF、Word、PowerPoint、Excel、PNG、JPEG、Markdown 或 TXT，点击「上传并索引」。单文件上限为 20 MiB。文件为空、无法解析或加密时，页面会提示原因。
2. **提取文字和位置。** 系统在本机读文件，把正文、表格等内容拆成可检索的片段。每段记录在原文件中的位置，例如 PDF 页码、幻灯片编号、工作表行号或段落位置。
3. **把图片关联到相应片段。** 例如，PDF 里的插图可以关联同页相邻的图题和附近的正文。独立图片会用文件名形成一个可检索的片段。扫描页可以保留图片，当前尚无 OCR，图中文字无法作为正文参与检索。
4. **生成向量并入库。** 百炼的 `qwen3.7-text-embedding-flash` 为切片文字生成用于相似度检索的向量。PostgreSQL 用 `vector(1024)` 保存切片、向量、来源位置、提取出的图片及图文关联，不建立 pgvector 向量索引。Elasticsearch 承载文本和向量检索。上传原件在处理结束后释放，流程无需 OSS。
5. **查看入库结果。** 页面显示文件名、切片数、配图出现次数和解析警告。文件名、内容和解析规则都相同则复用已有索引。同名文件内容有变化时，新版本完整入库后再替换旧版本。

### 提问、检索和生成

1. **提交问题。** 在 Prompt 框输入问题，或用页面示例填入问题，再点击「检索并回答」。每次提交都会根据当前问题和可检索资料重新查找证据。
2. **召回最多 8 条切片。** 系统在 Elasticsearch 中对当前切片做 BM25 和 kNN 召回，通过一次 Elasticsearch `_msearch` 提交两路查询，以倒数排名融合（RRF）合并候选。右侧「召回结果」显示名次、融合得分和来源。展开单条可看原文和关联图片。
3. **重排这批候选。** `qwen3.7-text-rerank` 根据问题和候选文字再评估相关性。「重排结果」显示新的名次和分数，展开后可查看每条在召回时的名次。
4. **准备回答所需的证据。** 重排前 4 条标为 `S1` 到 `S4`。系统把问题、摘录和回答要求交给 `qwen3.8-flash`，并从这些摘录的配图中去重、选取最多 3 张。展开「查看发送给模型的上下文」，可以核对本轮模型实际收到的文字和图片。
5. **查看流式输出。** 百炼返回思考内容时，页面会打开「模型思考」并实时更新。正文开始显示时，思考区自动收起，可以再展开回看。正文通过 SSE 分段送达，并按 Markdown 渲染。生成期间可以点「停止接收」。成功时显示「生成完成」，中途失败时会提示出错阶段。在 `.env` 中设 `RAG_THINKING_ENABLED=false` 可关闭思考模式。

### 查看并核对引用

- **正文可点。** 每次提问都会生成一段新的随机串。发给模型的每条摘录都有一个完整标记，例如 `⟦S2:9a34ff2cba28bb1b⟧`。模型引用摘录时在正文里照抄完整标记。前端按本轮的来源清单匹配，显示成可点击的 `S2`。普通文字 `[S2]` 原样保留。模型漏写或写错标记时，该处不会出现引用按钮。
- **末尾按文件合并。** 「引用文件」为每个在正文中被引用的文件显示一个标签。点击正文编号可以预览单条证据。悬停或点击文件标签可以一起查看该文件被引用的切片、对应位置和本轮随证据提交的配图。触屏上可以点按标签打开。

### 体验示例

- **内置资料。** 提问「2026 年秋季的软件工程实验报告迟交多久还能补交？成绩上限是多少？请与旧版比较。」对比新旧规则在召回和重排中的名次，再点开正文引用核查出处。
- **上传资料。** 上传 [queues.pdf](document/examples/queues.pdf) 后提问「第 1 页 Figure 1 和 Figure 2 图框里的英文分别是什么？请标注出处。」可以核对 `BLUE QUEUE`、`RED QUEUE` 的出处，并在末尾的 `queues.pdf` 标签里查看同一文件的多条引用。

### 问答接口

`POST /api/ask` 以 `{"prompt":"…"}` 接收问题，通过 SSE 发送 `stage`、`recall`、`rerank`、`context`、可选的 `thinking`、正文 `delta` 与 `done`。`context.citations` 提供本轮引用标记 `marker`、展示编号 `reference` 和对应切片。中途失败用 `error` 结束。内置资料位于 `server/src/main/resources/corpus/`，可调整后重新构建运行。

### 图文绑定与索引恢复验证

- 从实验目录运行 `mvn -B -pl document -Dtest=DocumentParserTest#slidesLinkEachPictureToTextOnTheSameSlide test`，覆盖 `.ppt` 和 `.pptx` 的图片区域定位、同页文字绑定和跨页隔离。
- 用 `RAG_MODE=demo` 启动后，上传含配图和文字的演示文稿。检索配图所在页的文字，核对结果中的幻灯片编号及预览图片。再上传修改过的同名文稿，核对新旧内容切换。
- MVP 在检索前按 PostgreSQL 当前资料版本 过滤两路召回。被替换或写入失败的投影可能留在 ES 索引里。需要回收这些投影时，可将 MVP 切换到一个新的 `RAG_ES_INDEX` 并重启，由 PostgreSQL 中的向量重建当前数据。

## 4. 对照实验

两版 Web 的召回共用各自的问答和基准入口。计时边界、复现方式和结果见[混合召回实验](../rag-mvp/benchmark/实验记录与结论.md)。
