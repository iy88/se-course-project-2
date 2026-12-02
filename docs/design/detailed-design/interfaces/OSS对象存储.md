# OSS 对象存储接口

D0 草案 0.2.0。袁尚峰负责对象层，以 ADR-01 的阿里云 OSS Java SDK V2 接入。资料模块拥有上传资格、资料版本与对象绑定、审核、读取资格和保留决定。对象层拥有私有 Bucket、不可变对象键、上传回执及清理执行。对象键由服务端按环境前缀及随机对象 ID 生成，资料版本仅存 `objectId`。示例回执为 `{objectId:"o1", sizeBytes:42000, mediaType:"application/pdf", checksum:"...", confirmedAt:"2026-12-02T16:30:00+08:00"}`。

| 编号 | 调用 | 约定 |
|---|---|---|
| OSS-01 | `prepareUpload(actor, draftVersionId, requestId, fileSpec)` | 资料模块授权并验证文件类型和大小后调用，返回 `uploadId, putUrl, requiredHeaders, expiresAt`。PUT 签名绑定随机键、声明类型和摘要头，要求禁止覆盖。写入票据绑定提交者和草稿版本。同请求原样续签未确认票据，变更规格返回冲突 |
| OSS-02 | `confirmUpload(actor, draftVersionId, uploadId)` | 验证调用者和票据，经 SDK 核验固定键实际存在、大小和内容摘要等规格。持久化唯一回执，重复确认返回该回执。资料模块通过同库事务完成草稿绑定与标记对象已绑定，绑定失败可重试 |
| OSS-03 | `openObject(objectId, validatedAccessContext)` | 仅接受资料模块在本请求中完成授权后传入的内部上下文，按不可变键代理读取私有对象。普通引用走 QA-08，公开打开走资料模块的公开入口。当前资格每次重新判断，已在传输的响应允许结束 |
| OSS-04 | `requestCleanup(objectId, requestId, reason)` | 资料模块确认全部适用绑定和保留条件后提交清理意图。事务将对象标为不可重新绑定，再异步删除；不存在视为清理成功，失败退避重试并可人工重放 |

上传流程为 `ISSUED → CONFIRMED → BOUND → CLEANUP_PENDING → DELETED`，到期未绑定对象可进入清理；排程确保签名失效且在途上传已结束后再删除，迟到对象由孤儿对账发现并清理。补发签名与转清理互斥。资料绑定与清理检查对同一对象串行。清理失败保留待处理状态与可重试原因，避免由网络失败推断对象已消失。

## 后端签名、前端直传

1. 前端调用资料模块的应用 API，带 Session、CSRF 和文件规格。资料模块校验提交者与草稿，OSS 模块用服务端持有的凭据通过 Java SDK V2 签发短期、固定对象键的 HTTPS PUT URL，返回必须随请求发送的头。文件规格 `{sizeBytes, mediaType, checksumAlgorithm, checksum}` 随票据绑定。
2. 前端按原样使用 URL 和签名头，将文件字节直接 PUT 到私有 OSS，显示上传进度。文件数据流经浏览器与 OSS，应用后端签发授权和处理确认。OSS 请求使用独立客户端或明确的无凭据模式，应用 Session Cookie、CSRF 和 API 拦截器只用于应用 API。前端收到 OSS 成功后调用应用确认接口，仅提交票据标识，由服务端核验实际对象。
3. PUT 返回冲突或前端未收到结果时，先用票据确认；确认成功后继续绑定。确认用实际对象大小和校验结果，客户端描述和任意自定义元数据不能作为完整性证据。保存的摘要须由 OSS 在上传时校验，或由后端受控读取计算。本方案要求私有 Bucket 从未开启版本控制，环境准入时核对配置。签名明确绑定 `x-oss-forbid-overwrite: true`，也可签 `Content-MD5` 供 OSS 校验传输完整性。开启或挂起版本控制会使禁止覆盖头失效，若环境要求版本控制，须先改用不可变的对象版本标识和对应读／删契约再部署。签名不可用时错误可重试，返回绑定成功后才进入资料后续流程。[OSS PutObject 约束](https://help.aliyun.com/en/oss/developer-reference/putobject)

CORS 仅接受应用来源和所需请求头，签名与凭据从日志中剔除。SDK 权限限定本环境对象前缀及所需操作。接口拒绝跨用户票据及错误版本绑定；无对象或规格不符返回可辨认的 `UPLOAD_NOT_FOUND` 或 `UPLOAD_MISMATCH`，依赖超时返回可重试的 `STORAGE_UNAVAILABLE`。确认响应丢失可重放，PUT 响应丢失宜先确认，再判断是否重传。后续 Flyway 管理上传票据、回执唯一键、对象状态和清理意图；旧版来源快照可独立于原文件继续展示。目标 Bucket 需要验证 V2 签名头、实际上传限额、禁止覆盖及摘要语义。见 [OSS 对象表设计](../key-designs/TASK-001-数据与表设计.md#oss-对象层)。
