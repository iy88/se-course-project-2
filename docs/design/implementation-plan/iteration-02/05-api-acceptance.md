# I02 接口验收清单

清单从[仓库 OpenAPI](../../../../backend/backend-app/src/main/resources/static/openapi.json)提取 I02 操作及与 PR 基准 `084380c` 相比新增或变更的操作。表中的 `session` 是登录会话，`entry` 是入口会话。两者只表示认证要求，管理员、教师资格、对象归属和来源可见性仍需单独核对。HTTP 状态列来自接口契约。

交接说明：维护事项和纠错反馈的处理人头像接口已移除，发布验收不再单独请求这两个接口。下表按当前 OpenAPI 核对了 86 项操作；Q-05 新增 `createCourseDraftMaterial` 并扩展课程审核详情的冻结资料预览。原 `GET /me/learning-records` 已按用户决定替换为最近课程与最近浏览两个只读接口。

## 验收记录要求

- 读取操作使用有权限和无权限身份分别发送。记录候选、身份、HTTP 状态和返回范围，包含缺失会话、对象不存在或不可见、非法参数和依赖失败等适用分支。
- 写入操作走真实候选 API，核对成功前后的持久化状态、重复请求及权限或校验失败时的副作用。上传、发布、撤下和统计的结果要关联实际 OSS、Embedding、ES 或消息依赖。
- 通知、维护、纠错和资格交接使用[隔离真实浏览器验收](../../../../scripts/acceptance/README.md)。其余接口逐项补写实测记录。清单中的契约状态码表示预期。

| 端点 | operationId | 认证 | 契约状态码 | 与 PR 基准的关系 |
| --- | --- | --- | --- | --- |
| `GET /admin/course-review-requests/{requestId}` | `getFrozenCourseReview` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /me/courses` | `listMyMaintainedCourses` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /admin/course-review-requests` | `listCourseReviewQueue` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /materials/management` | `listMyManagedMaterials` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /admin/material-reviews` | `listMaterialReviewQueue` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /courses/{courseId}/draft/material-options` | `listBindableDraftMaterials` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /material-versions/{versionId}/preview` | `previewManagedMaterial` | session | 302, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /courses/{courseId}/draft/sections/{sectionId}/references/{referenceId}/preview` | `previewDraftCourseReference` | session | 302, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /admin/course-publications/{contentId}/retry` | `retryCoursePublication` | session | 202, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /admin/material-publications/{versionId}/retry` | `retryMaterialPublication` | session | 202, 400, 401, 403, 404, 409, 503 | 定义变更 |
| `GET /notifications` | `listSiteNotifications` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /notifications/unread-count` | `countUnreadSiteNotifications` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /notifications/{notificationId}/read` | `markSiteNotificationRead` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /maintenance-items` | `listCourseMaintenance` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `GET /maintenance-items/{itemId}` | `getCourseMaintenance` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `POST /maintenance-items/{itemId}/actions` | `applyCourseMaintenance` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /maintenance-items/{itemId}/history` | `listCourseMaintenanceHistory` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `GET /courses/{courseId}/snapshots` | `listCourseSnapshots` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `GET /courses/{courseId}/snapshots/{snapshotId}` | `getCourseSnapshot` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `GET /courses/{courseId}/draft/taxonomy` | `getCourseDraftTaxonomy` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `PUT /courses/{courseId}/draft/taxonomy` | `saveCourseDraftTaxonomy` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /course-taxonomy` | `listCourseTaxonomy` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `PUT /admin/course-taxonomy/{directoryId}` | `manageCourseTaxonomy` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `PUT /courses/{courseId}/maintainers` | `changeCourseMaintainers` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /materials/{materialId}/extraction` | `getMaterialExtraction` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /material-versions/{versionId}/extraction/retry` | `retryMaterialExtraction` | session | 200, 202, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /feedbacks/{feedbackId}/disputes` | `disputeFeedback` | session | 200, 401, 403, 404, 409, 422, 503 | I02 基线 |
| `POST /feedbacks/{feedbackId}/conclusions` | `concludeFeedback` | session | 200, 401, 403, 404, 409, 422, 503 | I02 基线 |
| `POST /feedbacks/{feedbackId}/assignment` | `assignFeedback` | session | 200, 401, 403, 404, 409, 422, 503 | I02 基线 |
| `GET /feedback-inbox` | `listFeedbackInbox` | session | 200, 400, 401, 403, 503 | I02 基线 |
| `POST /feedbacks/{feedbackId}/acceptance` | `acceptFeedback` | session | 200, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /me/recent-courses` | `getRecentCourses` | session | 200, 401, 503 | 定义变更 |
| `GET /me/recent-browsing` | `getRecentBrowsing` | session | 200, 400, 401, 503 | 定义变更 |
| `GET /admin/statistics` | `getAdminStatistics` | session | 200, 400, 401, 403, 503 | I02 基线 |
| `GET /admin/statistics/objects` | `getAdminObjectStatistics` | session | 200, 400, 401, 403, 503 | I02 基线 |
| `GET /admin/statistics/feedback` | `getAdminFeedbackStatistics` | session | 200, 400, 401, 403, 503 | I02 基线 |
| `POST /courses/{courseId}/review-requests` | `submitCourseReview` | session | 201, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /courses/{courseId}/draft/materials` | `createCourseDraftMaterial` | session | 201, 400, 401, 403, 404, 409, 503 | Q-05 新增 |
| `POST /courses/{courseId}/offline-requests` | `submitCourseOffline` | session | 201, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /review-requests/{requestId}/decisions` | `decideCourseReview` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /review-requests/{requestId}/withdraw` | `withdrawCourseReview` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /materials` | `createMaterial` | session | 201, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /materials/{materialId}/versions` | `createMaterialVersion` | session | 201, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /material-versions/{versionId}/files` | `issueMaterialFile` | session | 201, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /material-versions/{versionId}/submit` | `submitMaterialVersion` | session | 200, 400, 401, 403, 404, 409, 422, 503 | I02 基线 |
| `POST /material-versions/{versionId}/withdraw` | `withdrawMaterialVersion` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /material-reviews/{versionId}/decision` | `decideMaterialReview` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /materials/{materialId}/management` | `getMaterialManagement` | session | 200, 401, 403, 404, 503 | I02 基线 |
| `PUT /materials/{materialId}/maintainer` | `changeMaterialMaintainer` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /materials/{materialId}/takedown-requests` | `requestMaterialTakedown` | session | 201, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /materials/{materialId}/takedown-requests/{requestId}/impact` | `getMaterialTakedownImpact` | session | 200, 401, 403, 404, 503 | I02 基线 |
| `POST /takedown-requests/{requestId}/confirmation` | `confirmMaterialTakedown` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /takedown-requests/{requestId}/decisions` | `decideMaterialTakedown` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /takedown-requests/{requestId}/withdraw` | `withdrawMaterialTakedown` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /sections/{sectionId}/visit-count` | `getSectionVisitCount` | session | 200, 401, 404, 503 | I02 基线 |
| `GET /materials/{materialId}/visit-count` | `getMaterialVisitCount` | session | 200, 401, 404, 503 | I02 基线 |
| `POST /material-files/{fileId}/confirm` | `confirmMaterialUpload` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `PUT /materials/{materialId}/restriction` | `setMaterialRestriction` | session | 200, 400, 401, 403, 404, 503 | I02 基线 |
| `GET /courses/{courseId}/draft` | `getCourseDraft` | session | 200, 401, 403, 404, 503 | I02 基线 |
| `PUT /courses/{courseId}/draft` | `saveCourseDraftMetadata` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /courses/{courseId}/draft/cover-uploads` | `issueCourseCoverUpload` | session | 201, 400, 401, 403, 404, 422, 503 | I02 基线 |
| `PUT /courses/{courseId}/draft/cover` | `saveCourseDraftCover` | session | 200, 400, 401, 403, 404, 409, 422, 503 | I02 基线 |
| `GET /courses/{courseId}/covers/{contentId}` | `openCourseCover` | session | 302, 401, 403, 404, 503 | I02 基线 |
| `GET /public/course-covers/{courseId}` | `openPublicCourseCover` | 公开 | 302, 404, 503 | I02 基线 |
| `PUT /courses/{courseId}/draft/structure` | `saveCourseDraftStructure` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `PUT /courses/{courseId}/draft/bindings` | `saveCourseDraftBindings` | session | 200, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /public/course-categories` | `listPublicCourseCategories` | 公开 | 200, 503 | 定义变更 |
| `GET /public/course-tags` | `listPublicCourseTags` | 公开 | 200, 400, 503 | I02 基线 |
| `GET /public/course-discovery` | `discoverCourses` | 公开 | 200, 400, 503 | 定义变更 |
| `GET /public/courses` | `searchPublicCourses` | 公开 | 200, 400, 429, 500, 503 | 定义变更 |
| `POST /courses` | `createCourse` | session | 201, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /courses` | `searchCourses` | session | 200, 400, 401, 429, 500, 503 | 定义变更 |
| `GET /courses/{courseId}` | `getCourse` | session | 200, 400, 401, 404, 503 | I02 基线 |
| `GET /courses/{courseId}/toc` | `getCourseToc` | session | 200, 401, 404, 503 | I02 基线 |
| `GET /courses/{courseId}/sections/{sectionId}` | `getCourseSection` | session | 200, 204, 400, 401, 404, 409, 503 | I02 基线 |
| `GET /courses/{courseId}/draft/sections/{sectionId}/body` | `getDraftSectionBody` | session | 200, 401, 403, 404, 503 | I02 基线 |
| `PUT /courses/{courseId}/draft/sections/{sectionId}/body` | `saveDraftSectionBody` | session | 200, 400, 401, 403, 404, 409, 422, 503 | I02 基线 |
| `GET /courses/{courseId}/sections/{sectionId}/references/{referenceId}/open` | `openSectionReference` | session | 302, 400, 401, 404, 409, 503 | I02 基线 |
| `GET /materials/{materialId}/open` | `openMaterial` | session | 302, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `POST /learning/visits` | `recordLearningVisit` | session | 204, 400, 401, 403, 404, 409, 503 | I02 基线 |
| `GET /courses/{courseId}/visit-count` | `getCourseVisitCount` | session | 200, 401, 404, 503 | I02 基线 |
| `GET /feedbacks` | `listOwnFeedback` | session | 200, 401, 422, 503 | I02 基线 |
| `POST /feedbacks` | `submitFeedback` | session | 201, 400, 401, 403, 404, 409, 422, 503 | I02 基线 |
| `GET /feedbacks/{feedbackId}` | `getFeedback` | session | 200, 401, 404, 503 | I02 基线 |
| `GET /admin/llm-calls/summary` | `summarizeModelCalls` | session | 200, 400, 401, 403, 503 | 定义变更 |
| `GET /admin/llm-calls` | `listModelCalls` | session | 200, 400, 401, 403, 503 | I02 基线 |
