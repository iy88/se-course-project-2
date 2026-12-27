<!--
Version: 0.1.24
Version-Datetime: 2026-12-27T17:27:22+08:00
-->

# 课程模块接口契约

## 通用约定

| 项目 | 约定 |
|---|---|
| 前缀与格式 | `/api/v1`，JSON；字符集 UTF-8；时间为 ISO-8601 带偏移量（如 `2026-12-02T17:00:00+08:00`） |
| 标识 | `chapterId`、`sectionId` 与课程事项的 `transferId` 以标准 UUID 字符串传递；UUID 解析成功后仍须按课程、内容版本或事项校验归属 |
| 认证与会话 | 服务端 Session，浏览器以 `Secure`、`HttpOnly`、`SameSite=Lax` Cookie 携带令牌；写请求须带 CSRF 凭据（[共享接口约定](../02-共享接口约定.md)） |
| 授权 | 学生、待批教师、教师、管理员均具有学生能力，可读取开放课程；教师额外按维护关系管理课程，管理员额外管理任意课程及审核。权限包含不扩大对象范围 |
| 错误结构 | `code` 为稳定业务码，`message` 为错误说明。课程错误可附 `details` 对象和 `traceId`。不返回堆栈与内部字段 |
| 状态码 | 401 未认证、403 无权限、404 不存在或对当前角色不可见、409 状态冲突、503 依赖暂不可用 |
| 分页 | 请求 `page`（从 1 起）与 `size`（默认 20，最大 100）；列表响应 `{items,page,size,total}`，检索分页另含 `hasNext` |
| 排序 | 每个列表接口显式声明排序字段并以 `id` 作为同值 tie-breaker，保证分页稳定 |
| 幂等 | 按接口分别处理。重复同一审核决定返回当前记录，再次送审或撤回按申请状态判断 |
| 隐私 | 不返回学生标识、他人会话或未授权对象；日志记录操作者、对象标识与结果，不记录资料正文 |

## 数据结构

课程详情与小节响应提供 `hasPractice`，草稿和审核快照的 `practices` 带答案。仅练习审核冻结现有公开内容并替换练习，整课审核按草稿整体冻结。见[练习与收藏接口](课程练习与个人收藏.md)。

| 名称 | 主要字段 |
|---|---|
| `CourseDraftView` | `courseId`、`contentId`、`name`、`intro`、`cover`、`draftRevision`、`maintainers[{accountId,displayName,email?}]`、`chapters[{chapterId,seq,title,sections[{sectionId,seq,title,bindingCount}]}]`、`bindings[{bindingId,targetType,targetId,materialId,materialName,materialOpenable}]`、`materials[{materialId,materialName,logicalFileId,fileName,mediaType,availableVersionId,availableVersionNo,targetVersionId,targetVersionNo,targetVersionStatus,targetFileId,targetFileUploadState,targetFileExtractionState,bindable,maintainedByActor,shared,waitingForTargetVersion,inCurrentReview}]`、`practices`、`previouslyPublished`（是否曾成功上线，曾上线且 `published` 为空时按 `REPUBLISH` 送审）、`published{publishedContentId,publishedAt}`、`openReviewRequest{requestId,type,targetRevision,submittedAt}`、`pendingOfflineRequest{requestId,submittedAt}`、`publication{candidateContentId,status,failureCode,attempt}` |
| `CourseDetail` | `courseId`、`contentId`（当前上线版）、`hasPractice`、`name`、`intro`、`chapters[{chapterId,seq,title,sections[{sectionId,seq,title}]}]`、`materials[{materialId,materialName,targetType,targetId,materialVersionId,mediaType}]`、`materialTypes`、`materialTotal`、`accessSummary{studentCount}` |
| `SectionBody` | `contentId`（当前上线版）、`sectionId`、`courseId`、`hasPractice`、`title`、`chapterTitle`、`bodyMarkdown`、`references[{referenceId,logicalFileId,displayMode,materialName,materialVersionId?}]`、`prefetchBytes`、可空 `prev`／`next`（`sectionId,title`） |
| `ReviewRequestView` | `requestId`、`courseId`、`courseName`、`type`、`status`、`targetRevision`、`applicant{accountId,displayName}`、`reviewer`、`reason`、`requireModification`、`modificationRequirement`、`maintenanceItemId?`、`submittedAt`、`decidedAt`、`publishedContentId`、`snapshotId`、`precheck[]`、`jointReview`、`publicationProgress`；审核结果与发布进度分开 |
| `FrozenReviewMaterial` | 提交时冻结的 `materialId`、`materialVersionId`、`materialFileId`、`materialName`、`versionNo`、`fileName`、`mediaType`、`sizeBytes`、`materialUploadState`、`materialExtractionState`、`materialVersionStatus`、`previewPath` |
| `MaintenanceItemView` | `itemId`、`courseId`、`courseName`、`sourceReviewRequestId`、`requirement`、`disposition`、`status`、`assignee?`、`revision`、`progress?`、`conclusion?`、`pendingTransfer?`、`transferCandidates[{accountId,displayName,email}]`、`allowedActions[]`、`createdAt`、`updatedAt`、`closedAt?` |
| `SnapshotView` | `snapshotId`、`event`、`publishedFlag`、`takenAt`、`content{name,intro,cover,chapters,sections,practices}`（节含冻结的正文与引用）、`bindings[{targetType,targetId,materialId,materialName,versionLabel,openable}]`、`taxonomy` |
| `Precheck` | `code`、`message`、`failureCode`（可空） |

`CourseDetail.accessSummary` 当前置空。课程主页独立读取 [ST-02](学习统计.md#st-02-课程累计访问学生数)；公开发现卡片另由目录服务批量填充课程级汇总。

`pendingTransfer` 只显示当前有效待确认请求，字段为 `transferId`、`targetAccountId`、`targetDisplayName`、`requestedAt`；资格变化时立即移除接受入口。事项状态冲突返回 `MAINTENANCE_ITEM_CONFLICT`，当前修订不符返回 `MAINTENANCE_REVISION_CONFLICT`，重复键负载冲突返回 `IDEMPOTENCY_CONFLICT`，目标失格沿用 `MAINTAINER_INELIGIBLE`。

### 关键词分页

匿名 `GET /public/courses` 和登录 `GET /courses` 的非空关键词查询均重传关键词、分类、标签和 `page,size`。响应为 `{items,page,size,total,hasNext,indexVersion,pageResetReason?}`。每次沿用请求的合法 `size`，受全局分页上限约束。`total` 是排名可翻的去重课程数，最多 100，不是全库计数。`indexVersion` 是不透明的当前索引版本，不能代替身份凭据。

| 同一查询的请求头 `X-Course-Index-Version` | 实际响应页及原因 | 客户端 |
|---|---|---|
| 缺失或空白 | 始终第 1 页，`MISSING_INDEX_VERSION`，包括首搜已传第 1 页 | 保存当次版本；普通首搜不弹更新提示 |
| 与 PostgreSQL 当前版本不同 | 始终第 1 页，`INDEX_VERSION_CHANGED`，即使他人已回填新版排名 | 使用同次响应更新列表、页码、高亮和版本，显示「搜索结果已更新，已返回第 1 页」；空结果也提示，不补发请求 |
| 与当前版本一致 | 返回请求页，不含 `pageResetReason`；缓存未命中或过期时同次重建并切页 | 后续翻页带回上次响应的版本 |

先校验参数，再根据版本决定实际页，最后按排名判断越界。非法参数或同版越界返回 400 `INVALID_REQUEST`；空排名只接受实际第 1 页。Redis 或必要依赖失败、有限重试仍不一致返回 500 `COURSE_SEARCH_UNAVAILABLE`。学生或教师共享缓存未命中的查询 Embedding 耗尽 5 小时或 7 日个人额度返回 429 `MODEL_BUDGET_EXCEEDED`（附 `Retry-After`），已有在途占用占满余额返回 429 `MODEL_BUDGET_CONCURRENCY_LIMITED`；空词、缓存命中、翻页、管理员、匿名与系统调用豁免。空关键词忽略版本头，匿名目录用 `cursor/limit`，登录目录用 `page/size`，不返回版本和重置原因。

C-02 保持登录鉴权。空关键词走 PG 浏览，非空关键词按[混合检索设计](../key-designs/课程与关联资料混合检索.md)返回当前课程、章／节或关联可用资料的命中；独立匿名端点只召回公开摘要及章／节标题，返回[公开课程信息和公开命中摘要](../key-designs/课程分类与公开发现.md#公开读边界)。匿名端点为 `GET /public/courses`。首页「课程发现」与 Dashboard 卡片批量附带 ST-02 的课程汇总，匿名首页仅投影 `accessSummary.studentCount`（统计不可用则省略），不返回节／资料统计或个人记录，ST-02 本身仍需登录。

## 接口清单

| 编号 | 方法 与路径 | 调用者及权限 | 请求 | 成功响应 | 失败 | 并发与幂等 | 事务 | 测试 |
|---|---|---|---|---|---|---|---|---|
| C-01 | `POST /courses` | 获批教师、管理员 | `{name,intro?}` | 201 `{courseId,draftRevision}` | 401、403（待批教师／学生）、409 | 每次创建产生新课程，不支持重放去重 | 插 `course` + `course_maintainer` + `DRAFT` 内容 | TC-01 |
| C-02 | `GET /courses` | 登录学生（教师／管理员按权限包含） | [分页及可选版本头](#关键词分页)、`keyword?`、分类／标签筛选 | 200 课程摘要；空关键词按首次发布时间倒序、课程 ID 升序，关键词按混合排名，附已授权的命中摘要；每课一条 | 400 越界或参数错误；401；429 `MODEL_BUDGET_EXCEEDED`／`MODEL_BUDGET_CONCURRENCY_LIMITED`；关键词检索依赖失败返回 500 `COURSE_SEARCH_UNAVAILABLE` | 只读 | 无 | TC-02、TC-28 |
| C-03 | `GET /courses/{courseId}` | 学生；教师／管理员 | `materialScope`、`mediaType`、`materialVersionId`（定位来源资料）、`page`、`size`（仅资料列表） | 200 `CourseDetail`，资料按 `bindingCreatedAt ASC, bindingId ASC` 排序。PUBLIC 仅课程直接绑定，ALL 合并各节。两栏均取有效资料，按资料去重后筛选、分页，返回 materialVersionId、mediaType、筛选后总数 materialTotal 和栏内类型 materialTypes。省略范围保留绑定明细 | 401、404（未开放或不存在） | 只读 | 无 | TC-02 |
| C-04 | `GET /courses/{courseId}/sections/{sectionId}` | 学生；教师／管理员 | `contentId?`、`maxBytes?`、`validateOnly?` | 200 `SectionBody` 或预取结果，校验模式为 204 | 400、401、404、409 | 只读 | 无 | TC-02 |
| C-05 | `GET /courses/{courseId}/draft` | 当前维护教师、管理员 | 无 | 200 `CourseDraftView` | 401、403、404 | 只读 | 无 | TC-03 |
| C-05b | `POST /courses/{courseId}/draft/materials` | 当前维护教师、管理员 | `{name,versionNote,file:{fileName,mediaType,sizeBytes,checksumAlgorithm?,checksum?}}`，可选 `Idempotency-Key` | 201 `{materialId,versionId,upload:UploadTicket}` | 401、403、404、409、503 | 同请求键同负载复用；不改变课程 `draftRevision` | 通过资料模块公开契约创建资料与首个 `EDITING` 版本并签发票据 | TC-29 |
| C-06 | `PUT /courses/{courseId}/draft` | 当前维护教师、管理员 | `{name,intro,draftRevision}` | 200 `{draftRevision}` | 401、403、409 `DRAFT_REVISION_CONFLICT` | 乐观锁，基于 `draftRevision` | 更新内容 + `draft_revision+1` | TC-03 |
| C-07 | `PUT /courses/{courseId}/draft/structure` | 当前维护教师、管理员 | `{chapters[{chapterId?,seq,title,sections[{sectionId?,seq,title}]}],draftRevision}` | 200 `{draftRevision, chapters[...]}` | 401、403、409 | 全量替换，乐观锁 | 同事务更新章／节结构，保留仍存在的节 ID 对应的正文和引用 | TC-03 |
| C-08 | `PUT /courses/{courseId}/draft/bindings` | 当前维护教师、管理员 | `{bindings[{targetType,targetId?,materialId}],draftRevision}` | 200 `{draftRevision, bindings[...]}` | 401、403、404 `MATERIAL_NOT_FOUND`、409 `BINDING_RESTRICTED`／`DRAFT_REVISION_CONFLICT` | 全量替换；新增绑定逐条校验限制开关 | 同事务替换绑定 | TC-03、TC-05 |
| C-09 | `POST /courses/{courseId}/review-requests` | 当前维护教师、管理员 | `{type,draftRevision,note?}` | 201 `ReviewRequestView`，`precheck` 为空数组 | 400、401、403、404、409（见下文 C-09） | 同一课程至多一条 `OPEN` 申请 | 锁课程，冻结课程候选、练习及适用的随附资料，写入申请和通知意图 | TC-04、TC-29 |
| C-10 | `POST /courses/{courseId}/offline-requests` | 当前维护教师、管理员 | `{reason}` | 201 `ReviewRequestView` | 400、401、403、404、409 `COURSE_NOT_PUBLISHED`／`REVIEW_REQUEST_EXISTS` | 与 C-09 共用同一课程的 `OPEN` 唯一约束 | 插入下线申请，不生成课程候选 | TC-04 |
| C-11 | `POST /review-requests/{requestId}/decisions` | 仅管理员 | `{decision:"APPROVE"/"REJECT",targetRevision?,reason?,requireModification?,modificationRequirement?}` | 200 `ReviewRequestView`，要求修改时附 `maintenanceItemId` | 400、401、403、404、409（见下文 C-11） | 锁申请，重复同一决定返回已存结果 | 批准上线时登记发布意图，驳回要求修改时写待办和通知意图 | TC-04、TC-06、TC-17、TC-29 |
| C-12 | `POST /review-requests/{requestId}/withdraw` | 申请人本人，已降为待批的原申请人也可撤回 | 无 | 200 `ReviewRequestView` | 401、403、404、409 `REVIEW_REQUEST_CLOSED` | 只可撤回 `OPEN` 申请，重复撤回返回 409 | 关闭申请 | TC-06 |
| C-13 | `GET /courses/{courseId}/snapshots` | 当前维护教师、管理员 | `page`、`size` | 200 快照摘要列表（按 `takenAt` 倒序，`snapshotId` 兜底） | 401、403、404 | 只读 | 无 | TC-07 |
| C-14 | `GET /courses/{courseId}/snapshots/{snapshotId}` | 当前维护教师、管理员 | 无 | 200 `SnapshotView` | 401、403、404 | 只读 | 无 | TC-07 |
| C-15 | `PUT /courses/{courseId}/maintainers` | 管理员；当前维护教师可添加其他获批教师或解除自己 | `{add: UUID[], remove: UUID[]}` | 200 `{maintainers[...]}` | 401、403、409 `MAINTAINER_INELIGIBLE` | 幂等集合更新；允许课程暂时没有维护人（BR-66）；同事务重算待办归属 | 更新维护关系、写 `course_maintainer_event`；必要时更新待办 `disposition` 并写提醒 | TC-08、TC-17 |
| C-16 | `GET /maintenance-items`；`GET /maintenance-items/{itemId}` | 当前课程维护人、管理员 | 列表 `status?`、`disposition?`、`page`、`size` | 200 列表或 `MaintenanceItemView` | 401、403、404 | 只读 | 无 | TC-17、TC-22—24 |
| C-17 | `POST /maintenance-items/{itemId}/actions` | 按动作与当前资格校验 | `action`、`expectedRevision`、动作字段；`Idempotency-Key` | 200 `MaintenanceItemView` | 400、401、403、404、409、503 | 锁课程并核对修订号；命令回执去重 | 事项、请求、历史和必要通知意图原子更新 | TC-22—24 |
| C-18 | `GET /maintenance-items/{itemId}/history` | 同 C-16 详情 | `page`、`size` | 200 `MaintenanceItemEventView` 分页 | 401、403、404 | 只读；`seq ASC` | 无 | TC-22—24 |

课程草稿分类与标签通过独立的分类接口读写，分类审核在冻结详情中返回，编辑统一用 `draftRevision` 控制；现有审核决定与发布就绪状态分开，详见[分类和标签审核](../key-designs/课程分类与公开发现.md#创建编辑与送审)。手动或级联下线仍立即取消可见性，并在同一事务推进课程发布代、作废待发布候选；不等待索引清理。见[下线与待发布候选的并发](../key-designs/课程与关联资料混合检索.md#下线与待发布候选的并发)。

Q-05：`GET /admin/course-review-requests/{requestId}` 返回 `attachedMaterials[]`（冻结的 `materialVersionId`、`materialFileId` 与 `previewPath`），管理端复用 `GET /material-versions/{versionId}/preview?fileId={fileId}` 校验并预览原件；列表与详情分别返回审核结果和 `publicationProgress`。联合通过后索引与 Embedding 异步执行，课程与资料双方最新回执均核验后才在同一发布事务切换公开指针；部分失败、撤回与重放遵循 [Q-05](../../decisions/questions/Q-05-课程与资料联合审核.md)。

C-04 的学生节正文和教师节编辑／草稿预览按[节正文与资料嵌入设计](../key-designs/课程节正文编辑与资料嵌入.md)扩展。正文读取与 TOC 分开，TOC 不回正文；节正文和引用统一按草稿修订保存，正式资料引用使用鉴权后跳转至 OSS 短签的读取入口；引用提供 `materialVersionId` 时以可选 `versionId` 锁定所展示资料版本，省略时兼容旧调用方。端点与字段见以下表格及[资料模块接口](API-资料模块.md)。

### 草稿、分类、封面和审核工作台

| 方法与路径 | 权限与输入 | 响应与失败 |
|---|---|---|
| `GET /admin/courses` | 仅管理员。按草稿名称搜索，支持 `keyword,page,size`，按更新时间倒序、课程 ID 升序分页 | 200 分页，含课程名称、维护人（与 C-05 共用 `CourseMaintainerContact`，按授权顺序返回昵称与邮箱，账号缺失或离线目录无邮箱时允许省略邮箱）、发布状态（未上线、已上线、已下线）、最近审核状态与更新时间。沿用教师端草稿及小节编辑接口与修订校验，无需变更维护关系，保存后仍须按原流程审核发布 |
| `GET /me/courses` | 教师、管理员。可传 `keyword,page,size`，按当前维护权限取课程 | 200 分页，条目含 `courseId,name,draftRevision,publishedContentId,openReviewRequestId,updatedAt` |
| `GET /courses/{courseId}/toc` | 登录且具学生能力。只读当前上线版 | 200 `{courseId,contentId,chapters}`，章下只有节标识、顺序和标题；未开放或不可见返回 404 |
| `GET /courses/{courseId}/draft/sections/{sectionId}/body` | 当前维护教师或管理员 | 200 `{draftRevision,bodyMarkdown,references}`，按草稿和节校验归属 |
| `PUT /courses/{courseId}/draft/sections/{sectionId}/body` | 同上。传 `{draftRevision,bodyMarkdown,references:[{referenceId,logicalFileId,displayMode}]}` | 200 同读响应。校验修订、引用标记及文件绑定，冲突保留原草稿 |
| `GET /courses/{courseId}/draft/taxonomy` | 当前维护教师或管理员 | 200 `{draftRevision,category,tags,renameCategory,renameTags}`，目录条目含 `id,name,status,directoryRevision,sortOrder` |
| `PUT /courses/{courseId}/draft/taxonomy` | 同上。传当前修订、`category,tags`、`newCategory,newTags,renameCategory,renameTags`；新建项含 `clientRef,name`，改名项含 `directoryId,expectedDirectoryRevision,name`；绑定目标可指向 `directoryId` 或本次新建的 `clientRef` | 200 分类视图；无效提案或目录已变更时拒绝，暂不改变线上名称 |
| `GET /course-taxonomy` | 教师、管理员。必传 `kind=category\|tag`，可传 `keyword,page,size` | 200 目录分页，条目返回真实 `sortOrder`，按排序值和 ID 升序；`kind` 非法为 400 |
| `PUT /admin/course-taxonomy/{directoryId}` | 管理员。必传同一 `kind`，请求体 `{expectedDirectoryRevision,disabled?,sortOrder?}` | 200 目录条目，含更新后的排序值和修订号。仅修改排序时保留原状态。修订冲突或仍有线上引用时拒绝停用 |
| `POST /courses/{courseId}/draft/cover-uploads` | 当前维护教师或管理员。传 `{sizeBytes,mediaType}` | 201 `{uploadId,mediaType,putUrl,requiredHeaders,expiresAt}`。文件规格无效 422；存储失败 503 |
| `PUT /courses/{courseId}/draft/cover` | 同上。传 `{draftRevision,uploadId?,mediaType?}`，省略 `uploadId` 表示移除 | 200 `{draftRevision}`。修订冲突或未上传为 409，文件不合格 422，存储失败 503 |
| `GET /courses/{courseId}/covers/{contentId}` | 当前维护教师或管理员。核对内容归属，供草稿或审核预览 | 302 短签，`private, no-store`；缺封面或版本不存在 404，签名失败 503 |
| `GET /public/course-covers/{courseId}` | 公开。只解析课程当前上线版 | 302 短签，`public, max-age=60`；缺封面、课程未上线或不存在均 404 |
| `GET /admin/course-review-requests` | 管理员。可传 `type,status,page,size`，`type` 支持 C-09 四类申请及 `OFFLINE`，可用 `PRACTICE_UPDATE` 筛选仅练习审核 | 200 审核单分页，发布进度与审核结论独立 |
| `GET /admin/course-review-requests/{requestId}` | 管理员。按审核单取冻结输入 | 200 `{request,candidate,previous,taxonomy,attachedMaterials}`。`request.precheck` 按需列出随附资料提取、发布进度和绑定复核提示。不存在返回 404 |
| `POST /admin/course-publications/{contentId}/retry` | 管理员。可传 `Idempotency-Key`；复核当前仍可重试的失败候选 | 202 `{candidateId,publicationEpoch,attempt}`，后台核验后才切换上线指针；失效候选返回冲突 |

节正文支持两种查询模式。常规读取可附 `contentId` 锁定当前版本，错配返回 409 `COURSE_CONTENT_CHANGED`。附 `maxBytes` 时按正文和引用的 JSON 字节计量，超限返回 200 `{prefetchOutcome:"TOO_LARGE",requiredBytes,contentId}`。仅校验用 `validateOnly=true`，必须附 `contentId` 且不能附 `maxBytes`，成功返回 204。正常正文、超限响应和 204 均为 `private, no-store`。节正文和目录查询不计访问，真实访问走[学习统计](学习统计.md)。

封面上传、内容核查和读取寿命见 [OSS 课程封面](OSS对象存储.md#课程封面)。教师从工作区进入课程草稿，管理端从课程模块进入审核、资料和分类页；冻结候选、旧版对照、材料原件及发布重试都由管理员接口控制。

## 关键接口详述

### C-09 提交课程审核

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-01、FR-03、FR-17，BR-05、BR-06、BR-10、BR-12、BR-81，UC-06、UC-07，[Q-11](../../decisions/questions/Q-11-课程与小节练习.md) |
| 方法与路径 | `POST /api/v1/courses/{courseId}/review-requests` |
| 调用者及权限 | 获批教师且为当前维护人，或管理员；待批教师与学生 403 |
| 请求 | `type` ∈ `FIRST_PUBLISH`／`UPDATE_PUBLISH`／`PRACTICE_UPDATE`／`REPUBLISH`。`draftRevision` 为调用方所见的草稿修订号。`note` 可选，编辑器限制为 500 字 |
| 成功响应 | 201 `ReviewRequestView`，`precheck` 为空数组。管理员从审核详情读取当前检查提示 |
| 失败响应 | 400 `INVALID_REVIEW_TYPE`，401 未登录，403 无维护权，404 课程不存在。409 包括 `REVIEW_REQUEST_EXISTS`、`DRAFT_REVISION_CONFLICT`、`REVIEW_TYPE_INVALID`。仅练习送审另有 `PRACTICE_UNCHANGED`、`PRACTICE_SECTION_CHANGED`。整课送审还须满足[资料冻结条件](../key-designs/KD-01-课程组织审核与上线.md#课程与资料联合审核q-05组长已确认) |
| 前置与后置 | 课程没有 `OPEN` 申请。首次上线要求从未发布，更新课程或仅更新练习要求当前已上线，重新上线要求曾发布且当前已下线。新申请为 `OPEN`，`targetRevision = draftRevision`，当前公开内容不变 |
| 并发与幂等 | 锁课程行，核对维护权与草稿修订号。部分唯一索引 `UNIQUE (course_id) WHERE status = 'OPEN'` 适用于全部申请类型。查到已有申请时返回 409 和现有 `requestId` |
| 事务 | 整课送审从草稿复制内容、绑定与练习，按需冻结随附资料。仅练习送审从当前上线版复制其他内容，以草稿中的全部练习替换原卷，不占用草稿资料候选。冻结候选、申请和通知意图同事务写入 |
| 隐私 | 响应不含其他申请人信息；`precheck` 不返回资料正文 |
| 测试关联 | TC-04 |

### C-11 审核决定

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | BR-05、BR-07、BR-08、BR-09、BR-11、BR-54、BR-62、BR-63、BR-81，UC-07 |
| 方法与路径 | `POST /api/v1/review-requests/{requestId}/decisions` |
| 调用者及权限 | 仅管理员；允许审核本人提交的申请，须审计（BR-05） |
| 请求 | `decision` 为 `APPROVE` 或 `REJECT`。管理端批准非下线申请时必须带上所见的 `targetRevision`。接口允许省略，传入时核对申请修订号。驳回须填 `reason`，`requireModification=true` 时还须填 `modificationRequirement`。管理端分别限制为 1,000 和 2,000 字 |
| 成功响应 | 200 `ReviewRequestView`。批准上线时已返回候选的 `publishedContentId`，`publicationProgress` 表示发布进度。激活成功后进度为 `PUBLISHED`，写入 `snapshotId` 并切换公开指针。批准下线直接写下线快照。驳回时附 `reason`，要求修改时附 `maintenanceItemId` |
| 失败响应 | 400 `INVALID_DECISION`、`INVALID_REQUEST`、`MODIFICATION_REQUIREMENT_REQUIRED`，401 未登录，403 无审核权，404 申请不存在。409 包括 `REVIEW_REQUEST_CLOSED`、`DRAFT_REVISION_STALE`、`PRACTICE_BASE_CHANGED`、`REVIEW_CANDIDATE_MISSING`、`CANDIDATE_SUPERSEDED`、`EXTRACTION_NOT_READY`、`COURSE_NOT_PUBLISHED` |
| 前置与后置 | 首次决定要求申请为 `OPEN`。批准上线始终核对申请修订号、当前草稿与冻结候选，联合审核还须核对随附资料。仅练习审核要求送审时的上线版仍为当前版。批准后学生继续访问原版，直到候选激活。驳回保留原版 |
| 并发与幂等 | 先锁申请行。重复批准已通过的申请或重复驳回已驳回的申请，返回 200 和当前记录，已有待办沿用原 `maintenanceItemId`。对已关闭申请作出不同决定返回 409 |
| 事务 | 批准上线时沿用送审冻结的候选，记录决定、待发布任务与 Outbox 意图。索引核验后另起事务复核目录和绑定资料并激活。驳回、待办与[通知意图](../key-designs/统一站内通知.md#来源触发与接收人)同事务提交。详见 [KD-01](../key-designs/KD-01-课程组织审核与上线.md#锁顺序与事务边界) |
| 隐私 | 响应仅含课程与申请信息；审核人及角色随申请记录保存 |
| 测试关联 | TC-04、TC-06、TC-17 |

### C-08 保存草稿绑定

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | BR-15、BR-20、BR-22、BR-25、BR-42、BR-55；UC-06 主过程2 |
| 方法与路径 | `PUT /api/v1/courses/{courseId}/draft/bindings` |
| 调用者及权限 | 当前维护教师、管理员 |
| 请求 | `draftRevision`；`bindings[]`：`targetType` ∈ `COURSE`／`SECTION`，`SECTION` 时 `targetId` 必须是本草稿内的节，`materialId` 必须存在 |
| 成功响应 | 200 `{draftRevision, bindings[{bindingId,targetType,targetId,materialId,materialName,materialOpenable}]}` |
| 失败响应 | 401；403；404 `MATERIAL_NOT_FOUND`／`SECTION_NOT_FOUND`；409 `BINDING_RESTRICTED`（资料开启关联限制，BR-42）、`DRAFT_REVISION_CONFLICT` |
| 前置与后置 | 前置：草稿版本一致；新增绑定不违反限制开关；后置：绑定集合整体替换，`draft_revision+1`，学生可见内容不变 |
| 并发与幂等 | 全量替换 + 乐观锁；重复提交同一集合结果一致 |
| 事务 | 单事务替换绑定并递增版本；不做对象层调用 |
| 隐私 | 返回资料名称（学生可见信息），不返回维护人或其他管理字段 |
| 测试关联 | TC-03、TC-05 |

### C-16 查看课程维护待办

仅当调用者可以发起移交（`REQUEST_TRANSFER`）时，详情与 C-17 动作结果的 `transferCandidates` 才列出本课程除本人外的合格维护人（`accountId`、`displayName`、`email`）。列表和其他调用者均收到空数组。界面按邮箱或昵称筛选，选定后提交 `targetAccountId`，服务端重新校验资格。待处理移交的 `targetDisplayName` 用于显示接收人昵称。

C-16 在维护事项详情中返回当前负责人的身份信息。客户端依据事项返回的 `assignee` 展示负责人。

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-01；BR-67；UC-07A 驳回分支 |
| 方法与路径 | `GET /api/v1/maintenance-items` |
| 调用者及权限 | 当前维护人可查看本课程全部事项，含办理中及办结；管理员可查看事项并按归属筛选管理员待办 |
| 请求 | `status?`（缺省 `OPEN`）、`disposition?`（`SHARED_POOL`／`ADMIN_PENDING`／`ASSIGNED`）、`page`、`size`；详情返回单项 |
| 成功响应 | 200 `MaintenanceItemView`；列表按 `createdAt DESC, itemId ASC`，按钮按 `allowedActions` 投影 |
| 失败响应 | 401、403；不可见的事项详情返回 404 |
| 前置与后置 | 只读；不改变待办归属、负责人或课程审核状态 |
| 并发与幂等 | 只读，无幂等键 |
| 事务 | 无 |
| 隐私 | 不返回其他课程的草稿内容；管理员列表可显示课程名称与修改要求 |
| 测试关联 | TC-17 |

### C-17 处理课程维护事项

所有动作必须提交 `expectedRevision` 与 `Idempotency-Key`。下表给出额外字段和调用者；完整守卫与状态转换见 [KD-01](../key-designs/KD-01-课程组织审核与上线.md#课程维护事项)。

| `action` | 额外字段 | 当前调用者 |
|---|---|---|
| `CLAIM` | 无 | 共享池的当前维护人或管理员；管理员待办仅管理员 |
| `ASSIGN_FALLBACK` | `targetAccountId` | 管理员待办的管理员；目标为获批教师 |
| `REQUEST_TRANSFER` | `targetAccountId` | 当前负责人；目标为另一名仍有维护关系的获批教师 |
| `ACCEPT_TRANSFER`／`REJECT_TRANSFER` | `transferId` | 指定请求的受邀教师 |
| `WITHDRAW_TRANSFER` | `transferId` | 发起请求的当前负责人 |
| `RETURN_TO_POOL` | 无 | 当前负责人 |
| `UPDATE_PROGRESS` | 非空 `progress` | 当前负责人 |
| `COMPLETE` | 非空 `conclusion` | 当前负责人 |

详情和列表中的 `allowedActions` 只是当前可用入口。写入时重新鉴权：未登录 401；已认证但无业务角色或无动作权 403；事项或指定请求不在可见范围 404；请求格式错误 400。状态、修订号、正在等待的请求或目标资格冲突为 409，刷新后按当前状态操作；依赖失败 503 可按原键重试。

对于新提交的 `ACCEPT_TRANSFER`／`REJECT_TRANSFER`，C-17 在事项锁内校验请求体的 `transferId` 是否属于该事项、仍是当前待确认请求，以及当前调用者是否具备该请求的动作权。原请求已撤回、关闭或已由同事项的另一请求接替时，按上文的状态冲突或可见性规则拒绝；不得使用当前请求的 ID 代替请求参数。已提交命令的重放沿用原幂等契约。[通知跳转](站内通知.md#页面及业务跳转)

### C-18 查看处理历史

`MaintenanceItemEventView` 包含 `seq`、`occurredAt`、`actorType`、`actor?`、`action`、`fromAssignee?`、`toAssignee?`、`transferId?`、`targetUser?`、`reason?`、`progress?`、`conclusion?`。系统动作的 `actorType=SYSTEM`，保留必要的资格变化或移交关闭原因。页内按事件序号升序；事项权限变化后重新校验可见性。

## 错误码

| 业务码 | HTTP | 含义 |
|---|---|---|
| `AUTHENTICATION_REQUIRED` | 401 | 未登录或会话失效 |
| `FORBIDDEN` | 403 | 角色不足或缺少当前课程的维护权限 |
| `INVALID_REVIEW_TYPE` | 400 | C-09 不支持所传的申请类型 |
| `COURSE_NOT_FOUND` | 404 | 课程不存在 |
| `COURSE_NOT_PUBLISHED` | 404 | 读取尚未开放的课程或试卷 |
| `SECTION_NOT_FOUND` | 404 | 节不存在或不属于该课程 |
| `MATERIAL_NOT_FOUND` | 404 | 资料不存在 |
| `DRAFT_REVISION_CONFLICT` | 409 | 草稿已被并发修改 |
| `DRAFT_REVISION_STALE` | 409 | 通过上线时目标修订不一致或草稿已变更；草稿已变更须结束原申请并重新送审 |
| `REVIEW_REQUEST_EXISTS` | 409 | 已有待批申请 |
| `REVIEW_REQUEST_CLOSED` | 409 | 申请已结束，不能改判或再次撤回 |
| `REVIEW_TYPE_INVALID` | 409 | 所选申请类型与课程发布状态不符 |
| `PRACTICE_UNCHANGED` | 409 | 仅练习送审时，草稿练习与上线版相同 |
| `PRACTICE_SECTION_CHANGED` | 409 | 练习涉及未上线的小节或草稿删除了仍有上线试卷的小节，须随整课送审 |
| `PRACTICE_BASE_CHANGED` | 409 | 批准仅练习申请时，原上线基准缺失或已变化 |
| `REVIEW_CANDIDATE_MISSING`／`CANDIDATE_SUPERSEDED` | 409 | 冻结候选缺失、归属或修订号不符 |
| `COURSE_NOT_PUBLISHED` | 409 | 申请或批准下线时已无上线内容 |
| `BINDING_MATERIAL_NOT_AVAILABLE` | 409 | 发布激活时绑定资料资格复核失败，当前公开指针保持不变 |
| `BINDING_RESTRICTED` | 409 | 资料处于关联限制状态 |
| `SHARED_MATERIAL_UPDATE_PENDING` | 409 | 共享资料目标版本尚未生效，课程暂不能送审 |
| `MATERIAL_CANDIDATE_IN_REVIEW` | 409 | 引用的非共享资料候选已在其他审核流程中 |
| `MATERIAL_FILE_NOT_CONFIRMED` | 409 | 随课程送审的资料文件尚未确认 |
| `MATERIAL_NOT_MAINTAINED` | 403 | 非资料维护人且非管理员更新资料 |
| `EXTRACTION_NOT_READY` | 409 | 联合批准时随附文件或其提取结果未就绪。审核详情中的对应提示码为 `MATERIAL_EXTRACTION_NOT_READY` |
| `CANDIDATE_RESERVED_BY_JOINT_REVIEW` | 409 | 资料候选被联合审核占用，独立资料操作冲突 |
| `DRAFT_MATERIAL_NOT_AVAILABLE`／`DRAFT_MATERIAL_NOT_FOUND` | 409 | 草稿引用资料没有可用版本或已不存在 |
| `MODIFICATION_REQUIREMENT_REQUIRED` | 400 | 标记要求修改但未填写修改要求 |
| `INVALID_DECISION` | 400 | 不支持的审核决定 |
| `MAINTAINER_INELIGIBLE` | 409 | 目标用户不是获批教师 |
| `REVIEW_REQUEST_NOT_FOUND` | 404 | 审核申请不存在 |
| `DEPENDENCY_UNAVAILABLE` | 503 | 数据库或依赖暂不可用 |

## 确认

| 项目 | 内容 |
|---|---|
| 决定人 | 张新悦；审核与复核由袁尚峰（`iy88`）在设计 PR 中执行 |
| 使用方 | 前端工作台与学习端、统计包（访问事件）、反馈包（维护人） |
| 草稿写入 | C-05—C-08 沿用独立读写契约及 `draftRevision`；接口合并需另行评审 |
