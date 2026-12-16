# I02 联调样例

适用 [公共契约](00-public-contract.md)。下列是生产方和消费方共享的最小样例，ID 是不透明值；样例中的短 ID 只作示意。跨切片新增线格式由共享基线统一同步 OpenAPI、类型与契约测试，核对 [调用契约](cross-slice-contracts.md)。联调用 [机器可读夹具](../../../../backend/backend-app/src/test/resources/contracts/i02-fixtures.json)，前端可用 [同源测试替身](../../../../frontend/packages/contracts/test/i02-fixture-api.mjs)。

## 发布核验（01／02 ↔ 03）

保留现有消息信封。索引任务的候选标识为 `{kind,subjectId,candidateId,publicationEpoch,attempt,inputDigest}`，其中 `kind=COURSE|MATERIAL`；subjectId 是 courseId/materialId，candidateId 是 courseContentId/materialVersionId。课程另带 expectedPublishedContentId（可空）；资料另带 sourceRevision、fileSetFingerprint。核验回执沿用同一身份，**不能只按 courseId/materialId 接收**。03 唯一执行索引任务、推进 attempt 与自动重试并报告回执，不切业务指针；01／02 分别受理管理员重试、验证业务资格并在各自事务中应用回执。

| outcome | 必备投影 | 业务方行为 |
| --- | --- | --- |
| VERIFIED | modelGeneration, vectorDimensions, indexScope, expectedDocumentCount, actualDocumentCount, verificationDigest | 只在身份和资格仍匹配时尝试切指针 |
| RETRYABLE_FAILURE | failureCode（稳定业务码） | 保持待发布，沿用有界自动重试；不是终态 |
| RETRIES_EXHAUSTED | failureCode | 只对同一活跃候选转失败；管理员重试仍须复核候选 |
| SUPERSEDED | failureCode | 作废结果只确认，不重新发布 |

成功例：`{kind:"COURSE",subjectId:"c1",candidateId:"p9",publicationEpoch:7,attempt:2,inputDigest:"sha256:example",outcome:"VERIFIED",modelGeneration:"g2",vectorDimensions:1024,indexScope:"p9-g2",expectedDocumentCount:20,actualDocumentCount:20,verificationDigest:"sha256:checked"}`。资料失败例：`{kind:"MATERIAL",subjectId:"m1",candidateId:"mv4",publicationEpoch:4,attempt:3,inputDigest:"sha256:example",sourceRevision:8,fileSetFingerprint:"sha256:file",outcome:"RETRIES_EXHAUSTED",failureCode:"INDEX_DEPENDENCY_UNAVAILABLE"}`。失败不带原始依赖错误或已核验 scope。例中维度不是配置默认值。

验收：epoch 7/attempt 2 成功回执在 epoch 8 或 attempt 3 到达时不生效；同一成功回执重放不重复切换；重试耗尽不影响旧线上版。以测试时钟模拟暂态失败，首次执行之外最多自动重试三次，等待分别为 5／30／120 秒；耗尽失败，旧版不受影响。冲突和作废不生成新的自动重试。

## 课程激活复核和用量聚合（新增内部端口）

| 案例 | 输入／准备 | 结果 |
| --- | --- | --- |
| 空绑定 | 课程候选没有资料 | 复核成功，返回空证据列表，不等同于不合格 |
| 混合绑定 | 一项活动资料、一项已撤下资料 | 整批业务拒绝；不切课程指针，不采纳部分证据 |
| 并发撤下 | 真 PG 双连接固定候选与回执 | 撤下先提交时激活拒绝；激活先提交时撤下按确认快照重算影响，不漏掉新上线课程 |
| 跨页聚合 | 同一筛选窗口有三个已出站调用、两个模型；明细每页一条；再加一条 PREPARED | 翻页不影响汇总；已出站计三条，两个模型分组，PREPARED 不计 |
| 空值与失败 | 一条实报 0、一条缺用量；另测空窗口与读库失败 | 已知值 0 正常计入，缺用量计数；空窗口计数为 0、Token 合计为 null；读库失败不回空汇总 |

## 跨切片接口验收

| 边界 | 共用输入 | 两边共同断言 |
| --- | --- | --- |
| 上传／草稿（02 → 01） | 已确认原件对应 `{materialId:"m1",logicalFileId:"f1",fileName:"讲义.pdf",mediaType:"application/pdf"}`；另一个文件失败 | 01 只插成功项；待审草稿可保存，未成为可用版前不激活课程；换资料版本不重写逻辑引用。 |
| 发布／检索（01／02 ↔ 03） | 新资料无上线绑定；课程 A 上线后新增真实节绑定；旧 attempt 1 晚于 attempt 2 | 资料本身可先激活，绑定前不被搜到；绑定后无需重算资料向量；旧回执及重复清理不影响新版。 |
| 阅读／打开／统计（01 → 04、02 → 04） | c1/p7/s1/r42 已预取；随后材料换版或课程下线；相同 visitId 重放 | 乐观渲染无媒体请求；当前引用跟随新可用原件，失效课程不签发；成功跳转的访问事实只提交一次，OSS 后续失败不补记不撤销。 |
| 发现／模型用量（04 ↔ 03） | c1 权威人数 0、c2 无可信结果；两条真实尝试及一次未出站重播 | c1 显示 0，c2 不显示数；汇总覆盖全时间窗而非当前页，重播不计，已有供应商用量不因本地校验失败而丢弃。 |
| 反馈（01／02 ↔ 04） | 提交后维护人变更，且 M-06 提交不同资料的 feedbackId | 处理时用当前维护资格；关联不匹配的送审 422，不写候选关联，FB-03 不展示审核内部原文。 |

## 正文引用与字节预算（01／04）

正式语法使用既有设计的独立 Markdown 块 `::material{ref="r42"}`；ref 必须匹配同节 `references[].referenceId`，展示类型只存在结构化 `displayMode`。代码围栏内的字面示例不参与绑定。正文中重复引用同一个文件时使用不同 ref；标记重复、找不到引用或引用列表里孤立项按无效正文输入拒绝，保存不产生部分变更。前端编辑器、服务端保存验证、阅读渲染共享以上正反例。

节预取用服务端统一序列化器计算 `{bodyMarkdown,references}` 的紧凑 JSON 未压缩 UTF-8 字节数；不含外层元数据、HTTP 头、压缩或二进制文件。成功响应含 `prefetchBytes`，超预算含 `prefetchOutcome:"TOO_LARGE"`、同算法 `requiredBytes`、`contentId`，不带截断正文；客户端只用返回值扣减，不重算字符串长度。预算等于所需字节则完整返回；少 1 字节则拒绝预取。默认半径前后各 1 节，合计预算 262144 字节；章边界沿 TOC 相邻顺序，不预取不存在的条目。

## 搜索与发现（03）

公开标签选项样例：A 类公开课采用 T1、T2，B 类公开课采用 T1，无分类公开课采用 T3。全部返回 T1、T2、T3；A 返回 T1、T2；B 仅返回 T1。仅在草稿、历史版本或下线课程采用的标签，以及待审、停用标签均不出现在选项。T1 的待审改名、批准待索引和发布失败均返回旧名；发布事务成功提交后才以同一 tagId 返回新名。共享夹具使用 `named.publicTagRename` 表达批准待索引、失败和发布成功三个阶段。验证标签选项分页、末页省略游标、跨分类游标返回 400、无可用标签返回空数组、目录故障返回 503。

用具有有效索引范围的关键词验并发。匿名的元数据、公开章／节标题各发 BM25 和 kNN，共 4 个 ES 查询。登录的元数据、章节（含正文）、资料各发 BM25 和 kNN，共 6 个 ES 查询。测试阻塞各查询，直到该请求的所有应执行查询已开始才放行。同一 HTTP 请求只调用一次查询 Embedding，所有路共享返回向量。

筛选示例 `?categoryId=cat1&tagIds=t1&tagIds=t2` 表示 cat1 AND (t1 OR t2)，重复标签去重。空词匿名目录使用 cursor/limit，登录目录使用 page/size。

匿名与登录分别用相同条件准备 65 门结果，`size=12`；两个范围不得复用彼此的排名。

| 请求／准备 | 预期 |
|---|---|
| 无版本头，冷搜或热搜 `page=3` | 第 1–12 名，`page=1,size=12,total=65,hasNext=true`，当前版本及 `MISSING_INDEX_VERSION` |
| 另一实例同范围用户带当前版本跳到第 6 页 | 5 门，无重置原因，排名续期至 300 秒；Embedding、ES 和课程／资料批量资格查询计数不增；同版第 7 页返回 400 |
| 同版过期或淘汰，带当前版本请求第 3 页 | 重新建榜并回填，直接返回第 25–36 名，无重置原因 |
| 同代索引更新且他人已回填，带旧版本请求第 3 页 | 第 1 页和新版本，`INDEX_VERSION_CHANGED`，不重搜；客户端提示且不再请求。再带新版本翻第 2 页，提示消失 |
| Redis 断开 | 500 `COURSE_SEARCH_UNAVAILABLE`，不静默回退 |

匿名命中只输出 `match:{kind,excerpt}`，kind 为 `COURSE_METADATA|OUTLINE_TITLE`，不给内部节 ID、资料 ID 或正文。登录匹配用同一摘要方式，允许 `SECTION_CONTENT|MATERIAL` 并按授权附 `sectionId?`、`materialId?`；结果始终每课一条。必要召回失败维持 500，不返回部分结果。验收包含小 kNN 窗口：更近但已下线、旧版或不满足标签的候选不能挤掉有效候选，过滤后仍返有资格的结果。

首页和 Dashboard 单独用发现投影：每个分类只从现时上线课程取，按 `firstPublishedAt DESC, courseId ASC`，首次上线成功时写入且以后不变。例：A 首次 12-01、12-10 重上，B 首次 12-05，仍 B 在 A 前。两个页面每次请求一个分类，暂用代码常量传 `limit=4`，不足按实际数量；更多从分类入口查看。不把 4 写成后端上限。验收样例：同分类有 5 门且请求 4 时返回前 4；只有 2 门返回 2。`PAGINATION_MAX_ITEMS=50` 时发现/匿名搜索 `limit=51` 和既有 `size=51` 同样返回 400；合法的发现请求 `limit=5` 返回最多 5。累计人数可缺省，不参与排序。

## 反馈提交与详情（FB-01／FB-03）

复用 `POST /api/v1/feedbacks`、现有详情和幂等。保留资料既有 `targetType:"material"`、`targetId=materialVersionId`、`type:"material_content"`。课程／章／节增加如下线格式：课 `targetType:"course"`、targetId=courseId、type=course_metadata、contentId；章用 `targetType:"chapter"`、targetId=chapterId、type=chapter_metadata，并带 courseId/contentId；节用 `targetType:"section"`、targetId=sectionId、type=section_content，并带 courseId/contentId。description 和既有响应阶段、修订号、处理方保持 FB-01；不引入问答目标。

课程侧可选传 `relatedMaterials:[{materialId,materialVersionId}]`，只作证据请求，服务端逐项核对当前有效绑定和版本；证据范围由服务端得出，不能伪造。详情在现有访问权限内返回固定目标和已确认的证据引用；不返回签名或自行指定处理人。隐藏对象映射 404 FB-4404、已知但版本不可反馈 422 FB-4401、相同证据业务重复 409 FB-4409；没有合格维护人走既有管理员兜底。

## 模型用量：Token 字段

- 生成：`input_tokens=22, output_tokens=17, total_tokens=39` → `22 / 17 / 39`；没有总量的多模态响应，总量留空并标未知。
- 向量：`prompt_tokens=27, total_tokens=27` → `27 / 不适用 / 27`；重排：`prompt_tokens=79, total_tokens=79` → `79 / 不适用 / 79`。分别为两类操作，不因两列数值相同把总量重复相加。
- 只收到 `total_tokens=12` → 输入未知、总量 12；已发送但没拿到 usage → 可用的用量字段未知。Embedding／重排的输出仍是不适用。
- 聚合：逐条事实保留上表 nullable 原值；汇总由 PostgreSQL 累加，缺失字段按 0（窗口为空或整日全未知时仍为数值 0），Embedding／重排的输出汇总为 0 不计未知；`unknownUsage` 按缺原报总量单独计数。日桶按 `Asia/Shanghai` 自然日，只返回有事实日段，首尾与查询窗口取交集。
