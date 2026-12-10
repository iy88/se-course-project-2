# I02 模型用量：百炼 Embedding 与管理端

## 供应商字段与 MVP 复用

- [百炼通用文本向量同步 API](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api) 原生 HTTP 返回：外层 `request_id`、`usage`、`output.embeddings[]`。MVP 默认 `qwen3.7-text-embedding-flash`：百炼文档列出 `usage.prompt_tokens` 和 `usage.total_tokens`，均为该请求的用量；其他已上线文本向量模型可能只提供 `total_tokens`。失败响应可提供 `code`、`message`、`request_id`；超时或中断不保证有请求号或用量。
- [ES MVP](https://github.com/iy88/se-course-project-2/tree/main/experiments/rag-mvp-elasticsearch) 实际走 DashScope Java SDK 底层同步接口，传 `model`、批量 `texts`、QUERY／DOCUMENT 及 1024 维；读取原始输出并按 `index`（兼容 `text_index`）重排。目前只从 SDK 结果取 `getOutput()`，没有保留外层请求号和 Token。I02 保持 MVP 的传输及索引兼容方式，在适配器保留外层响应，再把用量交给统一调用记录；不为统计改走兼容 API，不改向量排序逻辑。模型 ID 记录实际请求配置中的字符串，不从请求号或模型世代推断。
- 示例（脱敏字段与合成数字）：`{request_id:"provider-123",output:{embeddings:[{index:0,embedding:[0.1]}]},usage:{prompt_tokens:27,total_tokens:27}}`。此例的向量仅用于说明响应结构，非生产维度。测试同时覆盖缺 `prompt_tokens`、无 `usage`、失败和向量校验失败仍有用量。

## 记录与边界（I02-03 → I02-04）

复用模型服务的 `model_attempt` 调用事实和已发送语义，不另建一套 Embedding 指标。每次实际出站尝试一个内部 `callId`（对应稳定 attemptId），含 provider、model、operation=EMBEDDING、purpose=SEARCH_QUERY／COURSE_INDEX／MATERIAL_INDEX、startedAt、outcome、latencyMs、inputCount、dimensions、可空 providerRequestId、可空 errorCode、可空 retryOfCallId 和 Token。状态依 ST-06 判定；已授权但未确认发送不记已发送。批量 18 段仍只是一条实际请求，不把输入条数当调用次数。一次任务可以发送多批或重试，只有真实出站另计；缓存命中、MQ 重放未出站都不产生新调用。

`tokensIn` 仅取供应商 `prompt_tokens`，`totalTokens` 取 `usage.total_tokens`；Embedding 没有文本生成输出，`tokensOut=null`，不把向量长度当 Token、不把只返回总量的响应伪造为拆分用量。总用量缺失记未知，不补 0；`unknownUsage` 计无总量的已发送调用。供应商有用量但本地拒绝缺项或错维向量时，状态仍失败，已报告的用量保留。汇总按真实已知字段分别求和，无已知值返回 null。这里只做平台观测，不新增计费、预算 UI 或改变既定预算准入，也不纳入 MVP 问答和重排。搜索失败口径仍为既定 500，不因统计而返回部分命中。

## 管理端操作与 API（I02-04）

- 管理端导航「模型用量」，页面顶部横排时间、模型 ID、用途、结果。模型下拉取已登记的实际模型 ID（多供应商以 provider+model 分组），明细随筛选刷新并回第 1 页；支持清除。模型号与供应商请求号分别显示，不混称。
- 同一筛选下上方显示已发送、成功、失败、结果不明、重试、已知总 Token、用量未知条数及按模型汇总。下方分页明细：时间、模型 ID、用途、状态、耗时、输入条数、Token、供应商请求号。输入／输出仅展示有意义的已知字段，未知显示「—」，实际 0 才显示 0。展开查看内部调用号、是否重试、维度、稳定错误码；不回显正文、向量、API Key、签名 URL 或原始供应商报错。
- 复用 ST-06 `GET /api/v1/admin/llm-calls/summary`；ST-07 `GET /api/v1/admin/llm-calls` 查询逐请求明细。两者共用半开窗口 `[from,to)`、`model?`（精确模型 ID）、`purpose?`、`outcome?`。明细沿用 `page,size` 和约定的全站分页上限，按时间和内部调用 ID 倒序，返回 `{items,page,size,total,hasNext,asOf}`。401/403 不读；无数据与查询失败分别显示。模型下拉的选项取同一时间窗的未过滤 `byModel`，切换当前模型时仍保留其他选项。
- I02-03 负责适配器、真实出站的记录写入和共享只读端口夹具；I02-04 负责聚合、查询 API、管理页面和权限测试。I02-05 用真实百炼响应走一次查询、一次批量索引，与详情和汇总交叉核对；默认 CI 使用脱敏响应夹具、不用真实密钥。
