# I02 跨切片调用契约

只定义 01–04 互相调用的边界。除明确为 HTTP 入口或组件的条目外，均为本地应用端口或现有 Outbox 的业务负载，不增加公共 HTTP API，不跨模块直查私有表。归属见 [实施计划](README.md)，HTTP、权限和事件外壳沿用 [公共契约](00-public-contract.md)。袁尚峰统一对齐；缺口按契约 Issue 规则处理。

| 负责人 | 提供 | 消费 |
| --- | --- | --- |
| 01 金婉怡 | 草稿/线上引用与绑定、课程撤下事务端口、课程冻结输入和活动资格、线上阅读读接口、反馈目标与安全 renderer | 02 的资料资格、上传组件与预览；03 的索引回执；04 的课程人数批读 |
| 02 张新悦 | 资料资格与上传结果、确认原件定位、冻结提取块及活动资格、302 打开事实、反馈证据与资料修订回执 | 01 的课程绑定和撤下、节引用；03 的索引回执；04 的反馈组件和关联校验 |
| 03 袁尚峰 | 索引任务／回执与清理、课程发现组件和链接、只读模型用量事实 | 01／02 的冻结输入与活动资格；04 的课程人数 |
| 04 孙含佳 | 课程人数批读、反馈表单／处理、Dashboard 壳 | 01 的阅读接口与 renderer；01／02 的目标与维护人；02 的打开事实；03 的发现组件与模型调用事实 |

## 课程引用资料与撤下

| 调用 | 提供方与交接 |
| --- | --- |
| 课程编辑插入（02 → 01） | 02 的上传组件和已有资料查询在原件确认后返回 `{materialId,logicalFileId,fileName,mediaType}`。批量上传逐项交付，失败／取消项不插入，重试不再次回交成功项。01 保管光标、分配 referenceId、写入正文、引用和绑定；不把 OSS 地址、上传票据或某个版本的 fileId 当稳定引用。 |
| 资料绑定验证（01 → 02 调用） | 01 提供服务端调用者、`{courseId,contentId,draftRevision}` 和目标逻辑文件；02 校验可绑定、文件归属及 MIME。具权限的待审资料可入草稿；课程激活时再验证当前可用原件、绑定限制和展示类型。锁内不调 OSS，不回退旧文件。 |
| 撤下预览与确认（02 → 01 调用） | 02 以 `{materialId,materialVersionId}` 取实际影响。01 返回稳定排序的受影响课程及 `{courseId,contentId,publicationEpoch}`，供确认快照使用。确认时 02 持资料与版本锁，由 01 在同一事务重算绑定、锁课；确认快照不同沿用现有影响变化响应，不部分撤下。成功时 01 清课程指针、推进发布代、作废候选；02 撤资料资格。同库同事务提交或回滚。 |
| 正式节引用（02 → 01 调用） | 02 将会话主体和 `{courseId,contentId,sectionId,referenceId}` 交给 01，并接受可选 `versionId` 锁定页面展示资料版本。01 验当前上线版本、节和实际绑定，返回 `{bindingId,materialId,logicalFileId,displayMode}`。02 解析活动原件，在事务外签发，持久化访问前复核上下文和原件仍匹配；锁定版本已被替换返回既有 403 `MATERIAL_VERSION_SUPERSEDED`，不签发或登记另一版本，省略 `versionId` 的旧调用方沿用当前可用版。变化则不返回成功跳转。草稿预览分别验证课程维护权与资料预览权，不能走正式入口或记访问。 |

验收：待审原件可入有权草稿但不能阻断旧版服务或提前激活新版；换活动原件后正文引用不变；撤下确认后新增一条实际影响课程须重新确认。排除按草稿绑定或旧课程版本进行级联或签发。

### 课程与资料联合审核（Q-05，组长已确认）

02 通过 `MaterialPorts` 向 01 提供草稿资料创建、草稿目标版本与状态读取、联合冻结、联合审核决定、联合激活检查与激活/失效能力；01 负责课程草稿绑定、共享判定（课程模块自有绑定表）、`course_review_material` 冻结记录和联合发布协调。资料版本以 `joint_review_request_id` 记录不透明联合申请占用（列与索引定义在 V4），联合审核期间独立资料入口返回 409 `CANDIDATE_RESERVED_BY_JOINT_REVIEW`；联合批准后双方各自登记索引意图，资料核验通过保持待发布，01 在同一事务确认双方最新已核验回执并切换公开指针。联合激活在锁课程前通过 `MaterialPorts.lockJointMaterialsForActivation` 一次按共享锁序锁定联合候选与全部绑定资料行及所需版本，包括不参与联合审核的已上线资料。共享资料更新走独立资料审核并核验生效；有修改课程等待目标版本生效，无课程修改时仅审资料。失败、撤回和重放规则见 [Q-05](../../decisions/questions/Q-05-课程与资料联合审核.md)。

### 课程激活的资料复核

01 在课程发布事务中，用冻结候选去重后的 `{materialId,logicalFileId?,displayMode?}` 集合调用 `MaterialPorts.CourseActivation.lockAndValidate`。纯资料绑定不带后两项；节内文件引用两项都带。02 按共享锁序批量锁资料和当前版本（各按稳定 ID 排序），锁后重读活动资格、确认原件归属及展示类型；不得调用 OSS、打开新事务或向 01 回调。01 如需目录锁须先获取；资料／版本锁先于课／内容锁，均持有到调用方事务结束。

全部合格才返回逐目标证据（活动版本、文件指纹以及适用的确认原件 ID）；没有绑定是成功空列表，任一项不可用、撤下、目标不匹配或展示类型不兼容则整个调用不返回证据。数据库异常不是业务不合格，不得吞成空。01 随后锁课及内容，核对候选、当前 attempt、发布代与旧指针仍匹配，才写发布快照和切指针。资料撤下和课程激活，以及联合更新与撤下仍绑定的保留资料，用真实 PostgreSQL 两连接覆盖先后顺序，以同一套锁序串行；不能发布引用已撤下资料的课程，也不出现半组公开。

## 索引任务、发布与检索资格

- **索引意图与执行尝试分开。** 01／02 审核通过在业务事务内登记索引意图和 Outbox，交 03 `{kind,subjectId,candidateId,publicationEpoch,inputDigest}`；课程另给 `expectedPublishedContentId`，资料另给 `sourceRevision,fileSetFingerprint`。意图不由业务方分配执行 attempt；03 领取后记录和推进 attempt，并固定该次执行的模型代；回执中的模型代必须与可激活代一致。执行及回执沿用 [共用夹具](contract-fixtures.md)。不在业务事务内查 ES 或调用模型。提交后的 `register`/`retire` 只异步唤醒 03 的索引 worker，消费线程不等待模型或索引写入；自动重试按到期时间调度，低频对账仅用于启动、丢失唤醒和失败恢复。
- **应用回执必须查实际当前 attempt。** 03 提供本地执行状态 `{候选身份,attempt,outcome,indexScope?}`，01／02 使用同库事务核对该状态与业务发布代、候选和指针；核对与尝试推进以同一执行身份串行或作原子条件比较；核对失败不应用回执。不能从最后到达的消息推断当前 attempt。03 在持久回执提交后通过应用内 Spring 应用事件 `PublicationPort.ReceiptAvailable(Candidate)` 建议性唤醒 01／02；该事件不新增消息契约、不跨领域写表，监听器必须在自己的新事务中重放 `lockLatestReceipt(Candidate)` 并复核后应用，监听失败不影响索引提交与调度。人工重试由 01／02 验权、确认业务候选仍有效，再把候选身份与现有幂等键交 03；同键复用受理结果，不并起新执行。核验成功但业务资格有冲突，业务方拒绝切换并交还未激活 scope 清理，不按暂态索引失败重试。
- **冻结构建不授予搜索资格。** 01 按候选提供课程详情、稳定章／节 ID、标题与正文、目录修订及输入摘要。02 复用 [KD-03 冻结读取](../../detailed-design/key-designs/KD-03-资料提取检索资格与访问事件.md) 交提取代、指纹、完整稳定块及有权展示的定位。03 从 01 节正文及 02 冻结块生成[检索切片](../../detailed-design/key-designs/课程与关联资料混合检索.md#检索切片)，不改写源块；切片实现和参数由 03 单独维护。没有已上线课程绑定不妨碍资料构建、核验和激活；否则新资料与首发课程互相等待。实际搜索仍要求有效上线节绑定。
- **公开标签选项。** 课程目录提供 `PublicCourseTagPort`，从当前公开上线课程使用的有效标签计算分类范围内的分页投影。#81 的搜索界面及 #85 的公开标签交付共同使用此契约。读取发布事务已提交生效的目录名称。HTTP 层将 `DirectoryEntry.id` 映射为 `tagId`；搜索筛选继续传稳定 ID。

- **召回与输出都用当前资格。** 01 批量提供课程 `{courseId,contentId,publicationEpoch,firstPublishedAt,categoryId?,tagIds}`、当前目录名称，以及实际上线节绑定 `{bindingId,courseId,contentId,sectionId,materialId}`；02 批量提供活动资料 `{materialId,materialVersionId,sourceRevision,publicationEpoch,fileSetFingerprint}` 及允许展示的名称、定位。03 建榜时合并各自资格与活动索引 scope，召回前限定条件，建榜发布前按同样身份和筛选复核。命中同版排名不按页重查：01／02 在所有影响线上结果的事务内调用 `PublicationPort.visibilityChanged()`；03 每次查 PG 版本，按身份隔离缓存。一料可反查多课；课程级绑定、草稿、旧版不进入资料搜索，匿名不读私有分支。空集合与查询失败须区分，非空搜索的必要资格读取失败仍为 500。
- **退役由业务登记，清理由 03 执行。** 01／02 切换或下线时在同一业务事务登记需清理的准确 scope／来源身份和发布代。03 只处理该身份，清理前复核不再活动且不可激活，不按整个 courseId／materialId 删除。重播或迟到清理不删新上线或仍可激活的重建投影，不负责 OSS 清理。

验收：真实 RabbitMQ 投递后无需人工扫描即自动执行，三路均生效，重复投递只执行一次，延迟重试按到期时间执行且不提前；attempt 1 迟到而 attempt 2 已开始，不应用旧回执；持久回执事件仅在提交后发出并可重放最新回执，监听异常被隔离；尚无绑定的资料可激活但搜不到，课程上线有效节绑定后可搜，无需重算资料向量。A/B 当前绑定、C 只有草稿时只归 A/B；版本变化不复用旧绑定。

## 阅读、组件与站内链接

- **01 → 04：同一阅读版本。** C-03 返回当前 `contentId`，TOC 和 C-04 正常／预取返回相同版本键。正文投影至少含 `{courseId,contentId,sectionId,bodyMarkdown,references}`；复校验与字节计算沿用既有夹具。04 不混拼两个版本，读取 GET 不登记课程／节访问。
- **01 → 04：共用 renderer。** 输入 Markdown、结构化引用与宿主提供的引用展示能力。renderer 不发请求、签名或上报，04 在当前路由通过校验后才传 02 的同源打开地址；乐观阶段只传占位，不能让图片／iframe 提前请求。重试沿用同次打开的 visitId。01 编辑预览使用专用权限和地址。
- **03 → 04：Dashboard 与路由。** 04 挂载 03 的发现组件；发现、续学各自取数和重试，Dashboard 不传个人历史。课程卡、登录搜索命中和续学共用 `/courses/{courseId}`、`/courses/{courseId}/sections/{sectionId}`；阅读入口负责登录及当前版本校验。匿名不带内部章节或资料定位；登录资料命中只链接经授权的课程／节，不产生独立资料搜索结果或 OSS 链接。即使 04 阅读组件尚未挂载，前端仍注册合法 UUID 的课程详情权限路径：匿名渲染 403 课程拒绝页，提供登录和返回课程列表，且不请求详情或探测存在性；已登录未接入详情维持 404。仅当阅读组件已挂载时，登录才携带课程回跳目标；API C-03/C-04 的 401 契约不变。

## 访问事实与课程人数

- **02 → 04：** 02 回 302 之前提交唯一 MATERIAL 打开事实，公开批读的事实含 `{eventId,visitId,actorId,actorRoleSnapshot,countsAsStudent,occurredAt,materialId,materialVersionId,fileId,source,courseId?,contentId?,sectionId?}`。不能核实来源时课程上下文留空。04 只消费已提交事实、不读私表；异步投影按 eventId 幂等，可重放。02 不附写课程或节事件；04 不再按浏览器、OSS 响应或统计页打开补记。角色口径沿用 [KD-03](../../detailed-design/key-designs/KD-03-资料提取检索资格与访问事件.md#访问事件契约)。
- **04 → 01／03：** `getCourseCounts(courseIds)` 返回 `{asOf,items:[{courseId,studentCount}]}`，按逻辑课程去重、仅累计不同学生。权威零返回 0，缺可信值则省略，失败不能补零。03 批读并映射到发现卡；01 在 C-03 复用这一读端口，按既有 ST-02 口径映射 studentCount；04 保留 ST-02 的 HTTP 所有权。任何消费方不得从个人记录自行推导或用人数排序。

## 纠错目标与修订回执

- 04 的共用表单消费只读目标和允许的关联资料；02 接资料版本已知的入口，不允许自由填其他版本，提交复用 FB-01。04 把请求主体和目标交给证据端口：01 验课程／章／节的可见版本及所属关系，02 验实际资料版本、可访问性和原件；返回固定证据、可关联的资料范围、当前合格维护人标识。服务端不信任客户端标题、归属、处理人或短链；处理时重验当前维护资格，不复用提交时结论。
- 02 的 M-06 附 `feedbackId` 时，由 04 核对该资料是否在反馈固定关联范围，02 仍拥有送审事务、候选关联与审核回执。FB-03 只消费 02 的学生可见修订投影。重用[既有资料修订回执契约](../../detailed-design/03-公共契约交付清单.md#material-feedback-revision)，不新增审核捷径。

## 模型用量事实

03 保有实际出站的权威事实，给 04 只读查询；过滤 `{from,to,provider?,model?,purpose?,outcome?}` 使用半开时间窗，明细按 `startedAt DESC,callId DESC`，同一 callId 一条。`model` 单独使用时仍为精确模型 ID 匹配（跨供应商），`provider` 与 `model` 同时提供时精确匹配该供应商与模型的对。04 管管理员授权与 ST-06／ST-07 对外格式；03 的 `ModelUsagePort.summarize(Filter)` 在一次一致性读取中返回 `asOf`、全窗口合计和按 `(provider, model)` 分组，不以当前页代替汇总。调用者若要模型下拉选项，用同一时窗但不带 `provider`／`model`／`purpose`／`outcome` 筛选的汇总；每个选项以 `(provider, model)` 为身份。全窗口总计、按 `(provider, model)` 分组和日趋势均由 PostgreSQL 在同一筛选与一致快照内聚合，不读取或分页累加整窗明细；日趋势按 `Asia/Shanghai` 自然日分组，只返回有事实的日段，`bucketFrom/bucketTo` 为与 `[from,to)` 取交集的绝对时间，最多 31 天；普通汇总与明细分页不设该跨度上限。ST-07 通过 `ModelUsagePort.read(Filter, page, size)` 直接读取指定页，提供方在同一一致性读取中返回 `items,total,hasNext,asOf`，不累计前置页；页码从 1 起，当前偏移超过 `ModelUsagePort.MAX_PAGE_OFFSET`（10,000）的请求无效，下一偏移越界时 `hasNext=false`，页大小沿用全站 `PAGINATION_MAX_ITEMS`。两次 HTTP 查询各自报告读取时点，不承诺跨请求同一快照。PREPARED 计入 `prepared`，其中已出站的同时计入 `calls`，未结束时不计缺报。汇总、按模型分组和趋势由 PostgreSQL 逐字段聚合。查询成功且无实际出站调用，或该字段对所有出站调用均不适用时返回 0（向量和重排不要求输出及缓存命中）。有适用调用但没有实报值时返回 null，显示「未报告」。部分缺报只累计已报告值，保留实报 0。已结束的出站调用缺少任何适用字段时计入 `unknownUsage`，每次调用只计一次。在途调用单列，不计缺报。仅在趋势查询成功后将无记录时段补零，查询失败显示错误。依赖错误不返回空汇总。已出站但本地拒绝向量的请求仍保存供应商用量，重试另计；未发送的授权、MQ 重播或已有向量命中不新增调用；查询失败不伪装成空，端口不传原文、密钥、向量或原始错误。沿用 [共用 Token 字段](00-public-contract.md#9-模型调用用量契约)及 [04 的 ST-06／ST-07 接口约定](04-learning-and-feedback.md#管理端模型用量)。

索引交接按[Q-03](../../decisions/questions/Q-03-索引消息负载格式与投递交接.md)核对三路公共编解码、自动投递归属、提交后异步唤醒与到期调度、lockLatestReceipt 最新尝试、持久回执事件重放及 visibilityChanged 同事务失效。

## 学习记录标题与统计趋势

课程和资料模块分别实现 `LearningPorts.CourseRecordTitles` 与 `LearningPorts.MaterialRecordTitles`；学习记录模块合并结果。检索与模型模块通过 `ModelUsagePort.DailyAnalytics` 提供与汇总同条件的时间桶，不扫描调用明细。见 [学习记录标题与管理端统计决定](../../decisions/questions/Q-04-学习记录标题与管理端统计.md)。
