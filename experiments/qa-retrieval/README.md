# QA 多轮检索与重排离线实验

[实验记录与结果](result.md) · [复验记录模板](result-template.md)

本目录提供**无外部调用**的可复现实验工具，用于消费经授权的真实执行 trace 与人工标签，比较检索规划（rewrite）、BM25/kNN、RRF、真实 Rerank 与证据选择的收益，并扫描重排阈值/历史权重。脚本不会读取 `.env`、不会调用模型、OSS、GitLab/SSH/SFTP 或 Docker，也不会自动选择生产阈值。

此对照工具目录未附带 Rewrite ON/OFF 的真实端到端轨迹。独立的固定候选集真实重排结果见[重排预选实验](../qa-rerank-pilot/README.md)。`fixtures/synthetic-smoke-*` 仅用于验证输入输出格式，全部标记 `execution_evidence: "synthetic"`，不能作为质量证据或上线依据。结果模板见 `result-template.md`。

## 输入

`--traces`：授权 trace JSONL，每行至少包含：

| 字段 | 说明 |
|---|---|
| `run_id`, `question_id`, `model`, `mode`, `category` | `category` 限 `multi_turn`、`composite`、`switch`、`weak_relevance`、`multimodal`、`missing_evidence` |
| `execution_evidence` | `real_provider`、`replay_real_trace` 或 `synthetic`；缺失/其他值记为 `REAL_EXECUTION_UNCONFIRMED` |
| `warmup` | 预热样本单独计数，不计入有效样本和正式比较 |
| `status`, `failure_code` | `ok`、`error`、`timeout`；失败单独计数并按失败码汇总 |
| `ttft_ms`, `stage_ms` | 实际首段与各阶段耗时（ms；未知用 `null`） |
| `stage_ms.plan/embed/search/rerank/media/generate` | 分段延迟 |
| `tokens` | `plan_input`、`plan_output`、`query_input`、`rerank_input`、`generation_input`、`generation_output`、`generation_cache_hit`（未知用 `null`，不能伪装 0） |
| `retrieved` | 有序候选列表；每项含 `evidence_id`、`rerank_score`、可选 `rrf_score`、`queries`、`channels`、`facts`、`rrf_terms` |
| `selected_evidence_ids` / `cited_evidence_ids` | 实际发送证据与最终引用证据（或从人工标签读取引用） |
| `rrf_terms` | 可选；`{query,channel,rank,historical}`，用于历史权重扫描时重算预重排 RRF 分数与历史增强贡献 |

`--labels`：人工标签 JSONL，按 `question_id` 关联，包含：

```json
{"question_id":"q1","relevant_evidence_ids":["e1"],"required_facts":["f1"],
 "fact_evidence":{"f1":["e1"]},"cited_evidence_ids":["e1"]}
```

也支持把同样对象放在 trace 行的 `labels` 字段中。标签由人工/授权标注提供；脚本不推断相关性。

## 指标

- Recall@k（默认 k=1,3,4,8；`relevant_evidence_ids` 为空时该样本不计入均值并输出 `defined_n`）。
- 证据事实覆盖率（按 `required_facts`/`fact_evidence`；缺失证据类别可得到 0 覆盖）。
- 引用精度（引用证据中相关证据占比；无引用时为 `null`，不计入均值）。
- 重排收益：重排前后 Recall@4 与 MRR@4 的差值（RRF/预重排顺序对比重排顺序）。
- TTFT p50/p95、各阶段延迟 p50/p95、各类 Token 的已知总和/均值及未知计数（不把未知当 0）。
- 失败码与数量、预热数量、缺失标签数量、执行来源。
- 按 `model + mode + category` 分组输出，并提供 `model + mode` 汇总。

## 阈值与历史权重扫描

脚本始终包含 `uncalibrated`（不设重排阈值，保持旧行为），再扫描 `--thresholds`：

```sh
python3 experiments/qa-retrieval/benchmark.py \
  --traces /path/to/authorized-traces.jsonl \
  --labels /path/to/human-labels.jsonl \
  --out experiments/qa-retrieval/runs/run-001 \
  --thresholds 0.2,0.4,0.6,0.8 \
  --history-weights 0.0,0.25,0.5 \
  --ks 1,3,4,8 --min-valid 30
```

`--thresholds auto` 会从 trace 中记录的真实重排分数生成候选值；脚本会列出所有候选值的结果，**不选择、不推荐也不替换负责人决定阈值**。历史权重扫描仅在候选带有 `rrf_terms` 时重新计算预重排排序；没有该字段时明确输出 `not_applicable_missing_rrf_terms`，不会伪造扫描结果。阈值过滤和证据选择按确定的脚本规则模拟（阈值过滤后按事实覆盖优先、再按重排顺序选最多 `--top-k` 条），实际生产选择行为以相应代码与 trace 为准。

## 正式比较门槛与证据缺口

- 每组（`model + mode + category`）有效样本 = 非预热、`status=ok`、有标签、且执行来源可确认真实（`real_provider`/`replay_real_trace`）。有效数不足 `--min-valid`（默认 30）时标 `group_threshold_met=false` / `formal_comparison=false`，警告 `INSUFFICIENT_SAMPLES_LT_30_PER_GROUP`。
- `model + mode` 汇总仅在六个类别全部存在且每类均达到门槛、执行来源均真实时标 `formal_comparison=true`；缺少类别或不足样本明确列出。
- 任何 `synthetic`/未知来源会使 `execution_status` 为 `NO_REAL_EXECUTION`/`REAL_EXECUTION_UNCONFIRMED`，`real_execution=false`，警告 `SYNTHETIC_FIXTURE_NO_REAL_EXECUTION`/`REAL_EXECUTION_UNCONFIRMED`。这表示本脚本没有真实执行证据。
- 未实际运行真实模型、真实检索、真实 trace 或任何 CI 检查时，不得在交接材料声称通过或填写虚构指标。

## 合成冒烟样例

`fixtures/synthetic-smoke-traces.jsonl` 与 `fixtures/synthetic-smoke-labels.jsonl` 覆盖六类问题及预热/失败/历史权重字段，仅用于验证脚本：

```sh
python3 experiments/qa-retrieval/benchmark.py \
  --traces experiments/qa-retrieval/fixtures/synthetic-smoke-traces.jsonl \
  --labels experiments/qa-retrieval/fixtures/synthetic-smoke-labels.jsonl \
  --out experiments/qa-retrieval/runs/synthetic-smoke \
  --thresholds 0.2,0.5,0.8
```
