# I02 工作台、预览、重试及通知接缝

OpenAPI 是本节线格式的唯一来源。这里补授权、对象关系及跨切片职责。没有新增业务流程或调整任务负责人。

| 接缝／负责人 | 接口入口 | 不能省略的约束 |
| --- | --- | --- |
| 01 教师工作台 | `GET /me/courses` | 获批教师／管理员的本人维护范围，不当作公开课程列表。分页沿用全局 limits；读取不计访问 |
| 01 审核台 | `GET /admin/course-review-requests`、`GET /admin/course-review-requests/{requestId}` | 仅管理员；详情读送审的冻结候选及其绑定、目录变化和上一正式快照，绝不能用后续编辑中的草稿替代。首发无上一快照；下线申请可无发布候选 |
| 02 资料工作台／审核台 | `GET /materials/management`、`GET /admin/material-reviews` | 工作台按当前维护授权过滤，审核台管理员可见。版本 ID 和资产 ID 不互换，待发布不算当前可用 |
| 02 供 01 选取 | `GET /courses/{courseId}/draft/material-options` | 先用 `CoursePorts.requireDraftAccess` 校验当前编辑权限及 contentId、draftRevision；再分页返回可绑定的已确认逻辑文件。不返回物理版本或短签；真正保存草稿绑定仍重新验证 |
| 02 草稿／原件预览 | `GET /material-versions/{versionId}/preview`、`GET /courses/{courseId}/draft/sections/{sectionId}/references/{referenceId}/preview` | 原件预览验证资料维护权限与精确 fileId；课程预览用 `CoursePorts.resolveDraftReference` 验当前引用与 revision，由 02 重新确认可打开原件后签发。两者均为短签 302、私有 no-store、零访问事实，不回退正式入口 |
| 01／02 人工发布重试 | `POST /admin/course-publications/{contentId}/retry`、`POST /admin/material-publications/{versionId}/retry` | 仅管理员；业务方复核候选仍是有效失败候选，之后调用 03 的 `requestRetry`。同键重放返回同一 attempt；新键不得并起活跃执行，候选变化或作废为 409。202 只表示受理，不能切指针，也不是 M-19 提取重试 |
| 共用通知 | `GET /notifications`、`GET /notifications/unread-count`、`POST /notifications/{notificationId}/read` | FB-08 映射 NT-01～03，按本人读取统一收件箱。列表以 `summary` 显示摘要，以 `readAt` 判断未读，通过 `subjectType,subjectId` 定位业务，指定课程移交通知额外返回原 `transferId`。业务详情重新鉴权。 |

## 联调样例

- 审核时在同一草稿再保存一版；审核详情仍返回送审冻结版本。切版前旧正式入口始终可用，不回读新草稿。
- 草稿另存后，旧 revision 的文件选择／引用预览返回 409；原件未确认或已不可用不签发；预览 302 的浏览器跟随不会写一条材料访问。
- 同一管理员点击重试两次但复用幂等键，两次的 attempt 和候选相同；管理员无权绕开锁内资料复核或在索引前切换上线。
- 通知已经读过后再提交已读，时间不变；由通知进入业务详情时，当前权限失效必须按业务接口拒绝，不因通知存在授权。
