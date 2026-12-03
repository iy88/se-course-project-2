# Project2 RAG 实验台

实验目录为 `experiments/rag-mvp/`。后端使用 Java 27、Spring Boot 4.1.2、Spring AI、官方 DashScope Java SDK 和 PostgreSQL 18 / pgvector。页面由 Rsbuild 构建，直接由本地 Spring Boot 进程提供。

## 1. 配置百炼

在实验目录创建或打开 `.env`。如果刚检出分支，可以先运行 `cp .env.example .env`。

```dotenv
DASHSCOPE_WORKSPACE_ID=你的业务空间ID
DASHSCOPE_API_KEY=你的APIKey
DASHSCOPE_REGION=cn-beijing
```

在百炼控制台切换到目标业务空间，在「业务空间详情」复制 Workspace ID，在「API Key」获取同地域的 Key。每行一个 `KEY=value`，值两边无需加引号。后端根据空间和地域生成 `https://<空间ID>.<地域>.maas.aliyuncs.com/api/v1`，启动时读取 `.env`。实际凭据文件已加入 Git 忽略规则。

默认模型为 `qwen3.8-flash`、`qwen3.7-text-embedding-flash` 和 `qwen3.7-text-rerank`。如果业务空间在其他地域，请将 `DASHSCOPE_REGION` 改成对应地域代码。 [百炼业务空间地址和模型 API](https://help.aliyun.com/zh/model-studio/qwen-api-via-dashscope)

Embedding 通过官方 SDK 的底层同步接口接收原始输出。Flash 模型返回 `index`，适配器兼容旧接口的 `text_index`，按输入序号把向量分配给切片。

## 2. 启动

从本目录执行。首次建库时用 `bash database/init.sh`，已经看到 `project2_rag`、扩展版本和距离 `1` 时可以直接构建。默认连接 `127.0.0.1:5432/project2_rag`，用当前 macOS 用户登录。如果本地 PostgreSQL 要求其他角色或密码，请在 `.env` 填 `RAG_DB_USER`、`RAG_DB_PASSWORD`。

```bash
pnpm --dir web install --frozen-lockfile
pnpm --dir web build
mvn -B install
java -jar server/target/rag-server-0.1.0-SNAPSHOT.jar
```

在 VS Code 中打开实验目录，使 Java 扩展从顶层 `pom.xml` 导入三个 Maven 模块。`mvn -B install` 会先构建各模块并将模块 JAR 安装到本机 Maven 仓库。已有项目提示 POM 变更时，刷新 Maven 项目以加载新的类路径。

打开 [本地实验台](http://127.0.0.1:8092/)。实验台初次启动会从 classpath 读取六份虚构课程资料，按二级标题切片，批量生成 1024 维向量。语料或 Embedding 配置有变化时会创建新的索引代次。

重新打包前先在运行后端的终端按 `Ctrl+C`。Spring Boot 进程在运行期间会继续从启动时的 JAR 读取类和资源。

想先测试界面，可以用 `RAG_MODE=demo java -jar server/target/rag-server-0.1.0-SNAPSHOT.jar`。演示模式使用同一个 PostgreSQL 和 SSE 路径，以本地字符向量、重叠打分和固定格式回答验证交互。

## 3. 业务流程

打开 [本地实验台](http://127.0.0.1:8092/) 后，可以直接用内置课程资料提问，也可以先上传自己的文件。页面右上角显示当前可检索的切片总数。

### 资料入库

1. **选择文件。** 在「资料入库」选择一份 PDF、Word、PowerPoint、Excel、PNG、JPEG、Markdown 或 TXT，点击「上传并索引」。单文件上限为 20 MiB。文件为空、无法解析或加密时，页面会提示原因。
2. **提取文字和位置。** 系统在本机读文件，把正文、表格等内容拆成可检索的片段。每段记录在原文件中的位置，例如 PDF 页码、幻灯片编号、工作表行号或段落位置。
3. **把图片关联到相应片段。** 例如，PDF 里的插图可以关联同页相邻的图题和附近的正文。独立图片会用文件名形成一个可检索的片段。扫描页可以保留图片，当前尚无 OCR，图中文字无法作为正文参与检索。
4. **生成向量并入库。** 百炼的 `qwen3.7-text-embedding-flash` 为切片文字生成用于相似度检索的向量。本地数据库保存切片、向量、来源位置、提取出的图片及图文关联。上传原件在处理结束后释放，流程无需 OSS。
5. **查看入库结果。** 页面显示文件名、切片数、配图出现次数和解析警告。文件名、内容和解析规则都相同则复用已有索引。同名文件内容有变化时，新版本完整入库后再替换旧版本。

### 提问、检索和生成

1. **提交问题。** 在 Prompt 框输入问题，或用页面示例填入问题，再点击「检索并回答」。每次提交都会根据当前问题和可检索资料重新查找证据。
2. **召回最多 8 条切片。** 系统先把问题转成向量，在内置和上传资料中找与问题最相近的片段。右侧「召回结果」显示名次、相似度和来源。展开单条可看原文和关联图片。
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

## 4. 耗时与召回压测

本次实验的基线、对照结果及正式项目设计要点见 [实验记录与结论](benchmark/实验记录与结论.md)。

成功结束的 `done` SSE 事件包含 `timingsMs`，记录查询 Embedding、pgvector JDBC、召回总耗时、重排、上下文拼装、模型首段、完整生成及服务端总耗时。`benchmark/live.py` 同时从本机 HTTP 客户端记录首段和结束时间。

在真实百炼模式启动后运行：

```bash
python3 benchmark/live.py --output /tmp/project2-rag-live.json
```

`benchmark/recall.py` 在临时 PostgreSQL 实例执行 `CorpusIndex` 的原始 Top-8 查询。它生成 1,000 份各 1 MiB 的 Markdown，为每个约 4 KiB 的切片生成固定种子的 1024 维向量，并通过 binary COPY 入库。临时数据和实例退出时清理。大语料压测用于观察精确召回延迟及吞吐，JSON 包括运行参数、逐请求样本和查询计划。

```bash
python3 -m venv /tmp/project2-rag-bench
/tmp/project2-rag-bench/bin/pip install numpy 'psycopg[binary]'
/tmp/project2-rag-bench/bin/python benchmark/recall.py --output /tmp/project2-rag-recall.json
```

在同一套临时数据上对照精确召回与 HNSW 余弦索引。报告包含索引构建时间和大小、各并发档的延迟和吞吐量，以及 HNSW 候选与精确 Top-8 的重合率。若 PostgreSQL 默认选择全表扫描，脚本仅在压测连接上调整规划设置，并在报告的 `planner_settings` 中注明。

```bash
/tmp/project2-rag-bench/bin/python benchmark/recall.py --queries 48 --samples 64 \
  --hnsw-ef-search 40 100 200 400 800 --output /tmp/project2-rag-hnsw.json
```

加 `--corpus short` 可生成每份 256 条带编号的虚构课程短记录。默认 1,000 份，共 256,000 个切片。短文本和 1 MiB 语料使用相同随机种子的向量与查询，便于对照正文长度对数据库召回的影响。这个压测使用临时 PostgreSQL 实例，无需调用百炼。

精确查询的并行对照可以为每条查询分别设置 `0`、`2`、`4` 个并行工作进程。在各并发档比较延迟和吞吐，记录执行计划，并校验同一个查询在各配置下得到完全相同的 Top-8 和顺序。设置只作用于临时实例。

```bash
/tmp/project2-rag-bench/bin/python benchmark/recall.py --corpus short --queries 48 --samples 64 \
  --parallel-workers 0 2 4 --output /tmp/project2-rag-parallel.json
```

## 5. 文档解析与图文关联

上传索引按 Embedding 配置隔离，本地演示与百炼模式分别入库。

`POST /api/documents` 用 `multipart/form-data` 的 `file` 字段入库。`POST /api/documents/parse` 预览解析结果，默认 `assets` 为空，`includeAssets=true` 时返回以 SHA-256 为键的 Base64 图片。

```bash
curl --fail-with-body -sS -F 'file=@document/examples/queues.pdf' \
  http://127.0.0.1:8092/api/documents/parse
```

| 资料 | 提取与定位 | 图片关联 |
| --- | --- | --- |
| PDF | PDFBox 提取可选中文字、页码和页内区域 | 同页优先关联相邻图题，并可关联距离较近的正文。位置按裁剪和旋转后的可见页归一化。仅图页保留页码和图像 |
| DOC、DOCX | POI 提取正文段落，DOCX 保留表格行列路径 | 段落内嵌图和相邻图题；DOC 使用可识别的行内图片 |
| PPT、PPTX | POI 提取幻灯片文本和表格内容 | 按幻灯片关联嵌图，普通形状保留页内区域 |
| XLS、XLSX | 工作表名称、行号、单元格地址与显示文本，公式读取保存时的缓存值 | 按内嵌图片的起始单元格关联同一工作表的行 |
| PNG、JPEG | 以文件名形成图片来源切片 | 切片直接关联图片 |
| Markdown、TXT | UTF-8 正文切片 | 文本预览 |

每段正文最长 1,200 个 Unicode 字符，切片和图像出现位置分别用 `c1`、`i1` 形式编号。`links` 给出 `chunkId`、`imageId`、顺序和关联方式。同一图出现多次会保留各自的位置，图像字节按内容摘要共享。`sourceSha256` 标记原件内容，`processingVersion` 标记解析规则版本。预览单份文件上限为 20 MiB，PDF 页、幻灯片和工作表最多处理前 200 个，遇到图片或正文预算时通过 `warnings` 说明部分提取。

发送给模型的配图与切片来自同一版本，每张最多 3 MiB，单轮合计最多 6 MiB。DashScope 请求为每张图附上来源编号，再以独立的图片内容项发送。返回浏览器的 `context.images` 提供同源预览地址与引用编号。扫描 OCR、复杂矢量图的独立切分和复杂版式阅读顺序属于后续验证范围。
