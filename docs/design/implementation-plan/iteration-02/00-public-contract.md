# I02 公共契约

适用 [I02 执行计划](README.md)。已有 [课程 API](../../detailed-design/interfaces/API-课程模块.md)、[资料 API](../../detailed-design/interfaces/API-资料模块.md) 和 [学习统计 API](../../detailed-design/interfaces/学习统计.md) 的编号、通用会话、错误信封与幂等约定继续有效。下文新增的线格式和错误码由本 PR 评审并统一落到 OpenAPI 和共享样例，作为四条实现线的共同开工基线，不得由各切片各自定一份。已发布接口不得静默破坏。ID 用服务端生成的不透明值，时间用带时区的 ISO 8601；大整数沿用仓库 JSON 约定。HTTP 错误沿用 {code,message,details?,traceId?}，使用同源 Cookie 和现有 CSRF 保护；公开端点无调用者个性化字段，不复用登录响应缓存；涉及访问确认或 OSS 短签的响应不得共享缓存。客户端不传角色、权限结论、账户 ID、存储地址或向量。

[跨切片调用契约](cross-slice-contracts.md) 固定各端口的输入输出、时点、失败处理和组件边界；切片内部不另写公共约定。

## 1. 权威数据与提供/消费边界

| 端口（逻辑名） | 提供 → 消费 | 最小输入 / 输出 |
| --- | --- | --- |
| CoursePublication | 01 → 03 | 按 courseId、candidateContentId、publicationEpoch、expectedPublishedContentId（首发/重发可空）读取冻结元数据、章节目录、节正文、稳定 ID、目录提案修订和输入摘要；不得读其他草稿。 |
| CourseBindings | 01 → 02/03/04 | 按 courseId/contentId 或逻辑 materialId 批量返回实际有效的课程、节和绑定。绑定不固化资料版本；02 的活动资料投影将 materialVersionId 对应到 materialId。验证候选/撤下影响使用独立事务端口；公开读无候选内容。 |
| MaterialFile | 02 → 01/04 | resolveForDraft 校验调用者、绑定限制和逻辑文件归属；resolvePublished 校验有效绑定、当前资料版本与唯一确认原件；校验后签短期 GET。只返回必要身份、MIME 和签发信息。 |
| MaterialPublication | 02 → 03 | 复用 readBlocksForPublication 和活动提取读取；返回 materialId、materialVersionId、sourceRevision、publicationEpoch、fileSetFingerprint、稳定块编号、文本及定位；缺块或来源不同不能部分发布。 |
| IndexVerified | 03 → 01/02 | 候选标识、执行 attempt、模型代/维度、输入摘要、ES scope、预期/实际文档数与校验摘要；仅表示已核验。01 切课程指针，02 切资料指针；03 不直接写业务表。 |
| CourseRead / SectionRead | 01 → 04 | 01 实现 C-03、线上 TOC、C-04 正常读、预取和复校验；04 消费 GET，不另写一套读接口。 |
| MaterialOpenContext | 01 → 02 | 按已登录调用者与 courseId/contentId/sectionId/referenceId 解析当前有效节引用和绑定；只查询，不签发或记数。02 拥有两个正式打开 HTTP 入口。 |
| LearningAccess / CourseCounts | 02 → 04；04 → 01/03 | 02 按打开契约持久化唯一资料访问事实；04 独占课程／节确认及全部聚合，按 courseIds 批量提供 studentCount、asOf。不返回账号列表或个人记录。 |
| ModelAttemptUsage | 03 → 04 | 每次实际模型出站尝试的模型 ID、用途、状态及供应商用量；管理端聚合和明细共用同一批读取条件。详见 [模型用量契约](#9-模型调用用量契约)。 |
| MaintainerLookup | 01/02 → 04 | 按可访问目标返回合格当前维护人和版本信息；写反馈复核，处理动作重新授权。02 只提供资料纠错入口和证据端口；04 拥有共用表单、反馈 API 和处理流程，不写资料版本。 |

采用领域端口和就地事务协作，不读写其他模块私有表。公共读批量处理，页面结果由消费方投影；幂等回执由命令的所属模块拥有。身份授权实时取 I01 共享会话/角色能力：匿名仅公开读；学生能力包含登录的待批教师/教师/管理员，但聚合仅 STUDENT；获批且当前具维护关系的教师才能维护对应对象，管理员权限依契约；审核决定仅管理员。失去资格不能继续写；草稿与管理入口不能拿来提供公开数据。

## 2. 课程版本、正文与资料绑定

- courseId 是课程身份；contentId 是内容版本；chapterId、sectionId 是跨版本稳定逻辑 ID。章仅作目录，无正文和直接资料绑定。唯一可编辑草稿使用课程级 draftRevision；C-06/07/08 和节正文修改共用它，过期 409 DRAFT_REVISION_CONFLICT，前端刷新并保留未保存内容，不替用户静默覆盖。
- 课程最多一个可选主分类、多标签。course_category 与 course_tag 独立存表。新建目录项为 PROPOSED，只供发起草稿引用；送审固化名称/版本。已有项重命名保存目标 ID、预期目录修订和拟用名，不提前改旧名；改名影响共享引用，审核展示影响面。查询只用 ACTIVE 的当前目录项；禁用仍具线上绑定的项失败。激活时检查规范化名称唯一和目录修订；冲突不做隐式合并。
- C-07 保存结构时保留仍存在的 sectionId 的正文和绑定，移动节不产生新 ID；删除节要原子删本候选的绑定和引用，历史不变。C-08 的课程级绑定依然支持，不能作为节嵌入的替代绑定。
- 建议新端点 GET/PUT /api/v1/courses/{courseId}/draft/sections/{sectionId}/body。PUT 输入 {draftRevision,bodyMarkdown,references:[{referenceId,logicalFileId,displayMode}]}，成功回 {draftRevision,bodyMarkdown,references}。displayMode 为 IMAGE/PDF/DOWNLOAD，以验证 MIME 限制；受控标记通过 referenceId 引用，不允许原始 HTML、任意 iframe、脚本协议、Base64 或签名 URL。一个 referenceId 在一节内只对应一处标记；多处引用同一文件用不同 referenceId。
- 正文和引用、实际节绑定在同一草稿事务落库。每条引用必须引用同 contentId/sectionId 的实际 SECTION 类型 course_binding，且逻辑文件属于该行的 materialId；验证/写入使用同一事务，库约束防跨版本/节绑定。插入引用时创建或复用绑定；删最后一个引用不自动删独立绑定；C-08 去掉仍被引用的绑定返回 409 BINDING_STILL_REFERENCED，不写部分结果。否则检索资格、撤下影响和正文能产生三套不同关联。
- 课程 TOC 使用登录课程读取，输出 {courseId,contentId,chapters:[{chapterId,title,seq,sections:[{sectionId,title,seq}]}]}，不含正文、短签或访问事件；节读 C-03 与 TOC 透出当前 contentId；C-04 正常／预取在 I02 共用线格式中统一返回同一 contentId，不再同时定义 publishedContentId 别名。前端发现版本不一致即丢弃旧正文/TOC 组合并重新对齐，不把两个版本拼在一起。
- 正式内嵌 /api/v1/courses/{courseId}/sections/{sectionId}/references/{referenceId}/open?contentId=…&visitId=…&versionId=…（可选）验证会话、当前版本、节和实际绑定；无权或引用不可见 404，缺会话 401，已过期页面的版本错配 409 COURSE_CONTENT_CHANGED。引用提供页面展示资料版本时以 `versionId` 锁定该版本，已被替换返回既有 403 `MATERIAL_VERSION_SUPERSEDED` 且不签发或登记另一版本；省略时旧调用方沿用当前可用版。两个打开入口由 02 实现，节引用资格通过 01 的端口获得；02 签发成功并持久化去重的 MATERIAL 访问事实后返回 302 + Location + Cache-Control: private, no-store；服务端生成 URL。管理预览独立验草稿权限，不计数。逻辑文件换版不改 Markdown 或引用 ID；撤下后拒发新签名，已发短签只存活到 TTL。正式入口不得回退到被替换或撤下版。

示例：V1 已上线。编辑者将同一 PDF 加入节 S 的正文两处，保存 R1/R2，形成一条当前草稿 binding B。删除 R1 后 B 仍存在；直接删 B 返回 409；删除 R2 后可显式删 B。整套动作不影响 V1。对 B 的索引归属和撤下影响均用同一条实际绑定。

## 3. 审核、索引和发布

| 发生 | 业务状态和线性化点 | 对外 |
| --- | --- | --- |
| 草稿保存/送审 | 保存唯一草稿；申请 OPEN 绑定冻结候选及当时修订 | 旧版照常；首次不可见 |
| 批准 | 申请 APPROVED，并同事务登记发布意图；独立 coursePublicationStatus 为 PENDING_PUBLICATION | 未切换，批准不等于发布 |
| 核验成功 | 比较当前候选、尝试、全库代、输入摘要、发布代及预期旧指针；事务内复核资料资格和目录冲突，更新目录、指针、发布快照及发布代 | 仅切换后新版进入详情/发现/检索 |
| 暂态失败或耗尽 | 后台按到期时间有界退避，耗尽标 FAILED；管理员重试相同有效候选，每候选同时只一个活跃执行；首次尝试之外自动重试最多 3 次，分别在前一次失败后等待 5／30／120 秒 | 首发仍不见，更新仍见旧版 |
| 目标过期/内容或目录冲突 | 不用重试替代重送审；业务冲突可读可定位 | 无部分发布 |
| 实际下线/级联 | 持同一课程锁清指针、递增 publicationEpoch、作废候选 SUPERSEDED、同事务写清理意图 | 数据资格立即失效，ES/OSS 清理异步；迟到 worker 不能复活 |

资料版本遵循 KD-02/KD-03；活动版 AVAILABLE，替换后 SUPERSEDED，撤下 OFF_SHELF。提取 READY 且文件指纹相同只是开始发布的前置条件，不等于生效。任务结果不能复用旧 sourceRevision、提取指纹或已失效 scope。撤下事务在相关资料/版本锁下按稳定顺序锁受影响课程并复核影响指纹，通过课程事务端口完成课程下线。课程激活调用 02 的[资料锁内复核端口](cross-slice-contracts.md#课程激活的资料复核)，通过后才锁课并复核候选、切换指针。发布事务相同锁序：目录（按 ID）、资料、版本、课程、课程内容；外部调用都在事务外。

索引消息遵循[Q-03](../../decisions/questions/Q-03-索引消息负载格式与投递交接.md)。生产方用 IndexMessageCodec 将 Intent 或 RetiredScope 编码为固定路由及平铺 payloadRef。消费方在 `register`/`retire` 提交后异步唤醒索引 worker，消费线程不等待模型或索引写入；自动重试按持久化到期时间调度，低频对账只负责启动、丢失唤醒和失败恢复。持久回执提交后，03 通过应用内 Spring 事件 `PublicationPort.ReceiptAvailable(Candidate)` 建议性唤醒 01/02；监听器在自己的新事务中重放 `lockLatestReceipt(Candidate)` 后应用，不新增消息路由，不跨领域写表。

## 关键词排名快照

按[课程 API 的关键词分页](../../detailed-design/interfaces/API-课程模块.md#关键词分页)。非空词重传筛选和 `page,size`，用 `X-Course-Index-Version` 回传同查询前次 `indexVersion`。缺失或版本不符时返回第 1 页、原页大小和 `pageResetReason`；同版即使重建排名仍取请求页。空词目录保持原分页。

当前版本只查 PostgreSQL。按[运行时契约](runtime-dependencies-contract.md)隔离匿名和登录排名，命中同版排名直接切页并续期。#78、#79 按 [Q-03](../../decisions/questions/Q-03-索引消息负载格式与投递交接.md) 在所有影响线上搜索结果的业务事务内推进修订号。#77 验证提交与回滚，#81 负责建榜复核、缓存与前端翻页。


## 4. 公开发现与检索

- **全站分页上限（[CHG-I02-01](../../changes/CHG-I02-01-全局分页上限.md)）**：后端从运行 `.env` 读取 `PAGINATION_MAX_ITEMS`（默认 100，沿用当前公共 `PageRequest` 的上限），由同一个分页校验器供所有分页查询使用，包括现有账号/管理分页和 I02 的新增查询。保留已发布接口的 `size` 和响应外壳；新接口用 `limit` 时映射到同一校验器。请求条数必须是正整数且不超过全局值，否则 400 `INVALID_REQUEST`，不静默截断；省略页大小时沿用通用默认 20，若全局上限更低则默认取该上限。返回的顶层 `items` 不超过请求条数。不得为发现或其他单个端点再加专用的条数上限。配置须为正整数，非法值启动时拒绝。

- C-02 保留登录；建议新增 GET /api/v1/public/courses 查询公开结果，GET /api/v1/public/course-categories 查询非空公开分类目录。单独用 GET /api/v1/public/course-discovery?categoryId=…&limit=4 提供首页与 Dashboard 发现投影，服务端按分类筛选、批量回读课程人数；课程访问人数只允许出现在公开首页的发现投影与已许可登录界面。线格式必须区分公开搜索响应与首页发现响应，不能从 C-02 私有 DTO 删除几个字段凑出。首页、Dashboard 各分类按首次成功上线时间倒序，courseId ASC 打破同时间并列；更新、下线重上不改首次时间。仅在当前上线课中选，访问人数不参与排序；发现查询每次只取一个分类（categoryId 必填），返回扁平 items，服务端在资格过滤、去重和排序后按请求数量截取。两个页面暂在前端代码写常量 4，按分类发 `limit=4`；不足按实际数量，更多走分类列表。4 不是环境变量，也不是后端专用上限。
- Explore 公开标签使用 `GET /api/v1/public/course-tags`，匿名和登录共用。可选 `categoryId`、`cursor`、`limit`，返回 `{items:[{tagId,name}],nextCursor?}`，末页省略游标。只列当前已批准且启用、至少被一门当前公开上线课程的正式版本采用的标签。无分类筛选时包含无分类课程；指定分类时仅取该有效分类下符合资格的课程。标签去重并按 `tagId ASC` 排序，游标绑定原分类范围。公开名称以目录项当前生效值为准。改名仅在发布事务成功提交、目录新名称生效后公开，保留原 tagId；待审、批准待索引及发布失败期间继续返回旧名。选项不随关键词、已选标签或搜索结果页改变。无可用标签返回空数组；非法参数或游标返回 400，目录不可用返回 503。
- 公共筛选 categoryId?、tagIds?、keyword?、受界的分页。标签多选为 OR；同时指定分类时，分类与标签组为 AND；没有标签则不按标签过滤。按稳定 ID，分类/标签必须有效；无分类的课仍可在全部找到。空词仅 PG 按发布时间倒序和 courseId 稳定排序，不调用 embedding；无关键词的可分页列表与首页分组的选课规则不是一回事。探索目录不能展示仅待审或停用的分类。
- 构建非空词排名时只调用一次查询 Embedding。匿名同时启动公开课程元数据、公开章／节标题两路。登录同时启动元数据、章节（标题和节正文）、当前有效上线节绑定资料三路。每路取得合格范围后同时执行 BM25 和 kNN，并共享同一查询向量；按当前版本、scope、可见性和筛选条件限候选，并在建榜发布前复核。资料按版本索引一次，以有效节绑定批量反查课程；绝不产生资料独立结果。两种召回内先按课程去重，再融合排名，避免切片多的课机械加分。候选不足按有界窗口继续召回；不承诺 kNN 精确总量。任一必要分支失败：500 COURSE_SEARCH_UNAVAILABLE，不产部分结果、不退关键词。
- 只有真实共享排名缓存未命中并触发查询 Embedding 的登录学生或教师账号计入个人双窗预算；空词、缓存命中、翻页、管理员、匿名和系统调用豁免账号预算，但仍经过共享供应商准入并记录调用用量。学生或教师任一滚动额度窗口耗尽的业务拒绝为 429 `MODEL_BUDGET_EXCEEDED`（`Retry-After` 取耗尽窗到期时间，两窗耗尽取较晚者），已有在途占用占满任一两窗余额为 429 `MODEL_BUDGET_CONCURRENCY_LIMITED`；供应商或 Elasticsearch 失败仍为 500 `COURSE_SEARCH_UNAVAILABLE`。
- 空词匿名目录响应示例：{items:[{courseId,name,intro,category,tagIds,cover,match?}],nextCursor?}；旧 API 仍沿用其原分页形态，新增路径的精确 schema 见本次提交的 OpenAPI。每课一条，允许字段为公开课程链接标识、标题、简介、分类/标签、公开封面和可授权命中摘要。匿名命中仅课程元数据/章节目录标题，不返内部章节 ID；登录可有节/资料来源定位，仍须依当前资格。公开发现形态可附 accessSummary.studentCount；确认为 0 显示 0，未知省略；没有节统计、材料统计或个人记录。下线后不得再由 ES 返回该对象。
- 模型 ID／维度／代必须匹配。维度由后端 `EMBEDDING_DIMENSIONS` 配置，开发与生产样例均为 `1024`。模型请求、PG 向量快照与本代 ES `dense_vector` 映射使用同一值；缺配置、模型不支持该维度、返回向量维度错配或必需服务不可用按失败处理。已有索引时，变更模型或维度必须在新代重算并核验后切换，不能单改环境变量就切换线上查询。PG 保存可重建的向量快照和来源指纹，ES 是可丢弃重建的投影。模型换代不能混用查询代；日常检索不能临时替换模型或向量。

例：同一份资料在 A/B 的当前线上节绑定，C 仅在草稿有绑定。登录检索可返回 A、B 各一条并给出合法命中摘要；不返回 C，不返回资料独立卡。匿名完全不查该资料或正文。

## 5. 阅读、访问确认和反馈

- GET 课程/TOC/节内容无统计副作用。当前路由的正常节读取或缓存复校验成功后，客户端提交正文就绪状态并发起独立的访问确认。该回调不等待浏览器绘制完成。乐观展示不算访问。POST /api/v1/learning/visits，输入 {visitId,courseId,contentId,sectionId?}，成功 204；后端验证会话、当前上线版本和归属，快照统计角色。对同账号同 visitId 幂等，同键不同负载为 409；过期版本不计，同一学生重复访问同课不增加累计人数。直接打开节参与课程与节首次访问判断；只浏览课程主页只计课程；资料不因上报自动计一次父对象。
- **I02 资料访问以站内入口成功签发跳转为准**：M-16 与正式节引用 GET 验证登录、上线版本与有效绑定，解析当前已确认原件，签发短链并登记 MATERIAL 事件，然后返回 302；浏览器以链接、图片或 iframe 自动跟随 Location，不提交 M-20，不从 OSS 的后续状态补记或撤销。没有权、签发失败、HEAD、预取和管理草稿预览均不计。内嵌入口仅在当前节读取或复校验通过后请求；旧版引用失败不回退为公开直达。
- 每次主动打开／当前节媒体首次打开用随机 `visitId`（URL 查询参数，非凭据），同次重试复用，新一次打开新建；展示的资料版本参与一次打开的访问标识，版本变化时新建 `visitId`，缺少 `materialVersionId` 的旧数据保持原标识。无编号的手输或分享入口由服务端为该请求生成。按账号及 visitId 去重，服务端绑定已授权的资料、版本、原件和来源，同键同目标重签前仍重新鉴权，同键异目标返回 409。资料只产生 MATERIAL 事件，不加父课程或节次数；学生累计按账号和逻辑资料 ID 去重，跨课程和版本不重复。周期访问量按独立打开计；教师／管理员仍只保留本人记录。页面及报表不把它表述为成功下载。
- 节 GET 的预取请求使用 maxBytes，不指定 contentId，按返回的 contentId 存入缓存；约定 200 {prefetchOutcome:"TOO_LARGE",requiredBytes,contentId} 作为拒绝传正文的正常控制响应，不使用正常节正文 DTO；只考量完整未压缩 UTF-8 正文与引用描述数据，约定统一的序列化尺寸；超预算只返回可区分的 TOO_LARGE 和 requiredBytes，不返回截断正文。普通直接访问不受此阈值。客户端默认前后各 1 节（按平铺 TOC 可跨章），合计预算 256 KiB（262144 字节），逐个请求，按成功返回字节扣减；超预算跳过该节；只用标签页内存，不写 IndexedDB 或 Service Worker 内容缓存，以 `{courseId,contentId,sectionId}` 为键存完整正文及引用描述，超过预算时优先淘汰窗口外条目。普通直接读取的单节即使超过预算，作为最后一条时仍会保留。不缓存文件、短签或权限；退出、换账号、会话失效清空，下线或换版清该课旧缓存。
- **C-04 缓存复校验**：同一登录会话内缓存命中时，可先显示已预取文字，再请求 `GET /api/v1/courses/{courseId}/sections/{sectionId}?validateOnly=true&contentId=V1`。该模式要求 contentId 且不得与 maxBytes 共用（否则 400）。未命中走正常节读。复校验必须到服务端，响应 `Cache-Control: private, no-store`。同一快照先查会话和当前上线课程，再比对版本及核对节归属；通过返回 204 无体，不重传正文、不拉完整 TOC、不生成签名、不产生访问事件。无会话 401；课程已下线或同版节不可见 404；有在线版但版本不匹配 409 COURSE_CONTENT_CHANGED。
- 乐观期间只显示正文与引用占位，不请求内嵌资源、短签，也不发访问确认。仅当前路由、会话与版本匹配的 204 放行资料请求并触发访问确认。过时响应不能解锁新页面。401 撤下正文、清缓存并回登录；404 撤下并清该课缓存；409 丢旧缓存、重拉新 TOC 与节正文，节已删除则回目录。网络或服务端失败撤下并给出可重试状态。已预取正文在下线或会话失效后的短暂展示是本轮接受的取舍，不提供匿名或离线读。
- 纠错对象分 COURSE_METADATA、CHAPTER_METADATA、SECTION_CONTENT、MATERIAL_VERSION；前两种走课程反馈，节页逐页有单独纠错入口，资料页由资料切片承接。服务端按当前可见版本解析目标、补齐课程/节关联并保存不可变证据；允许的多个关联资料逐项核验，不能由提交方指定负责人。按当前合格维护人分派，缺人/复核走管理员兜底；查看限本人或授权处理方。修订内容走正常草稿/审核，不因处理反馈直接写线上。沿用既有反馈状态、异议和审计，不引入问答专属类型。

## 6. 界面调用与错误矩阵

下表中带「新增形态」的操作在实施计划 PR 中以 OpenAPI 定型，四条实现线按同一版本开工；不占用现有 C/M/ST 编号。

| 调用方与操作 | 成功 | 拒绝／异常 | 权威检查点 |
| --- | --- | --- | --- |
| 业务端课程/TOC、C-03/C-04（按版本读） | 200 仅当前上线内容；TOC 和正文分别可取 | 401 无会话，404 无上线或目标不属于当前课程；显式版本前提过期 409 | 01 当前指针和节归属；04 复校验失败撤下旧正文，不发资料请求或访问确认 |
| C-04 缓存复校验 | 204 无体、不计数 | 400 参数错误、401 无会话、404 无上线或同版节不可见、409 旧版本；依赖失败沿用原读接口 | 01 权威读；04 只接受当前导航响应 |
| 教师设置/章/节/绑定、C-05—08 + 正文写 | 成功返回最新 draftRevision | 403 不具资格，409 修订冲突、不可绑定或仍在正文使用；格式错误按现有输入校验 | 01 同一事务保存同一草稿版本 |
| 教师送审/审批、C-09—12；管理员新增发布重试形态 | 申请、决定与索引发布三个可区分结果；接受重试后回当前任务结果 | 403 越权，409 申请/候选已结束、修订不匹配或已下线作废；暂态与业务冲突分开 | 01/02 分别拥有各自审核与发布状态 |
| 资料上传与读取、M-01—04、M-16 与正式引用 | 上传确认沿用原契约；正式打开成功 302 并登记资料事件 | 上传冲突或 visitId 异负载 409；401 无会话；失效资料拒绝；签发异常沿用既有错误 | 02 签发和访问事件；04 聚合，不从 OSS 成功响应推断 |
| 首页发现、公开搜索、C-02 | 200 课程列表；空词走 PG，有词按鉴权层执行必要检索 | 401 仅 C-02；有词的必要依赖失败 500；统计未知只隐藏发现卡数字 | 03 交叉校验 PG 当前版本及 ES scope；04 批量人数 |
| 学习访问、纠错（新增形态） | 访问确认 204；纠错返回提交标识与可见初态 | 401 无会话，目标不可见 404，过期版本或回执冲突 409；不暴露其他人的提交 | 04 验证真实访问上下文与目标资格，02 绑定资料证据 |

匿名首页只公开 {accessSummary:{studentCount}}，例如 {"accessSummary":{"studentCount":128}}；统计源有回执但值为零则返回 0，查询故障不把未知补为 0。课程搜索错误示例：HTTP 500 {"code":"COURSE_SEARCH_UNAVAILABLE","message":"暂时无法搜索课程，请重试。"}；不附任何部分命中、原始模型/ES 错误或存储位置。

## 7. 首批样例、验收与评审项

| 契约样例 | 提供方与消费者共同断言 |
| --- | --- |
| 陈旧修订、跨节引用、解绑 | 替身和实际数据库端口同样拒绝；没有部分写入。 |
| V1 线上、V2 核验/撤下交错 | 下线先提交后 V2 不复活；V2 先提交则下线实际 V2。重复消费一次生效。 |
| 匿名/登录、共享材料和依赖失败 | 私有正文不进入匿名查询；只归有效课；任一必要分支故障返回完整 500 信封。 |
| 预取、直达、重复确认、统计不可用 | 课程／TOC／节 GET=零事件（正式资料跳转除外）；直达与切换一致；重复去重；公开发现缺统计省略数字。 |
| 缓存命中后下线、换版或会话失效 | 校验失败撤下；校验前不取资料、不计数，旧导航的 204 不解锁新页面。 |
| 资料跳转、重放与去重 | 成功 302 记一次打开；同次重试、OSS 后续请求不重复；同一学生跨课程或换版仍计一人；拒绝／预览不计。 |
| 资料换版本和纠错权限 | 稳定引用打开页面展示版本，旧调用方按当前原件；过期页面不误开，撤下不发新签；反馈不能读取他人内容。 |

开工前评审：确认新增路径、状态/错误码、OpenAPI 和共享样例；确认迁移编号与负责方；预取和发布重试默认值按本文执行。新发现的缺口或冲突按 [契约缺口流程](README.md#契约问题处理) 先开 Issue、停受影响的后续工作；新基线合入并由任务负责人核对后再恢复。异常和权限用真实入口验收，避免为替身写与真实行为无关的测试。

## 8. 开工共用字段及样例

[联调样例](contract-fixtures.md) 固定索引回执、Markdown 标记、预取字节、搜索及纠错的请求和异常形态。实现本实施计划 PR 由 03 统一提交 OpenAPI、生成类型和共享契约测试；不修改已上线接口的分页外壳。契约、类型和测试替身不等于端点已经上线，正式运行时实现仍归各切片。

## 9. 模型调用用量契约

03 是 `model_attempt` 的唯一写入方，04 通过只读 `ModelUsagePort` 实现管理员 ST-06／ST-07；03 提供 `summarize(Filter)` 全窗口与按模型聚合，以及独立的有界页码明细 `read(Filter, page, size)`，04 负责授权和 HTTP 投影。`Filter` 支持 `provider?` 与 `model?` 精确过滤：单独 `model` 保持跨供应商精确模型 ID 语义，二者同时提供时精确匹配该 `(provider, model)` 对；同一筛选用于汇总、`Asia/Shanghai` 日趋势和稳定分页明细。全窗口总计、供应商＋模型和日趋势由 PostgreSQL 在一致快照内按同一筛选聚合，不加载整窗明细；日趋势按 `Asia/Shanghai` 自然日分组且 `includeDaily=true` 最多 31 天，普通汇总和明细不设该跨度上限。每条已确认出站的事实以稳定的 `callId` 标识；实际重试另计，未出站和重放不计。用量来自原始供应商响应，不能用本地字符数或请求结果估算。查询窗口和分页见[调用契约](cross-slice-contracts.md#模型用量事实)。

| 模型类型与配置 | 输入 `tokensIn` | 输出 `tokensOut` | 总量 `totalTokens` |
| --- | --- | --- | --- |
| 生成 `GENERATION`：`qwen3.8-flash`（开发／生产样例） | `usage.input_tokens` | `usage.output_tokens` | `usage.total_tokens`，缺失保持 null |
| 向量 `EMBEDDING`：`qwen3.7-text-embedding-flash` | `usage.prompt_tokens` | 不适用，null | `usage.total_tokens` |
| 重排 `RERANK`：`qwen3.7-text-rerank` | `usage.prompt_tokens` | 不适用，null | `usage.total_tokens` |

字段按提供方原样映射，不用字符数、向量长度、返回文档数或 `totalTokens - tokensIn` 反推。多模态输入按供应商提供的输入总量展示，图像等细分字段不重复相加。供应商未给总量时不把输入输出的加和冒充原报总量。每条事实保留 nullable 原值，明细中生成请求的缺失数值显示为「未知」、向量／重排的输出显示为「不适用」，只有供应商实报 0 才逐条显示 0。汇总由 PostgreSQL 对发送记录按实报值累加，缺失值按 0 计（含全未知与空窗，不返回 null）；向量／重排不适用输出按 0，不计未知；`unknownUsage` 按缺原报总量单独计数，不能由 0 推断未知。

[百炼多模态生成](https://help.aliyun.com/zh/model-studio/qwen-api-via-dashscope) · [文本向量 API](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api) · [重排序 API](https://help.aliyun.com/zh/model-studio/text-rerank-api)。

真实出站仅覆盖 Embedding。生成、向量、重排的字段边界使用[共享夹具](contract-fixtures.md#模型用量token-字段)验收；具体交付见 [03 采集](03-search-and-discovery.md#embedding-调用与用量采集)和 [04 管理端](04-learning-and-feedback.md#管理端模型用量)。
