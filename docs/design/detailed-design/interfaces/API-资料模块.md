<!--
Version: 0.1.26
Version-Datetime: 2026-12-25T00:00:05+08:00
-->

# 资料模块接口契约

管理端从资料列表的名称链接进入 `/materials/$materialId`。详情区分最新版本和当前可用版本，标明所选预览版本，仅使用该版本已确认的文件请求预览。无可用文件时显示原因。PDF 预览和新窗口打开各自请求所选版本与文件的预览入口，使用 `Range: bytes=0-4` 校验重定向后的 206、PDF 类型、长度与文件头。拒绝、签名失效或错误文档显示失败提示，可重新授权加载。管理预览不计学习访问。变更维护人与上传新版本在详情页操作，列表与详情均保留撤下入口，沿用同一可用条件和确认流程。

## 通用约定

认证、错误结构、分页上限和隐私规则见[课程模块接口契约](API-课程模块.md)。资料工作台按授权过滤后再分页。本模块另有两处特殊约定：

- **对象层**：上传与读取全部通过[OSS 对象存储接口](OSS对象存储.md)完成。资料模块只决定"何时申请、何时确认、何时读取、何时请求清理"，对象键、签名、回执、对象状态与重试由该契约定义。调用关系为 OSS-01 `prepareUpload`、OSS-02 `confirmUpload`、OSS-03 `openObject`（后端）、OSS-04 `requestCleanup`、OSS-05 `issueReadUrl`（浏览器）；资料对外的 `uploadId` 及涉及对象层的 `objectId` 均沿用 OSS 契约的标准 UUID 字符串，资料文件表以原生 UUID 保存相应引用。上传采用后端签名、前端直传、服务端确认：文件字节不经过本模块。
- **登录**：全部接口要求有效 Session，含 M-16 的分享链接直达（BR-52、DEC-110）。

## 数据结构

| 名称 | 主要字段 |
|---|---|
| `MaterialManagementView` | `materialId`、`name`、`maintainer{accountId,displayName}`、`restrictNewBinding`、`currentAvailableVersionId`、`versions[{versionId,versionNo,status,versionNote,submittedAt,effectiveAt,fileSetFingerprint,review{decision,reason,reviewer,decidedAt},file:{fileId,fileName,mediaType,sizeBytes,uploadState,extractionState}}]`、`openTakedownRequest{requestId,status,submittedAt,targetVersionId}` |
| `MaterialVersionView` | `versionId`、`materialId`、`versionNo`、`status`、`versionNote`、`fileSetFingerprint`、`file`、`canSubmit`、`submitBlockers[{code,fileId?}]` |
| `UploadTicket` | `fileId`、`fileName`、`uploadId`、`putUrl`、`requiredHeaders`、`expiresAt`（由 OSS-01 返回，本模块原样透出） |
| `TakedownImpact` | `fingerprint`、`targetVersionId`、`targetVersionNo`、`publishedCourses[{courseId,courseName,publishedContentId,bindings[{targetType,targetId}]}]`、`draftOnlyCourses[{courseId,courseName,draftRevision,bindings[{targetType,targetId}]}]`、`computedAt` |
| `TakedownRequestView` | `requestId`、`materialId`、`targetVersionId`、`status`、`reason`、`impactConfirmedVersionId`、`impactConfirmedAt`、`reviewer`、`decisionReason`、`decidedVersionId`、`autoWithdrawnVersionId`、`decidedAt` |
| `ExtractionView` | `versionId`、`status`、`fileSetFingerprint`、`attempt`、`extractorName`、`extractorVersion`、`blockCount`、`charCount`、`blocks[{blockId,fileId,objectId,fileName,ordinal,unitType,unitRef,text}]` |

`openable` 与状态字段的取值见 [KD-03](../key-designs/KD-03-资料提取检索资格与访问事件.md) 与 [KD-02](../key-designs/KD-02-资料版本共享绑定与撤下.md)。

## 接口清单

| 编号 | 方法 与路径 | 调用者及权限 | 请求 | 成功响应 | 失败 | 并发与幂等 | 事务 | 测试 |
|---|---|---|---|---|---|---|---|---|
| M-01 | `POST /materials` | 获批教师、管理员 | `{name,versionNote,file:{fileName,mediaType,sizeBytes,checksumAlgorithm?,checksum?}}`，可选 UUID 形式的 `Idempotency-Key` | 201 `{materialId,versionId,upload:UploadTicket}` | 401、403、409 `UNSUPPORTED_FILE_TYPE`、503 `STORAGE_UNAVAILABLE` | 同请求键同负载复用原资料与版本，异负载返回 409；票据按 OSS-01 续签 | 插 `material` + `version(EDITING)` + `file(ISSUED)`；OSS-01 签发票据 | TC-09 |
| M-02 | `POST /materials/{materialId}/versions` | 当前维护人、管理员 | `{versionNote,file:{fileName,mediaType,sizeBytes,checksumAlgorithm?,checksum?}}` | 201 `MaterialVersionView` + 单张 `upload` 票据 | 401、403、409 `CANDIDATE_ALREADY_EXISTS`（已有 `EDITING` 候选时拒绝） | 业务键：同资料仅允许一个 `EDITING` 候选；资料已有联合占用的在审候选时独立送审返回 409 `CANDIDATE_RESERVED_BY_JOINT_REVIEW` | 插版本与文件 | TC-09、TC-29 |
| M-03 | `POST /material-versions/{versionId}/files` | 当前维护人、管理员 | `{fileName,mediaType,sizeBytes,checksumAlgorithm?,checksum?,replaceFileId?}` | 201 `UploadTicket` | 401、403、404、409 `VERSION_FROZEN`／`FILE_ALREADY_EXISTS`／`FILE_BINDING_CHANGED`／`UNSUPPORTED_FILE_TYPE` | 仅 `EDITING`。替换时须指定当前活动文件的 `replaceFileId`，锁内将旧行置 `REPLACED` 并登记清理。不得追加第二个文件；替换目标已变化返回 `FILE_BINDING_CHANGED` | 旧行退出活动状态、新活动行和清理意图同事务写入 | TC-09、TC-16 |
| M-04 | `POST /material-files/{fileId}/confirm` | 当前维护人、管理员 | `{uploadId}` | 200 `{fileId,objectId,uploadState:"CONFIRMED",extractionState}` | 401、403、409 `UPLOAD_NOT_FOUND`／`UPLOAD_MISMATCH`／`VERSION_FROZEN`、503 `STORAGE_UNAVAILABLE` | 幂等：重复确认返回同一回执 | OSS-02 核验对象后同库事务写回执与绑定标记；提交后投递提取 | TC-09 |
| M-05 | 保留编号 | — | — | — | — | 资料编辑时可用 M-03 替换文件 | — | — |
| M-06 | `POST /material-versions/{versionId}/submit` | 当前维护人、管理员 | `{feedbackId?}`，可省略请求体 | 200 `MaterialVersionView` | 401、403、409（含 `FEEDBACK_BINDING_CONFLICT`）、422 `FEEDBACK_MATERIAL_NOT_ASSOCIATED` | 同版本同绑定重放返回 200，增删或改绑返回 409 | 冻结原件并送审；有反馈时同事务写关联 | TC-10、TC-11、TC-20、TC-21 |
| M-07 | `POST /material-versions/{versionId}/withdraw` | 当前维护人、管理员 | `{reason?}` | 200 `MaterialVersionView` | 401、403、409 `REVIEW_ALREADY_DECIDED` | 幂等 | 置 `WITHDRAWN`，记录时间与原因 | TC-10 |
| M-08 | `POST /material-reviews/{versionId}/decision` | 仅管理员 | `{decision:"APPROVE"/"REJECT",reason?,visibleReasonSummary?}` | 200 `MaterialManagementView` | 401、403、404、409 `EXTRACTION_NOT_READY`／`REVIEW_ALREADY_DECIDED`；驳回缺理由 400 | 幂等键 `(versionId,decision)`；通过要求 `READY` 且指纹一致，驳回不要求 `READY` | 通过时同事务推进 `sourceRevision` 并登记索引意图（见 KD-02） | TC-10、TC-11、TC-18、TC-19 |
| M-09 | `POST /materials/{materialId}/takedown-requests` | 当前维护人、管理员 | `{reason}` | 201 `{request:TakedownRequestView,impact:TakedownImpact}` | 401、403、404、409 `TAKEDOWN_REQUEST_EXISTS`／`MATERIAL_NOT_AVAILABLE` | 业务键：同资料 `OPEN` 唯一；创建时写 `targetVersionId` | 插申请；影响为只读计算 | TC-12 |
| M-10 | `GET /materials/{materialId}/takedown-requests/{requestId}/impact` | 当前维护人、管理员 | 无 | 200 `TakedownImpact` | 401、403、404 | 只读；不写、不审计（BR-39） | 无 | TC-12 |
| M-11 | `POST /takedown-requests/{requestId}/confirmation` | 提交申请的维护人、管理员 | `{fingerprint}` | 200 `TakedownRequestView` | 401、403、409 `IMPACT_CHANGED`／`TAKEDOWN_TARGET_CHANGED` | 同指纹重复确认返回 200；版本变化时先重绑目标版本 | 锁资料与申请；写影响快照、确认版本与时间；重绑时留痕 | TC-12、TC-13 |
| M-12 | `POST /takedown-requests/{requestId}/decisions` | 仅管理员 | `{decision:"APPROVE"/"REJECT",reason?,fingerprint}` | 200 `TakedownRequestView` + `affectedCourses[]` | 401、403、404、409 `IMPACT_CHANGED`／`IMPACT_NOT_CONFIRMED`／`TAKEDOWN_TARGET_CHANGED`／`TAKEDOWN_REQUEST_CLOSED` | 幂等键 `(requestId,decision)`；批准前锁内复核目标版本、确认版本与指纹 | 事务：锁资料 → 锁目标版本 → 重算并锁课程（升序）→ 版本 `OFF_SHELF` → 自动撤回候选 → 关闭申请 → 同事务推进 `sourceRevision` 并登记撤下索引意图及 OSS 清理意图 | TC-12、TC-13、TC-16、TC-18 |
| M-13 | `POST /takedown-requests/{requestId}/withdraw` | 申请人本人、管理员 | 无 | 200 `TakedownRequestView` | 401、403、409 `TAKEDOWN_REQUEST_CLOSED` | 幂等 | 关闭申请并自动解除限制开关 | TC-12 |
| M-14 | `PUT /materials/{materialId}/restriction` | 仅管理员 | `{restrictNewBinding:boolean}` | 200 `{materialId,restrictNewBinding}` | 401、403、404 | 幂等设置 | 更新开关 + 审计 | TC-05 |
| M-15 | `PUT /materials/{materialId}/maintainer` | 仅管理员 | `{accountId,reason}` | 200 `{materialId,maintainer}` | 401、403、404、409 `MAINTAINER_INELIGIBLE`、503 | 同一有效维护人重复设置无需新交接 | 维护人、审计与待处理交接同事务写入；交接写入失败回滚 | TC-08、TC-415 |
| M-16 | `GET /materials/{materialId}/open` | 具有学生能力的登录账号（学生／教师／管理员） | `versionId?`、`fileId?`、`unitRef?`、`source?`、`courseId?`、`sectionId?`、`visitId?`，详见下文 | 302 `Location` 为 OSS 短签，`Cache-Control: private, no-store` | 401、400 `INVALID_SOURCE`、403 `MATERIAL_OFF_SHELF`／`MATERIAL_VERSION_SUPERSEDED`、404、409、503 `STORAGE_UNAVAILABLE` | 同账号同 `visitId` 同目标只记一次；异目标 409 | 签发后持久化去重访问事实，再返回 302；不等待 OSS 回执 | TC-02、TC-14、TC-15 |
| M-17 | `GET /materials/{materialId}/management` | 当前维护人、管理员 | 无 | 200 `MaterialManagementView` | 401、403、404 | 只读 | 无 | TC-09 |
| M-18 | `GET /materials/{materialId}/extraction` | 当前维护人、管理员 | `versionId` | 200 `ExtractionView` | 401、403、404 | 只读；返回提取状态和文本来源块，含版本、文件和文件内定位；派生图关系由内部来源端口读取 | 无 | TC-11、TC-15 |
| M-19 | `POST /material-versions/{versionId}/extraction/retry` | 当前维护人、管理员 | `{fileId?}` | 202 `ExtractionView` | 401、403、404、409 `VERSION_FROZEN`／`EXTRACTION_NOT_RETRYABLE` | 业务键 `(versionId,fileId,fileSetFingerprint)`；`READY` 后返回 200 现状，不重复执行 | 锁版本；校验状态与冻结集合；推进 `attempt`、置 `WAITING` 并同事务登记新任务；不改文件行 | TC-11 |

## 关键接口详述

### 工作台、发布重试和引用

| 方法与路径 | 权限及入参 | 响应及边界 |
|---|---|---|
| `GET /materials/management` | 获批教师、管理员；可传 `keyword,status,page,size` | 200 `{items,total,page,size}`，按当前维护权限筛选。条目含 `materialId,name,versionId,versionStatus,activeVersionId,activeVersionNo,updatedAt` |
| `GET /admin/material-reviews` | 管理员；可传 `keyword,status,page,size` | 200 同工作台结构，候选版本与当前可用版本分列呈现 |
| `GET /courses/{courseId}/draft/material-options` | 获批教师或管理员且具该课草稿编辑权限；必传 `contentId,draftRevision`，可传 `keyword,page,size` | 200 `{items,total,page,size}`，只有可绑定的已确认逻辑文件，条目含 `materialId,logicalFileId,fileName,mediaType`。修订失效或课程/草稿归属错误时拒绝 |
| `GET /material-versions/{versionId}/preview` | 资料维护人或管理员，必传 `fileId`，核对目标版本与文件 | 302 原件短签，`private, no-store`；草稿和审核预览均不计资料访问 |
| `POST /admin/material-publications/{versionId}/retry` | 管理员，可传 `Idempotency-Key`，复核失败候选仍有效 | 202 `{candidateId,publicationEpoch,attempt}`，已替代或不具重试资格的候选拒绝，等待异步核验 |
| `GET /courses/{courseId}/sections/{sectionId}/references/{referenceId}/open` | 学生能力；必传 `contentId`，可传 `versionId,visitId`。核对当前课程内容、节引用、资料可用及指定版本 | 302 原件短签，`private, no-store`。下载卡签发带安全原文件名的 attachment，图片和 PDF 走普通读取；过期版本拒绝。成功后同一访问键只记一次 |
| `GET /courses/{courseId}/draft/sections/{sectionId}/references/{referenceId}/preview` | 登录，必传 `contentId,draftRevision`；复核课程编辑权、草稿版本、引用和原件可展示性；管理员或当前资料维护人可预览可绑定版本，其他具有课程编辑权的教师仅可预览仍有公开绑定的当前可用版 | 302 原件短签，`private, no-store`；权限、文件状态或草稿冲突直接拒绝，不产生访问事实 |

审核决定的 `visibleReasonSummary` 用于反馈关联修订结果中的可见说明，由反馈端口按结果投影。资料的内部审核理由和原始证据不扩大到反馈读者。

### 批量上传

同一次选择多个文件时，客户端逐文件调用 M-01 创建独立资料，再按各自票据直传并调用 M-04 确认。M-01 按公共幂等契约接收独立 `Idempotency-Key`。同键同负载返回原资料与版本并按 OSS-01 处理票据续签，同键异负载返回 `IDEMPOTENCY_CONFLICT`。每个文件独立分配 `materialId`、`versionId`、`fileId` 与请求键，展示各自上传结果。文件描述校验失败不创建资料；创建事务失败不记录成功回执。上传或确认在创建后失败时，资料仍为独立草稿，可继续原请求。失败项按自己的请求键、资料与票据重试，已成功项不重复创建。票据续签只适用于仍有效且未确认的绑定；已确认的项重新读取原版本状态。送审、审核和生效仍按每份资料各自处理。建课入口使用同样的逐项流程，每份资料独立创建课程绑定；课程审核仍按 BR-15、BR-22 校验依赖资料。

### M-04 确认上传

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-02；BR-19、BR-59；对象层语义见 [OSS 对象存储接口](OSS对象存储.md) OSS-02 |
| 方法与路径 | `POST /api/v1/material-files/{fileId}/confirm` |
| 调用者及权限 | 当前维护人或管理员；文件须属于其可维护的 `EDITING` 版本；票据不得跨用户或跨版本使用 |
| 请求 | `uploadId`；只提交票据标识，对象大小与摘要由服务端核验，客户端描述不作为完整性证据 |
| 成功响应 | 200 `{fileId,objectId,uploadState:"CONFIRMED",extractionState:"WAITING"}`；`objectId` 来自 OSS-02 回执，是本模块此后唯一的对象引用 |
| 失败响应 | 403；404；409 `UPLOAD_NOT_FOUND`（对象不存在）、`UPLOAD_MISMATCH`（大小或摘要不符）、`VERSION_FROZEN`；503 `STORAGE_UNAVAILABLE`（可重试） |
| 前置与后置 | 前置：版本 `EDITING`、票据由本人申请且未过期；后置：同一数据库事务写回执并标记对象已绑定，文件可参与送审；提交后投递提取 |
| 并发与幂等 | 重复确认返回同一回执（OSS-02 唯一回执）；不同票据不可复用同一文件行 |
| 事务 | OSS-02 调用在事务外；回执写入、文件状态与绑定标记在同一事务 |
| 隐私 | 响应不含对象键与签名；`putUrl` 与 `requiredHeaders` 只在上传票据中返回，签名从日志剔除 |
| 测试关联 | TC-09 |

### M-06 送审资料版本

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-02；BR-26、BR-57、BR-59、BR-60；UC-05A 步骤3、UC-05B |
| 方法与路径 | `POST /api/v1/material-versions/{versionId}/submit` |
| 调用者及权限 | 当前维护人或管理员；教师只能送审本人维护的资料（BR-53） |
| 请求 | 可选 JSON 字段 `feedbackId`；省略字段或请求体为普通送审；`Idempotency-Key` 可选 |
| 成功响应 | 200 `MaterialVersionView`（首次送审后为 `PENDING_REVIEW`，含 `fileSetFingerprint`；同绑定重放返回该版本当前视图） |
| 失败响应 | 403 `MATERIAL_NOT_MAINTAINED`；409 `FEEDBACK_BINDING_CONFLICT`（重放增删或换绑）、`VERSION_FROZEN`（其他不可送审状态）、`CANDIDATE_ALREADY_SUBMITTED`（同资料已有另一在审候选）、`FILE_NOT_CONFIRMED`（附未确认文件）、`NO_FILE`；422 `FEEDBACK_MATERIAL_NOT_ASSOCIATED`（首次送审时反馈不存在或不关联候选所属资料） |
| 前置与后置 | 前置：版本 `EDITING`、唯一活动文件已 `CONFIRMED`、同资料无 `PENDING_REVIEW`；后置：文件与 `object_id` 的绑定冻结并记录 `fileSetFingerprint`；已有提取指纹不一致时置 `WAITING`、清空旧块并重建；旧可用版继续服务；提取可按同一绑定继续完成或重试 |
| 并发与幂等 | 锁资料再锁版本，校验当前维护权限。候选版本已成功送审时，先比对原绑定（含空绑定）：相同返回 200，新增、移除或更换绑定返回 409，均不再写入。首次送审用候选版本确定 `materialId`，有 `feedbackId` 时调用反馈模块内部只读校验；失败返回 422 |
| 事务 | 单事务置状态、时间与指纹，并在提供 `feedbackId` 时保存 `(feedbackId, materialId, candidateVersionId)`；任一步失败一起回滚。普通送审无关联行 |
| 隐私 | 响应不含其他维护人信息 |
| 测试关联 | TC-10、TC-11、TC-20、TC-21；[TC-414](../../test-cases/反馈与学习统计.md#tc-414) |

**供 FB-03 调用的资料侧内部只读接口。** 按 `(feedbackId, materialId)` 先选最近一次成功关联送审的候选，再读取该候选的审核结果。无候选或最新候选无学生可见摘要时返回无回执，其他候选不参与选择。资料侧只提供 `candidateVersion`、`auditOutcome`、`visibleReasonSummary`；当前可用版按资料另查。提交者身份校验及 `materialRevisions` 数组沿用[公共契约](../03-公共契约交付清单.md#material-feedback-revision)。

### M-08 资料审核决定

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-02；BR-26、BR-57、BR-59—61；UC-07A、UC-07B 步骤1 |
| 方法与路径 | `POST /api/v1/material-reviews/{versionId}/decision` |
| 调用者及权限 | 仅管理员；可审核本人提交，须审计（BR-05） |
| 请求 | `decision` ∈ `APPROVE`／`REJECT`；`REJECT` 时内部 `reason` 必填；有关联反馈的候选可另填可选的 `visibleReasonSummary`，供反馈提交者查看 |
| 成功响应 | 200 `MaterialManagementView`；通过时 `currentAvailableVersionId` 为新版本，原版本 `SUPERSEDED` |
| 失败响应 | 403 `REVIEW_FORBIDDEN`；404；409 `REVIEW_ALREADY_DECIDED`、`EXTRACTION_NOT_READY`（附未就绪 `fileId`，D-06）、`VERSION_NOT_PENDING`、`CANDIDATE_RESERVED_BY_JOINT_REVIEW`（候选被课程联合审核占用） |
| 前置与后置 | 前置：版本 `PENDING_REVIEW`；通过还需唯一文件 `extraction_state='READY'` 且提取结果指纹等于送审冻结绑定；驳回只要求 `PENDING_REVIEW` 与理由。后置：通过→版本 `APPROVED_PENDING_PUBLICATION`、写审核记录与审计，当前可用版继续服务；驳回→`REJECTED`、原可用版不变 |
| 并发与幂等 | 锁资料与版本行；幂等键 `(versionId,decision)`；重复同结果 200 |
| 事务 | 单个 PostgreSQL 事务完成状态迁移与记录；批准时登记待发布任务及预期/目标源修订，登记失败一并回滚。PG 快照和 ES 投影核验后，另一个 PostgreSQL 事务同时切换版本状态、活动源修订和索引指针。构建失败或重试期间旧版保持可用。驳回不推进修订 |
| 隐私 | 审核原文与审计仅内部可查；学生仅经 FB-03 读取单独保存的可见摘要 |
| 测试关联 | TC-10、TC-11、TC-18、TC-19 |

**Q-05 联合审核公开契约（组长已确认）：** 课程模块通过 `MaterialPorts` 调用资料模块完成联合冻结、批准、驳回、撤回与核验后的统一激活。联合冻结占用资料版本并在独立资料入口（提交、撤回、决定）冲突时返回 409 `CANDIDATE_RESERVED_BY_JOINT_REVIEW`；联合批准与独立批准同样要求提取 `READY` 且指纹一致，但版本保持 `APPROVED_PENDING_PUBLICATION` 等待课程协调事务在双方最新回执均核验后统一切换。联合审核期间失败的候选仍可通过既有发布重试入口登记新尝试。管理端独立资料审核面板与课程联合审核详情都复用 `GET /material-versions/{versionId}/preview?fileId={fileId}` 托管预览待审或冻结原件；联合详情只使用提交时冻结的 `materialVersionId` 与 `materialFileId`。共享资料更新不随课程联合审核，须先按独立流程核验生效。部分失败、撤回、重放和共享判定语义见 [Q-05](../../decisions/questions/Q-05-课程与资料联合审核.md) 的确认规则。

### M-09 撤下申请与影响检查

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-02；BR-27、BR-31—33、BR-36、BR-39；UC-05C、UC-07B 步骤2 |
| 方法与路径 | `POST /api/v1/materials/{materialId}/takedown-requests`；只读影响检查为 `GET .../impact` |
| 调用者及权限 | 当前维护人或管理员发起；申请须经管理员审核 |
| 请求 | `{reason}`（≤1000 字） |
| 成功响应 | 201 `{request,impact}`，`request.targetVersionId` 为申请针对的当前可用版；`impact.publishedCourses` 列出受影响已上线课程及其绑定，`impact.draftOnlyCourses` 列出仅草稿绑定及草稿版本；`fingerprint` 供后续确认与批准复核 |
| 失败响应 | 401、403、404；409 `MATERIAL_NOT_AVAILABLE`（无当前可用版）、`TAKEDOWN_REQUEST_EXISTS` |
| 前置与后置 | 前置：资料存在当前可用版；后置：新增 `OPEN` 申请并记录 `targetVersionId`；影响计算只读，不修改课程或资料，不产生审计（BR-39） |
| 并发与幂等 | `OPEN` 申请唯一；影响由查询实时计算，读取不加锁 |
| 事务 | 申请插入单事务；影响查询独立只读 |
| 隐私 | 影响清单向教师显示其可维护课程；不可维护课程仅显示数量与名称，不显示草稿内容 |
| 测试关联 | TC-12 |

### M-11 影响二次确认

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-02；BR-27、BR-31、BR-37；UC-07B 步骤3—4 |
| 方法与路径 | `POST /api/v1/takedown-requests/{requestId}/confirmation` |
| 调用者及权限 | 提交申请的当前维护人或管理员 |
| 请求 | `fingerprint`：调用方按当前影响清单取得的指纹 |
| 成功响应 | 200 `TakedownRequestView`，含 `targetVersionId`、`impactConfirmedVersionId` 与 `impactConfirmedAt` |
| 失败响应 | 401、403、404；409 `IMPACT_CHANGED`（影响已变）、`TAKEDOWN_TARGET_CHANGED`（当前可用版已变，响应附新目标版本与新影响） |
| 前置与后置 | 前置：申请 `OPEN`；后置：确认绑定 `targetVersionId`，写影响快照、指纹、确认版本与时间 |
| 并发与幂等 | 锁 `material` 与申请行；同一指纹重复确认返回 200；目标版本变化时先在锁内重绑并留痕，再要求按新影响确认 |
| 事务 | 单事务：锁资料与申请 → 重算影响 → 必要时更新目标版本 → 写确认快照 |
| 隐私 | 影响清单不含学生数据与草稿正文 |
| 测试关联 | TC-12、TC-13 |

### M-12 撤下审核决定

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-02；BR-27、BR-31、BR-37、BR-41、BR-55；UC-07B 步骤3—6 |
| 方法与路径 | `POST /api/v1/takedown-requests/{requestId}/decisions` |
| 调用者及权限 | 仅管理员 |
| 请求 | `decision` ∈ `APPROVE`／`REJECT`；`fingerprint` 为审核者确认的影响指纹；`reason` 驳回必填 |
| 成功响应 | 200 `TakedownRequestView` + `affectedCourses[]`（批准时列出随之下线的课程）；含 `decidedVersionId` 与 `autoWithdrawnVersionId` |
| 失败响应 | 403；404；409 `IMPACT_NOT_CONFIRMED`（未做二次确认）、`IMPACT_CHANGED`（复核指纹不同，返回新影响）、`TAKEDOWN_TARGET_CHANGED`（目标版本已变化，须重新确认）、`TAKEDOWN_REQUEST_CLOSED`；503 |
| 前置与后置 | 前置：申请 `OPEN`、已确认影响、`impactConfirmedVersionId = targetVersionId = 当前可用版`、复核指纹一致；后置：批准→目标版本 `OFF_SHELF`、受影响已上线课程级联下线、在审或已通过待发布候选自动撤回并记录原因，不单独通知资料维护人、申请关闭、自动解除限制、写决定与实际撤下版本、对象清理意图已登记；驳回→申请关闭、自动解除限制、资料保持可用 |
| 并发与幂等 | 锁资料行与申请；幂等键 `(requestId,decision)`；批准前在同一事务内重算目标版本、确认版本与指纹，并重新锁定受影响课程 |
| 事务 | 跨模块单事务：锁 `material` → 锁目标版本 → 锁内重算并锁受影响 `course`（按 `course_id` 升序）→ 版本 `OFF_SHELF` → 自动撤回候选 → 关闭申请 → 写留痕 → 同事务推进 `sourceRevision` 并登记撤下索引意图及 OSS 清理意图；任一登记失败则回滚。资料在提交时即失去检索资格，两类物理清理在提交后各自异步执行；驳回不推进修订 |
| 隐私 | 影响清单含课程名称与绑定位置，不含学生数据 |
| 测试关联 | TC-12、TC-13、TC-16、TC-18 |

### M-16 打开资料

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-03；BR-21、BR-28、BR-45、BR-47、BR-52、BR-64；DEC-107 |
| 方法与路径 | `GET /api/v1/materials/{materialId}/open` |
| 调用者及权限 | 学生、待批教师、教师或管理员，先校验 Session 和学生能力，再按 BR-52 校验资料 |
| 请求 | `versionId?`（缺省为当前可用版）；`fileId?`（缺省按该版本解析唯一文件，显式传入须与版本一致）；`unitRef?`（客户端定位，不参与文件选择）；`source?` ∈ `COURSE_PAGE`／`SECTION_PAGE`／`REFERENCE`／`DIRECT_LINK`；`courseId`／`sectionId` 只作来源提示，由服务端核对；`visitId?` 为单次打开编号。同次重试复用，缺省由服务端为本请求生成 |
| 成功响应 | 302，`Location` 为 OSS-05 签发的原件短链，`Cache-Control: private, no-store`。浏览器直接跟随，不解析 JSON 或调用 M-20 |
| 失败响应 | 401 未登录或会话失效；400 `INVALID_SOURCE`（未知枚举）；`fileId` 与版本不匹配时返回 404；403 `MATERIAL_OFF_SHELF`／`MATERIAL_VERSION_SUPERSEDED`；404 `MATERIAL_NOT_FOUND`／`MATERIAL_NOT_PUBLIC`；409 同账号同 visitId 但目标不一致；503 `STORAGE_UNAVAILABLE` |
| 前置与后置 | 前置：当前版存在至少一个已开放课程的当前上线绑定，且判定通过（见 KD-03），`fileId` 属于 `versionId` 且已 `CONFIRMED`；后置：成功签发并登记计数事实后返回 302；后续 OSS 加载失败不撤销。服务端核验来源，无法核实则按 `DIRECT_LINK` 只记资料访问。未登录、拒绝、签发失败、HEAD、管理预览及预取均无事件 |
| 并发与幂等 | 同账号同 visitId 同目标只记一次；每次重放重新鉴权，允许重新签发短链。同键异目标 409；本入口不计父课程或节 |
| 事务 | 本入口在发出成功跳转前持久化去重的资料访问记录；汇总可异步，不等待 OSS 正文响应或报表更新 |
| 隐私 | 响应不返回维护人、审核信息；日志不记录正文内容；被拒绝时不透露候选版本是否存在 |
| 测试关联 | TC-02、TC-14、TC-15 |

正式节引用打开入口复用上述校验、签发和访问事实，并额外要求 `contentId`；引用提供页面展示的 `materialVersionId` 时以可选 `versionId` 锁定该版本。锁定版本已被替换返回 403 `MATERIAL_VERSION_SUPERSEDED` 且不签发或登记另一版本；省略时旧调用方沿用当前可用版解析。草稿预览不适用该参数且不记访问。

M-18 返回一次提取结果，`READY` 时按 `ordinal` 升序列出当前匹配文件指纹的文本块。无结果或已就绪结果的指纹失效时返回 `WAITING`；尚未就绪或失败时块为空。通过 `attempt` 和 `fileSetFingerprint` 识别结果代次。

图像关联、告警和授权对象绑定通过 [KD-03 内部来源端口](../key-designs/KD-03-资料提取检索资格与访问事件.md#文件来源定位与图文对接输入)交给问答等内部调用者。问答引用走[会话引用入口](问答与历史.md)，普通资料打开仅签发授权原件。

已发布派生图缺损在内部读端返回缺失结果。[KD-03](../key-designs/KD-03-资料提取检索资格与访问事件.md#已发布派生图缺失后的修复)保留自动修复设计。M-19 对有效 READY 返回现状。

### M-19 重试资料提取

| 项目 | 内容 |
|---|---|
| 需求与决策依据 | FR-02；BR-19、BR-30、BR-57、BR-60；KD-03 提取冻结 |
| 方法与路径 | `POST /api/v1/material-versions/{versionId}/extraction/retry` |
| 调用者及权限 | 当前维护人或管理员；版本须为 `EDITING` 或 `PENDING_REVIEW` |
| 请求 | `fileId?`；传入时校验是否等于本版唯一已确认文件；省略时解析为同一个 `fileId`。始终重试该文件的提取，READY 时核对冻结绑定及提取代次 |
| 成功响应 | 202 `ExtractionView`（`status="WAITING"`）；仅可重试状态下已 `READY` 时 200 返回现状 |
| 失败响应 | 401、403、404（版本或指定文件不在版本中）；409 `VERSION_FROZEN`（已生效、已驳回、已撤回等版本状态优先拒绝）；409 `EXTRACTION_NOT_RETRYABLE`（当前代次正在运行） |
| 前置与后置 | 前置：唯一文件已确认；`EDITING` 按当前绑定，`PENDING_REVIEW` 按送审冻结绑定校验；后置：推进 `attempt`、使旧任务的图文写入令牌失效、将提取置 `WAITING` 并在同一事务登记新任务；提交后投递，不修改文件行、对象绑定或版本状态 |
| 并发与幂等 | 业务键 `(versionId,fileId,fileSetFingerprint,attempt)`；重复请求返回当前状态，不重复投递 |
| 事务 | 锁版本；同事务更新提取状态与代次并登记任务；提交后投递 |
| 隐私 | 响应不含文件正文 |
| 测试关联 | TC-11、TC-19、TC-27 |

### M-20 资料读取回执（已取消）

M-16、正式节引用和 QA-08 均在短链签发成功且提交 MATERIAL 访问事实后返回 302。三个正式打开入口均不调用 M-20，OpenAPI 和客户端不生成该回执接口。

## 错误码

| 业务码 | HTTP | 含义 |
|---|---|---|
| `MATERIAL_NOT_MAINTAINED` | 403 | 非当前维护人且非管理员 |
| `REVIEW_FORBIDDEN` | 403 | 非管理员尝试审核 |
| `MATERIAL_NOT_OPENABLE` | 403 | 通用拒绝打开（历史引用保留来源信息） |
| `MATERIAL_OFF_SHELF` | 403 | 资料已撤下 |
| `MATERIAL_VERSION_SUPERSEDED` | 403 | 版本已被替代 |
| `MATERIAL_NOT_FOUND` | 404 | 资料或版本不存在 |
| `MATERIAL_NOT_PUBLIC` | 404 | 非公开状态（候选、驳回、撤回） |
| `UNSUPPORTED_FILE_TYPE` | 409 | 文件类型不在必做清单 |
| `NO_FILE` | 409 | 版本无文件 |
| `FEEDBACK_MATERIAL_NOT_ASSOCIATED` | 422 | 首次关联送审时反馈不存在或与候选所属资料不匹配 |
| `FEEDBACK_BINDING_CONFLICT` | 409 | 重放试图新增、删除或更换既有送审绑定 |
| `FILE_NOT_CONFIRMED` | 409 | 存在未确认文件 |
| `VERSION_FROZEN` | 409 | 版本已冻结（在审或已生效） |
| `CANDIDATE_ALREADY_SUBMITTED` | 409 | 同资料已有在审候选 |
| `CANDIDATE_ALREADY_EXISTS` | 409 | 同资料已有可编辑候选 |
| `VERSION_NOT_PENDING` | 409 | 版本不在待审状态 |
| `REVIEW_ALREADY_DECIDED` | 409 | 已作出审核结论 |
| `EXTRACTION_NOT_READY` | 409 | 提取未完成，不能通过 |
| `UPLOAD_CONFIRM_FAILED` | 409 | 上传确认失败 |
| `TAKEDOWN_REQUEST_EXISTS` | 409 | 已有待批撤下申请 |
| `TAKEDOWN_REQUEST_CLOSED` | 409 | 撤下申请已结束 |
| `IMPACT_NOT_CONFIRMED` | 409 | 未完成影响二次确认 |
| `IMPACT_CHANGED` | 409 | 影响范围变化，需重新确认 |
| `TAKEDOWN_TARGET_CHANGED` | 409 | 撤下目标版本已变化，需按新版本重新确认 |
| `FILE_ALREADY_EXISTS` | 409 | 候选版已有活动文件且未指定替换 |
| `FILE_BINDING_CHANGED` | 409 | M-03 的替换目标已不是当前活动文件 |
| `EXTRACTION_NOT_RETRYABLE` | 409 | 当前提取代次正在运行，不能重试；已 `READY` 返回 200 现状 |
| `MATERIAL_NOT_AVAILABLE` | 409 | 资料无当前可用版 |
| `BINDING_RESTRICTED` | 409 | 资料处于关联限制状态 |
| `MAINTAINER_INELIGIBLE` | 409 | 目标用户不具备教师资格 |
| `UPLOAD_NOT_FOUND` | 409 | 票据对应对象不存在 |
| `UPLOAD_MISMATCH` | 409 | 对象大小或摘要与票据规格不符 |
| `STORAGE_UNAVAILABLE` | 503 | 对象层暂不可用，可重试 |

## 确认

| 项目 | 内容 |
|---|---|
| 决定人 | 张新悦（资料业务语义、版本与绑定、撤下与限制、提取与访问事件）；对象层字段与错误语义由袁尚峰负责 |
| 使用方 | 问答包（检索、引用、打开）、课程包（绑定与级联下线）、反馈包（维护人）、统计包（访问事件） |
| 实现验证 | 验证 M-12 事务回滚、索引与 OSS 清理异步重试、OSS Range 直读，以及 Q-01 的实际格式解析和环境配置 |
