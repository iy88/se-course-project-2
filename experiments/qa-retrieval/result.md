# 问答检索实验与评估脚本验证

## 真实模型实验

[重排预选实验](../qa-rerank-pilot/README.md)按 6 份课程材料构建 14 个候选片段。百炼 `qwen3.7-text-rerank` 预热 1 次，64 次有效请求全部成功，客户端耗时 p50 为 230.5 毫秒，p95 为 436 毫秒，总用量 76,164 Token。固定候选集预选阈值为 0.60。

[PLAN 实测记录](../qa-rerank-pilot/plan_comparison_result.json)使用 `ebc638f` 的提示词、`qwen3.8-flash`、`qwen3.7-text-embedding-flash` 和 Elasticsearch 9.5.7。每题各执行一次原问题检索和一次补充查询检索。BM25 与 kNN 分别取最多 6 段，RRF 合并后重排，最终最多保留 4 段。

| 样例 | 原问题标注命中 | 补充查询标注命中 | PLAN 耗时 | PLAN 用量 |
|---|---:|---:|---:|---:|
| 指代追问 | 1/1 | 1/1 | 951 毫秒 | 155 Token |
| 复合追问 | 2/2 | 2/2 | 1,788 毫秒 | 284 Token |

两题均保留全部标注证据，入选的未标注片段合计从 3 段降到 0 段。该对照覆盖文本检索和证据选择，样本量为两题。完整回答的引用精度和生成时延需按各自样本统计。

## 2026-12-24 离线脚本验证

在 `109bc433` 使用[合成轨迹](fixtures/synthetic-smoke-traces.jsonl)和[样例标签](fixtures/synthetic-smoke-labels.jsonl)运行 [benchmark.py](benchmark.py)，读取 14 条轨迹和 6 条标签。扫描阈值 0.2、0.5、0.8 和原始配置。

| 模式 | 有效样例 | 预热 | 模拟失败 | 覆盖类别 |
|---|---:|---:|---:|---:|
| rewrite_off | 6 | 0 | 0 | 6 |
| rewrite_on | 6 | 1 | 1 | 6 |

脚本生成 JSON 和 Markdown 两份报告，正确分离预热与失败样本，输出 `NO_REAL_EXECUTION`。本轮验证了评估脚本的统计行为。正式对照要求每组至少 30 个有效真实样本，当前两题预选记录与合成样例分别保留。
