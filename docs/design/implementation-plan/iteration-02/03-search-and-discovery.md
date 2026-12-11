# I02-03 索引、检索与课程发现

**实施负责人：袁尚峰（iy88）**。负责本切片的前后端实现、契约交接、测试和验收证据。

## 责任和依赖

负责真实查询 Embedding、PostgreSQL 向量快照、Elasticsearch BM25/kNN 投影、核验及恢复、课程检索列表、首页和 Dashboard 的公开课程发现。消费 01 的冻结候选／当前资格、02 的冻结文本块／材料版本、04 的课程聚合。提交核验结果给 01/02，不修改两侧的业务版本指针。依 [混合检索设计](../../detailed-design/key-designs/课程与关联资料混合检索.md)、[公开发现设计](../../detailed-design/key-designs/课程分类与公开发现.md)及 [公共契约](00-public-contract.md)。

跨切片接合见[调用契约](cross-slice-contracts.md)。消费 01／02 活动资格限定召回，给 01／02 可核实的当前执行状态和精确 scope；向 04 提供发现组件、课程链接和模型调用事实。

## Embedding 调用与用量采集

- [百炼通用文本向量同步 API](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api) 原生 HTTP 返回：外层 `request_id`、`usage`、`output.embeddings[]`。MVP 默认 `qwen3.7-text-embedding-flash`：百炼文档列出 `usage.prompt_tokens` 和 `usage.total_tokens`，均为该请求的用量；其他已上线文本向量模型可能只提供 `total_tokens`。失败响应可提供 `code`、`message`、`request_id`；超时或中断不保证有请求号或用量。
- [ES MVP](https://github.com/iy88/se-course-project-2/tree/main/experiments/rag-mvp-elasticsearch) 实际走 DashScope Java SDK 底层同步接口，传 `model`、批量 `texts`、QUERY／DOCUMENT 及 1024 维；读取原始输出并按 `index`（兼容 `text_index`）重排。目前只从 SDK 结果取 `getOutput()`，没有保留外层请求号和 Token。I02 保持 MVP 的传输及索引兼容方式，在适配器保留外层响应，再把用量交给统一调用记录；不为统计改走兼容 API，不改向量排序逻辑。模型 ID 记录实际请求配置中的字符串，不从请求号或模型世代推断。
- 示例（脱敏字段与合成数字）：`{request_id:"provider-123",output:{embeddings:[{index:0,embedding:[0.1]}]},usage:{prompt_tokens:27,total_tokens:27}}`。此例的向量仅用于说明响应结构，非生产维度。测试同时覆盖缺 `prompt_tokens`、无 `usage`、失败和向量校验失败仍有用量。

复用模型服务的 `model_attempt` 调用事实和已发送语义，不另建一套 Embedding 指标。每次实际出站尝试一个内部 `callId`（对应稳定 attemptId），含 provider、model、operation=EMBEDDING、purpose=SEARCH_QUERY／COURSE_INDEX／MATERIAL_INDEX、startedAt、outcome、latencyMs、inputCount、dimensions、可空 providerRequestId、可空 errorCode、可空 retryOfCallId 和 Token。状态依 ST-06 判定；已授权但未确认发送不记已发送。批量 18 段仍只是一条实际请求，不把输入条数当调用次数。一次任务可以发送多批或重试，只有真实出站另计；缓存命中、MQ 重放未出站都不产生新调用。

供应商有用量但本地拒绝缺项或错维向量时，状态仍失败，已报告的用量保留。I02 的真实出站只接 Embedding；生成和重排仅确定共享字段与夹具，调用仍留给后续切片。不新增计费、预算 UI 或改变既定预算准入；搜索失败仍为 500，不返回部分命中。

03 提供可重放的成功、失败、未知用量夹具和只读端口给 04。字段与计数口径见[公共契约](00-public-contract.md#9-模型调用用量契约)。

## 建议交付顺序

1. 核对项目现有 ES 与模型接入、init、scope 管理、健康与演示配置；接入开发／生产共用的 `EMBEDDING_DIMENSIONS`（样例 `1024`），验证配置值受当前模型支持，查询／索引请求、PG 快照和 ES 映射一致；核对返回向量维度和新旧模型代隔离，使用真实依赖实测，不采用假向量作为运行时兜底。配置/诊断不暴露秘钥或私有文本；检索调用只上传查询词，不走 LLM 问答。
2. 交付投影映射及写入：课程公开摘要、公开章/节标题、私人节正文、材料版本切片；按候选快照、指纹、素材版本和模型代写隔离 scope。批量检查每项、刷新并验证数量和摘要；支持丢失后重建；不影响旧在线 scope。
3. 实现查询资格和批量反查：源版本、课程上线指针、分类/标签和有效节绑定筛选后召回，再按响应时资格复核；过期资格不能只删条目就宣称搜索完整。单料多课结果去重、截取权限允许摘要；混合排名不直接加 BM25 与 kNN 原始分；有界窗口分页，稳定同分顺序。
4. 匿名公开两路，登录三路；每路两种召回并行，同一查询向量复用；空关键词走 PG；非空关键词任何必须调用缺失则 500，UI 显示明确错误和重试。课程结果有可访问链接，资料只作命中来源，不能当独立结果。
5. 首页、Explore、Dashboard 复用目录和课程卡；兼容无分类、有效标签筛选、空态和移动端布局。人数批读，只在规定的投影显示；未知省略不写零。选课按下文已确认的规则，不接个人记录做推荐。03 只交发现组件；04 独占 Dashboard 页面壳并挂载该组件。

6. 接通真实 Embedding 出站与 `model_attempt` 记录；查询与批量索引共用适配器及字段映射。先发布脱敏夹具，不阻塞 04 的查询和页面。

## 独立验收

- 中文课程名、近义词、只命中章标题、只命中节正文、只命中关联资料的测试语料；检查登录/匿名和多分类多标签约束。匿名请求不访问私人 ES 投影，无账号信息/内部章节标识。
- 共用资料关联 A/B，C 为草稿：登录只出现 A/B，资料非独立结果；一课多切片只得一张卡。切换、撤下或重建期间不能看到失效版。
- 注入单一路超时、向量代不一致、ES bulk 部分失败或缺失/错误摘要，分别验证 500 或阻止发布；空词仍是独立 PG 浏览，不被伪称为搜索降级。
- 实测真实向量/ES 的核验、重建与检索；截图公开首页、Explore、登录和匿名结果、Dashboard 发现、无结果、失败及窄屏。储存/查询日志只记录关联 ID、耗时和脱敏原因。

- 覆盖批量只记一次、每次真实重试单独记录、未出站重放不计、本地拒绝错维向量仍保留实报用量。CI 使用脱敏响应，不使用真实密钥。

首页与 Dashboard 的发现结果每个分类按首次成功上线时间倒序（同时间按 courseId ASC）；更新或重新上线不重置首次时间。首页和 Dashboard 各用暂定的前端代码常量 4，按分类请求 `limit=4`，不增加前端配置项。后端只使用共享分页上限 `PAGINATION_MAX_ITEMS`，不对发现接口写死 4；不足按实际数量，更多走分类入口。标签组内 OR，分类与标签组 AND；按 [联调样例](contract-fixtures.md) 实现匿名／登录投影和双路／三路召回验收。

03 唯一实现索引任务执行、attempt、自动重试时序和核验回执：课程／资料索引暂态失败，首次尝试后自动重试最多 3 次（5／30／120 秒）。01／02 负责管理员重试受理与业务资格复核、应用回执和业务版本切换；03 不切业务指针，不接管 02 的提取任务重试。内容或目录冲突、候选失效不重试。用测试时钟验证时序及耗尽结果。

首批共享层由 03 单独落库，按 [唯一写入责任](README.md#唯一写入责任与并行开工) 同步 OpenAPI、生成类型、夹具、全局分页、路由及公共入口；领域行为不写进共享接缝。
