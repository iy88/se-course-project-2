# I02 模型用量：百炼 Embedding 与管理端

## 供应商字段与 MVP 复用

- [百炼通用文本向量同步 API](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api) 原生 HTTP 返回：外层 `request_id`、`usage`、`output.embeddings[]`。MVP 默认 `qwen3.7-text-embedding-flash`：百炼文档列出 `usage.prompt_tokens` 和 `usage.total_tokens`，均为该请求的用量；其他已上线文本向量模型可能只提供 `total_tokens`。失败响应可提供 `code`、`message`、`request_id`；超时或中断不保证有请求号或用量。
- [ES MVP](https://github.com/iy88/se-course-project-2/tree/main/experiments/rag-mvp-elasticsearch) 实际走 DashScope Java SDK 底层同步接口，传 `model`、批量 `texts`、QUERY／DOCUMENT 及 1024 维；读取原始输出并按 `index`（兼容 `text_index`）重排。目前只从 SDK 结果取 `getOutput()`，没有保留外层请求号和 Token。I02 保持 MVP 的传输及索引兼容方式，在适配器保留外层响应，再把用量交给统一调用记录；不为统计改走兼容 API，不改向量排序逻辑。模型 ID 记录实际请求配置中的字符串，不从请求号或模型世代推断。
- 示例（脱敏字段与合成数字）：`{request_id:"provider-123",output:{embeddings:[{index:0,embedding:[0.1]}]},usage:{prompt_tokens:27,total_tokens:27}}`。此例的向量仅用于说明响应结构，非生产维度。测试同时覆盖缺 `prompt_tokens`、无 `usage`、失败和向量校验失败仍有用量。

## 记录与边界（I02-03 → I02-04）

复用模型服务的 `model_attempt` 调用事实和已发送语义，不另建一套 Embedding 指标。每次实际出站尝试一个内部 `callId`（对应稳定 attemptId），含 provider、model、operation=EMBEDDING、purpose=SEARCH_QUERY／COURSE_INDEX／MATERIAL_INDEX、startedAt、outcome、latencyMs、inputCount、dimensions、可空 providerRequestId、可空 errorCode、可空 retryOfCallId 和 Token。状态依 ST-06 判定；已授权但未确认发送不记已发送。批量 18 段仍只是一条实际请求，不把输入条数当调用次数。一次任务可以发送多批或重试，只有真实出站另计；缓存命中、MQ 重放未出站都不产生新调用。

| 模型类型与配置 | 输入 `tokensIn` | 输出 `tokensOut` | 总量 `totalTokens` |
| --- | --- | --- | --- |
| 生成 `GENERATION`：`qwen3.8-flash`（开发／生产样例） | `usage.input_tokens` | `usage.output_tokens` | `usage.total_tokens`，缺失保持 null |
| 向量 `EMBEDDING`：`qwen3.7-text-embedding-flash` | `usage.prompt_tokens` | 不适用，null | `usage.total_tokens` |
| 重排 `RERANK`：`qwen3.7-text-rerank` | `usage.prompt_tokens` | 不适用，null | `usage.total_tokens` |

字段按提供方原样映射，不用字符数、向量长度、返回文档数或 `totalTokens - tokensIn` 反推。多模态输入按供应商提供的输入总量展示，图像等细分字段不重复相加。供应商未给总量时不把输入输出的加和冒充原报总量。每条保留 `operation`，前端将生成请求的缺失数值显示为「未知」，将向量／重排的输出显示为「不适用」；只有供应商实报 0 才显示 0。汇总对三列分别求已知值，无已知值保留 null；`unknownUsage` 按缺原报总量统计，不因输出不适用而加一。

[百炼多模态生成](https://help.aliyun.com/zh/model-studio/qwen-api-via-dashscope) · [文本向量 API](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api) · [重排序 API](https://help.aliyun.com/zh/model-studio/text-rerank-api)。

供应商有用量但本地拒绝缺项或错维向量时，状态仍失败，已报告的用量保留。I02 的真实出站只接 Embedding；生成和重排仅确定共享字段与夹具，调用仍留给后续切片。不新增计费、预算 UI 或改变既定预算准入；搜索失败仍为 500，不返回部分命中。

## 管理端操作与 API（I02-04）

- 管理端导航「模型用量」，页面顶部横排时间、模型 ID、用途、结果。模型下拉取已登记的实际模型 ID（多供应商以 provider+model 分组），明细随筛选刷新并回第 1 页；支持清除。模型号与供应商请求号分别显示，不混称。
- 同一筛选下上方显示已发送、成功、失败、结果不明、重试、已知总 Token、用量未知条数及按模型汇总。下方分页明细：时间、模型 ID、用途、状态、耗时、输入条数、Token、供应商请求号。明细和汇总分开呈现输入、输出、总量：数值缺失显示「未知」，Embedding／重排的输出显示「不适用」，供应商报告的 0 照实显示。展开查看内部调用号、是否重试、维度、稳定错误码；不回显正文、向量、API Key、签名 URL 或原始供应商报错。
- 复用 ST-06 `GET /api/v1/admin/llm-calls/summary`；ST-07 `GET /api/v1/admin/llm-calls` 查询逐请求明细。两者共用半开窗口 `[from,to)`、`model?`（精确模型 ID）、`purpose?`、`outcome?`。明细沿用 `page,size` 和约定的全站分页上限，按时间和内部调用 ID 倒序，返回 `{items,page,size,total,hasNext,asOf}`。401/403 不读；无数据与查询失败分别显示。模型下拉的选项取同一时间窗的未过滤 `byModel`，切换当前模型时仍保留其他选项。
- I02-03 负责适配器、真实出站的记录写入和共享只读端口夹具；I02-04 负责聚合、查询 API、管理页面和权限测试。I02-05 用真实百炼响应走一次查询、一次批量索引，与详情和汇总交叉核对；默认 CI 使用脱敏响应夹具、不用真实密钥。

## Token 字段夹具

- 生成：`input_tokens=22, output_tokens=17, total_tokens=39` → `22 / 17 / 39`；没有总量的多模态响应，总量留空并标未知。
- 向量：`prompt_tokens=27, total_tokens=27` → `27 / 不适用 / 27`；重排：`prompt_tokens=79, total_tokens=79` → `79 / 不适用 / 79`。分别为两类操作，不因两列数值相同把总量重复相加。
- 只收到 `total_tokens=12` → 输入未知、总量 12；已发送但没拿到 usage → 可用的用量字段未知。Embedding／重排的输出仍是不适用。
