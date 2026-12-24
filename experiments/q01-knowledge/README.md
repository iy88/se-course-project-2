# Q-01 百炼 Knowledge 版本实验操作手册

[实验记录与结果](result.md) · [复验记录模板](result-template.md)

## 已验证的结果

| 场景 | 关键观察 |
|---|---|
| 同名文件上传与导入 | 仅上传 V2 时索引清单仍有 2 篇，显式导入后增至 3 篇。多个版本可同时被召回。 |
| 重复导入同一个 V3 | 提交生成新任务。该文档切片数保持 1，切片 ID 保持一致。 |
| 旧版晚到 | 索引文档数由 2 增至 3。旧版 V1 可在无过滤查询中排第一，按文档 ID 或标签过滤可排除旧版。 |
| 删除与同步 | 实际隔离库开启类目同步，删除源文件后观察到索引清单和召回结果联动。结论适用于该配置。 |

实验使用 V1、V2、V3 三份同名合成文件和一份独立对照。83 份原始响应保存在项目外的本地 evidence 归档。新运行的响应写入本地忽略目录 `runs/`。 [Q-01](../../docs/design/decisions/questions/Q-01-LLM与RAG选型.md#已有实验)

## 现在准备什么

1. 在百炼北京地域准备一个独立测试业务空间。创建仅用于该空间的百炼 API Key。记录业务空间 ID，不要把 Key 发到聊天、写进项目文件或提交到 Git。
2. 在**数据集**上传 [V1](fixtures/v1/课程资料审核规则.txt) 和[独立对照文件](fixtures/control/独立课程资料审核规则.txt)。如页面未显示文件 ID，可先完成建库，稍后按下文补录。
3. 在**知识管理**新建一个文档搜索知识库，例如 `q01-version-test`。选择平台存储，关闭 Wiki 和自动同步，按文件显式导入上述两份文件。使用固定切片和 Embedding 设置，记录知识库 ID、导入任务 ID、配置及时间。V2 和 V3 后续再上传。
4. **知识检索**服务用于第二条对照路径。完成首次底层检索后，创建只绑定该库的检索服务，关闭查询改写，固定单轮及召回参数，发布并记录服务 ID。它是 `agent_id`，与知识库 ID 不同。

需要配置的值只有业务空间 ID、知识库 ID，以及走服务对照时的检索服务 ID。脚本运行时会对 API Key 做不回显提示；如果本机已注入 `DASHSCOPE_API_KEY`，会自动使用。数据上传、导入与删除在控制台进行，取证脚本只执行查询。首轮无需开通知识问答，也无需配置额外数据连接器。

[快速开始](https://docs.bailian.console.aliyun.com/zh/model-studio/rag/quickstart) · [服务渠道](https://help.aliyun.com/zh/model-studio/rag/channels)

## 数据集文件和知识库文档 ID

数据集保留源文件（`fileId`）；知识库导入后维护文档（`doc_id`）、切片和检索索引，平台存储是知识库索引的存储选项。两种 ID 的字符串有时相同，按各自接口记录。已建库可以先取知识库文档列表和召回基线。数据集页面未显示文件 ID 时，用知识库文档列表中返回的来源类目 `categoryId`（若未返回，运行 `python3 probe.py categories KB-V01-categories` 列出类目名称和 ID；若已知数据集 ID，可加 `--connector` 缩小范围），再用 `python3 probe.py files KB-V01-source --category '类目 ID'` 获取 `fileId`；有下一页时用 `--next-token`。不要用知识库 ID、数据集 ID 或文件名代替类目 ID。删除索引文档会清除它的切片，源文件保留；删除源文件不会自动清理已导入的索引文档，KB-V03 仍记录实际结果。[数据集文件列表](https://help.aliyun.com/zh/model-studio/rag-api-list-file) · [知识库文档列表](https://help.aliyun.com/zh/model-studio/rag-api-list-documents) · [两类删除](https://help.aliyun.com/zh/model-studio/cli/rag)

## 怎么取证

在本目录运行，替换示例 ID。以下配置仅用于当前终端：

```sh
export BAILIAN_WORKSPACE_ID='你的测试业务空间 ID'
export BAILIAN_INDEX_ID='你的实验知识库 ID'
python3 probe.py documents KB-V01-inventory
python3 probe.py job KB-V01-import --job '导入任务 ID'
python3 probe.py retrieve KB-V01-baseline --top-k 5
python3 probe.py retrieve KB-V01-control --control

export BAILIAN_SEARCH_SERVICE_ID='已发布的检索服务 ID'
python3 probe.py search KB-V01-service
```

命令可重复执行，每次生成一份带 UTC 时间的 JSON，保存在本地 `runs/`。脚本打印 HTTP 状态、请求 ID和命中标记。版本映射以真实返回的文档标识为准，标记仅用来确认内容。原始响应可能包含资源地址等元数据，只分享脱敏后的结果。

| 步骤 | 控制台操作 | 每步至少记录 |
|---|---|---|
| KB-V01 | 导入 V1 与独立对照，等待处理 | 上传两份文件 ID、任务状态、文档列表、首次召回时间。共享课件问题应命中 A17／2 天，独立对照题应命中 D40。 |
| KB-V02 | 先同名上传 [V2](fixtures/v2/课程资料审核规则.txt)，后显式导入 | 上传后未导入、导入完成、模拟 V2 生效三个阶段分开查。记录 A17 和 B28 的原始召回及应用过滤结果。V2 待审时应用只接受 V1；V2 生效起只接受 V2。 |
| KB-V03 | 应用侧模拟撤下；分别对 V1 删除索引文档、对 V2 删除数据集文件 | 删除前后分别观察文档列表和数据集剩余记录，测旧片段何时停止召回。仅操作隔离库中的合成文件。独立对照应仍可召回。 |
| KB-V04 | 导入 [V3](fixtures/v3/课程资料审核规则.txt)，再重试导入或模拟旧任务晚到 | 记录 C39／9 天、重复或旧片段重新出现的情况。应用只接受当前 V3。 |
| KB-V05 | 在至少两个版本仍可召回时测过滤和 Top-K，可在 KB-V02 删除前先做 | 固定问题比较 Top-K 1、3、5 和服务端过滤。按实际可检索字段准备 `search_filters` JSON 数组并用 `--filters 文件路径` 传入，保留过滤前后结果。 |

每次操作把 ID、操作时间、首次发现／消失的查询时间和证据文件名记进[记录模板](result-template.md)。初次入库、替换、撤下也用 `search` 复测。若某步拿不到任务 ID，记录控制台状态与截图时间，结果标明证据缺口。过滤条件以实际库的 Schema 和 API 响应为准。

[导入状态 API](https://help.aliyun.com/zh/model-studio/rag-api-get-sync-job-status) · [文档列表 API](https://help.aliyun.com/zh/model-studio/rag-api-list-documents) · [SearchFilters](https://help.aliyun.com/zh/model-studio/how-to-use-search-filters)
