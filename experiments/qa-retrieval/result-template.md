# QA 检索实验记录（真实执行待填）

> 未运行真实模型/真实检索时保持本模板原样并明确标注“无真实执行证据”；不得把合成样例或估算值填入真实结果表。

| 字段 | 内容 |
|---|---|
| 输入基线 / 分支 | d43cc081c764e1d24eac2c35634d7b72a9b0ee10 / 待填 |
| 环境与模型版本 | 待填（模型 ID、Embedding 模型/维度、Reranker 模型、索引代） |
| 授权 trace 与人工标签路径 | 待填（脱敏；不得包含凭据或原文敏感内容） |
| 执行来源 | `real_provider` / `replay_real_trace` / `NO_REAL_EXECUTION`：待填 |
| 组别与有效样本 | 每组（model+mode+category）有效非预热样本数：待填；需 >=30 才能正式比较 |
| 阈值/历史权重候选 | 待填（脚本输出全部候选，负责人选择，不在本模板内代选） |
| Recall@k / 覆盖 / 引用精度 / 重排收益 | 待填（引用 report.json/Markdown） |
| TTFT p50/p95、分段延迟、Token | 待填（未知不得记为 0） |
| 失败与预热 | 待填（失败码计数、预热数） |
| 结论与证据缺口 | 待填；没有真实执行时写明 `MISSING_REAL_EXECUTION` |

复现命令：

```sh
python3 experiments/qa-retrieval/benchmark.py --traces <authorized.jsonl> --labels <labels.jsonl> --out <dir> --thresholds <...> --min-valid 30
```
