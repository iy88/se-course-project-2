# TASK-001 数据与表设计

表名、字段、键、约束、读写事务和迁移验证属于详细设计。袁尚峰负责问答、索引同步、模型调用、提问活动与 OSS 对象层。用户、课程／节、资料／资料版本、反馈分派、统计聚合和 Flyway 编号使用对应工作包契约。后文用 UUID 表示本包主键，外包标识类型沿用所属模块确认结果。时间使用 `timestamptz`，事件和修订号用 `bigint`，正文用 `text`，可演进的结构化元数据用经应用校验的 `jsonb`。物理结构见文末迁移表和字段索引。PostgreSQL 用 pgvector `vector` 类型保存文档向量但不建 ANN 索引，Elasticsearch 保存可重建检索投影。资料引用与索引统一保存"资料版本＋文件＋文件内定位"，不保存浮动当前版。

## 问答、消息和 SSE

会话保存当前活动回答、历史修订、流序号和归档原因。首轮成功回答另建标题任务。问题版本按逻辑问题和父回答组织，回答版本指向问题版本。编辑与重新生成均保留原分支。问题附件按版本和顺序绑定，资料依据按回答和资料版本去重，展示引用使用独立 citation_id。反馈证据按 feedback_id 固定原始版本。生成受理冻结上下文顺序，模型阶段通过 task_id 与执行代次关联。

qa_stream_batch 用 generation_id、attempt_id 和 batch_no 防止重复提交同一批，另存执行代次和载荷摘要。qa_stream_event 用 session_id 与 seq 排列客户端可见的流。服务端调用追踪以 qa_llm_call.call_id 关联输入次序及各输入的对象次序。原文、输入、出站尝试和完成凭证独立保存，不能用流事件数量推断调用次数。

消息父链的跨表规则、根节点、关联一致性和合法状态转换由事务验证。问题父回答、附件、生成、上下文、流事件和反馈证据的外键约束会话及版本归属。反馈证据中的引用通过延迟守卫校验。新节点只指向已存在父节点，父链接提交后冻结。会话与活动指针循环外键用先插入空指针再更新的写入顺序。生成任务按会话、生成、回答/唯一原文、证据顺序加锁；消费者从消息读取目标引用，按统一顺序锁定重检。过期任务恢复把短暂未确认供应商发送结果记为不确定，避免再次自动派发。失败保留已提交正文与思考前缀；完整模型上下文、思考原文、调用内部字段及保留证据不进入普通 SSE/统计/未授权反馈投影。D1 历史依赖校验覆盖实际送入但未被正文引用的依据与原绑定附件。

调用记录以实际发送顺序登记有效文本消息与有序对象引用（D4）：每项引用为 domain + objectId（临时原件 `qa_attachment.object_id`、临时图像 `qa_attachment_image.object_id`、正式图像 `EvidenceImage.objectId()`）加来源版本/文件/定位/媒体元数据，禁止任何二进制附件、BLOB、Base64、data URI、SDK 序列化请求快照、对象键或 OSS 签名。原文件与提取内容不写入长期消息/调用记录；问题/回答原文与必要调用事实按历史保留规则保存。对象/附件到期或物理删除后引用仍保留可定位但不可还原字节、不延长 TTL、不产生读取权。D3 关闭 Rewrite 或本地回退未调用时不虚增调用；PLAN 输出独立绑定内部消息，不进入学生可见回答或下轮历史。D5 Embedding/Reranker 长期只留调用元数据，`result_payload` 向量/候选/得分在终态后继不再需要时清空，不删 I02 `search_vector_snapshot`、已发送依据、引用与反馈授权来源。

## 模型执行记录

`model_admission_bootstrap` 以 `admission_kind` 为主键，固定包含 `EMBEDDING`、`GENERATION`、`RERANK` 三类。仅首次启动可将 `initialized_at` 从空更新为数据库时间。应用在专用事务中持有该行锁完成 Redis 原子检查后提交。其他实例无法同时获得同一类的首次授权。初始化不产生调用、预算或用量记录。缺行按已使用处理，不通过 Seed、重启或恢复代次切换补发。

模型模块按 model_task.id 登记调用方、请求标识、载荷摘要、业务引用、操作、阶段及模型选择，连同截止时间、派发次数、执行代次和结果引用推进任务。model_task_item 保存有序输入引用、重试次数及子项结果。实际尝试以 model_attempt.call_id 唯一，task_id、item_id 与 answer_version_id 记录所属业务；retry_of_call_id 连接不同出站尝试。

出站状态、许可引用、授权时间、send_before、租约、发送和结束时间各自保存。outcome 表示尝试结果。计费按本次记录的价格版本和输入、输出、命中费率核对，缓存命中量是输入量的一部分。账号侧预留经 budget_reservation_id 关联，窗口与重置事实保存在账号模块。

7 日和 5 小时窗口、reset 与预算预留由 `account` 模块的 `account_llm_quota_state`、`account_llm_quota_window`、`account_llm_budget_reservation` 等表拥有，详见[账户后台与 LLM 额度管理](账户后台与LLM额度管理.md#数据和事务)。管理员和系统调用不建账号预留，但仍写 attempt 与系统聚合。教师发起的调用使用 `STUDENT_OR_TEACHER`，与学生一样消耗额度。业务受理时预检已结算余额，出站授权事务才登记在途占用。

model_completion_receipt 以 task_id 为主键，绑定生成、实际尝试、生产执行代次与最终批次。消费者据此核对生成结果；消息投递由公共 Outbox 承担。见[模型服务与异步任务](模型服务与异步任务.md)。

## Elasticsearch 检索投影与向量快照

search_index_attempt 以主体类型、主体、候选、发布代次与尝试号唯一标识一次构建，核对冻结输入、模型代次、维度、范围、文档计数和验证摘要。search_vector_snapshot 以主体、候选、发布代次、模型代次与切片键保存可重建输入。图文定位和投影内容随快照保存，资料派生图与提取块关系由资料模块维护。

search_active_scope 每个主体只指向一个活动范围。search_index_revision 维护检索修订，search_embedding_generation 管理向量代次，search_index_retry 按幂等键登记重试。退役范围及待清理状态分别按 index_scope 保存。清理失败后，仅许可对非活动范围发起[维护重投](公共工程骨架与迁移入口.md#维护工具与数据边界)。详见[检索投影与恢复](Elasticsearch检索投影与恢复.md)。

Elasticsearch 使用 attempt 隔离的确定性文档 ID、每 attempt manifest、条数和摘要记录检索投影；PG 向量快照及图文关系与该 attempt 一起暂存，校验同一冻结提取代和可用资格后发布。新 attempt 激活后，旧 Worker 的迟到 Bulk 只能修改旧 scope，不能覆盖线上 manifest 或切片。Bulk 部分失败、`refresh=wait_for` 超时未知、旧执行代次和 PG 激活失败均不得误发布；重放按 attempt 和文档 ID 幂等。缺图修复保留全库 Embedding 代，只分配目标资料的新 publication epoch。ES 回退旧快照或 PG 恢复旧时点时推进 `search_recovery_epoch`，不得沿用旧验证。问答只清理 ES 投影，OSS 对象由资料模块发起清理。实际图片输入记录版本、文件、原文位置、domain 与 objectId；图像字节、Base64、data URI、对象键/签名与完整向量不进入日志或长期调用记录；调用表使用 `qa_llm_call_input_object` 有序引用。详见 [Elasticsearch 检索投影与恢复](Elasticsearch检索投影与恢复.md)。

### 跨存储恢复事实

`qa_recovery_tombstone` 保存业务事务内的账本回执。`ledger_seq` 是主键，`operation_id` 唯一，`entry_digest` 绑定 OSS 登记对象，`pg_txid8` 来自当前写事务。调度器按序锁定 `confirmed=false` 的回执，核对事务号和摘要，补齐提交终态并更新确认标志。目标、动作、预期修订号、前序摘要和事务来源保存在登记对象中，提交上界保存在终态对象中。

`qa_recovery_checkpoint` 以 `proof_digest` 为主键，`manifest` 保存备份起点和目标的实例、时间线、LSN、备份时间、已证明前缀、登记上界及两项摘要。OSS 以同一摘要保存不可变清单。检查点按连续序号计算，回滚记录可跨过，提交记录须具备同源的 WAL 上界和事务回执。首条未决或证明不足的记录确定回放起点。

恢复回放下界是 `snapshotConfirmedSeq+1`，上界是恢复时当前 `registeredHead`；不能从 snapshotRegisteredSeq 或当前 confirmedHead 之后开始。没有匹配且证明完整的检查点时，使用同一 system identifier 上较早的可信检查点幂等重放。只应用 COMMITTED，未决 PREPARED 隔离；回放按序号允许合法 ENABLE 覆盖较早 DISABLE。OSS ledger 才是 PG 恢复点之后的独立追加事实，不能用恢复后的 PG 中“无删除记录”反证安全。

## OSS 对象层

对象元数据按业务域分开保存。资料通过 material_upload_ticket 关联 material_object，确认后由 material_file 绑定。提取图片保留来源及派生对象标识。问答使用 qa_attachment_upload、qa_attachment_object 和 qa_attachment，原件、提取文本片段、图片与清理分别跟踪。头像的上传、确认、绑定和待清理工作记录在 account_avatar_upload 和 account_avatar_cleanup。课程封面随草稿及发布内容管理，读取缓存规则见[对象存储接口](../interfaces/OSS对象存储.md)。

资料版本的对象绑定由 TASK-003 设计，回执使用对象 ID 与核验信息，绑定及对象状态更新在同一事务。OSS 操作在数据库事务外，确认后重锁复核票据仍可使用，清理失败保留待处理状态。示例 `qa_session=s1` 的活动尾 `a2` 属于 `q1`，与失败版本 `a1` 同级；`c1` 绑定 `a1`，`c2` 绑定 `a2`。若反馈绑定 `a1`，切换到 `a2` 后仍读取 `a1`。资料草稿 `m9-v3` 绑定 `o1`，`o1` 的 OSS 对象键和上传票据独立于资料名。

## 迁移与验证

本版在 V3 增加 `PRACTICE_UPDATE` 审核与快照事件，V7 扩展 `learning_visit.practice_title` 和最近练习索引，约束提交行不计入学生阅读统计，V10 接纳 `PRACTICE` 来源及快照约束，`course_evidence` 与类型约束直接定义在 `qa_answer_version`。V14 至 V17 按业务类型新建五张表。旧版已执行的 V3、V7、V10 与本版校验和不同。开发演示库从空库初始化，已有数据的环境先制定迁移与备份方案，不直接重置或只修改校验和。

空库执行所选发布包的全部迁移。V10 包含首轮标题任务、恢复索引与终态约束。V2 定义邮件投递结果 `delivery_outcome`，V4 和 V10 分别定义资料和问答附件的提取心跳 `lease_heartbeat_at`，V6 定义模型尝试租约 `lease_expires_at`，V10 同时定义生成受理期限 `intake_deadline`、当前到期预约 `scheduled_deadline` 和附件活跃代次索引。见 [存储契约](../../implementation-plan/iteration-03/storage-contract.md)。用隔离空库验证外键、唯一索引、无二进制扫描、事件重放与裁剪，异常只计数和定位。并发用目标 PostgreSQL 多连接覆盖生成槽竞争、实际 attempt/消息关联、MQ 重投后的执行代次隔离、反馈绑定同时删除、同票据确认及绑定/清理竞争。见 [TASK-001 测试设计](../../test-cases/TASK-001-详细设计验证.md)。


## 迁移表和字段索引

下表按建表脚本列出 129 张表，后续迁移新增的字段列在对应表的末尾。省略 public 模式前缀。主键按声明顺序列出，其余字段按字段创建顺序列出。类型、空值、约束、索引、触发器和权限以各节链接的 SQL 为准。维护程序在迁移链之外引导创建的对象不计入此表。

### V1 共享运行时

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V1__shared_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `async_runtime_state` | `singleton` | `gate_state, recovery_epoch, topology_version` |
| `async_outbox` | `message_id` | `recovery_epoch, kind, schema_version, producer, source_type, source_id, source_version, event_or_task_id, destination, routing_key, dispatch_no, payload_ref, dedupe_digest, correlation_id, causation_id, created_at, available_at, publish_state, publish_attempts, next_publish_at, confirmed_at, last_error_code` |
| `event_consumer_receipt` | `event_or_task_id, consumer_name, scope_key` | `receipt_state, claimed_at, completed_at` |
| `async_dead_letter_receipt` | `recovery_epoch, dedupe_key, failure_origin` | `message_id, diagnostic_digest, destination, routing_key, reason_code, discovered_at, reconciliation_state` |

调度器按注册路由读取队首和到期批次。V1 仅为待发消息建立一个部分索引 `async_outbox_route_due`，收录 `PENDING` 行，按恢复代、目标、路由键、下次发布时间和消息 ID 排序。待发数量突然上升时，旧的全局到期索引可能让每条冷路由扫描其他路由的积压，因此不再建立。未指定路由的查询仍按到期时间和消息 ID 排序，可能需要单独排序，调度器不使用该查询。

### V2 账号与额度

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V2__account_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `account` | `id` | `email_normalized, display_name, password_hash, email_verified_at, avatar_object_id, role, teacher_qualification_status, account_status, credential_version, revision, created_at, updated_at` |
| `session_guard` | `session_id` | `account_id, token_digest, csrf_digest, credential_version, issued_at, absolute_expires_at` |
| `session_revocation` | `session_id` | `revoked_at` |
| `account_invitation` | `id` | `email_normalized, role, inviter_account_id, invitation_status, created_at, expires_at, initial_delivery_queued_at, accepted_at, accepted_account_id` |
| `teacher_qualification_application` | `id` | `account_id, source, application_status, statement, rejection_reason, submitted_at, decided_at, decided_by, decided_by_role, revision` |
| `account_status_change` | `id` | `account_id, from_account_status, to_account_status, actor_id, actor_role, reason, occurred_at` |
| `identity_change` | `change_id` | `account_id, change_type, reason, occurred_at` |
| `identity_change_delivery` | `change_id, consumer` | `delivery_status, dispatch_no, execution_epoch, execution_attempt_id, attempts, execution_deadline, completed_at, last_error_code` |
| `account_avatar_upload` | `id` | `account_id, request_id, object_size, media_type, sha256, expires_at, confirmed_at, bound_at` |
| `account_avatar_cleanup` | `id` | `object_key, available_at, attempts` |
| `account_email_verification` | `id` | `email_normalized, purpose, operation_scope, invitation_id, account_id, credential_version, pair_id, side, entry_digest, code_digest, protected_code, expires_at, consumed_at, revoked_at, failed_attempts, delivery_attempts, next_delivery_at, delivery_attempt_id, delivery_deadline, delivery_outcome, delivered_at` |
| `account_security_request` | `request_scope, operation, key_digest` | `input_digest, first_id, second_id, verification_expires_at, error_code, expires_at` |
| `account_security_audit` | `id` | `account_id, security_operation, created_at` |
| `llm_quota_policy` | `singleton` | `seven_day_cost_limit, five_hour_cost_limit, cost_unit, pricing_version, config_revision, global_reset_epoch, updated_by, updated_at` |
| `llm_quota_policy_change` | `change_id` | `change_source, previous_config_revision, new_config_revision, previous_global_reset_epoch, new_global_reset_epoch, previous_seven_day_cost_limit, new_seven_day_cost_limit, previous_five_hour_cost_limit, new_five_hour_cost_limit, previous_pricing_version, new_pricing_version, reason, actor_id, occurred_at` |
| `account_llm_quota_window` | `window_id` | `account_id, policy_revision, global_reset_epoch, account_reset_epoch, window_type, window_start, window_end, cost_limit, reserved_cost, settled_cost, created_at` |
| `account_llm_quota_state` | `account_id` | `policy_revision, global_reset_epoch, account_reset_epoch, seven_day_window_id, five_hour_window_id, last_used_at, row_version` |
| `account_llm_budget_reservation` | `attempt_id` | `reservation_id, account_id, policy_revision, global_reset_epoch, account_reset_epoch, pricing_version, seven_day_window_id, five_hour_window_id, budget_mode, provider, model_id, operation, stage, input_credit_rate, output_credit_rate, cache_hit_credit_rate, estimated_cost, reserved_cost, settled_cost, released_cost, reservation_status, authorized_at, send_before, provider_request_id, usage_state, settled_at, released_at, progress_seq, progress_input, progress_output, progress_total, progress_image, progress_queries, progress_documents, progress_cache_hit` |
| `account_llm_quota_usage` | `window_id, stage, model_id, pricing_version` | `attempts, cost_points, tokens_in, tokens_out, total_tokens, cached_input_tokens, embedding_tokens, image_input_tokens, rerank_query_units, rerank_document_units, unknown_count` |
| `account_llm_quota_reset_event` | `reset_id` | `reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch, old_account_reset_epoch, new_account_reset_epoch, actor_id, reason, occurred_at, batch_id` |
| `account_llm_quota_command` | `actor_id, operation, idempotency_key` | `request_digest, response_body` |

### V3 课程

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V3__course_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `course` | `id` | `name, created_by, created_at, current_published_content_id, draft_revision, row_version, first_published_at, publication_epoch, publication_status, last_publication_error, updated_at` |
| `course_category` | `id` | `name, normalized_name, status, directory_revision, proposed_for_course_id, sort_order, updated_at` |
| `course_tag` | `id` | `name, normalized_name, status, directory_revision, proposed_for_course_id, sort_order, updated_at` |
| `course_maintainer` | `id` | `course_id, account_id, granted_by, granted_at` |
| `course_maintainer_event` | `id` | `course_id, account_id, change_type, actor_id, actor_role, occurred_at` |
| `course_content` | `id` | `course_id, kind, revision, name, intro, cover_object_key, cover_media_type, category_id, created_at` |
| `course_chapter` | `id` | `chapter_id, content_id, seq, title` |
| `course_section` | `id` | `section_id, content_id, chapter_id, seq, title, body_markdown` |
| `course_binding` | `id` | `content_id, target_type, target_id, material_id, created_by, created_at` |
| `course_section_reference` | `id` | `content_id, section_id, reference_id, logical_file_id, material_id, display_mode, ordinal` |
| `course_content_tag` | `id` | `content_id, tag_id` |
| `course_category_rename_proposal` | `id` | `content_id, directory_id, expected_directory_revision, original_name, proposed_name, proposed_normalized_name` |
| `course_tag_rename_proposal` | `id` | `content_id, directory_id, expected_directory_revision, original_name, proposed_name, proposed_normalized_name` |
| `course_review_request` | `id` | `course_id, type, status, target_revision, applicant_id, applicant_role, reviewer_id, reviewer_role, reason, require_modification, modification_requirement, submitted_at, decided_at, candidate_content_id, publication_content_id, snapshot_id, previous_snapshot_id` |
| `course_review_material` | `id` | `review_request_id, material_id, material_version_id, material_file_id, material_version_no, material_name, file_name, media_type, size_bytes, material_upload_state, material_extraction_state, created_at` |
| `course_maintenance_item` | `id` | `course_id, source_review_request_id, requirement, disposition, status, assignee_id, revision, progress, conclusion, updated_at, closed_at, created_by, created_at` |
| `course_maintenance_transfer` | `id` | `item_id, from_account_id, target_account_id, status, requested_at, resolved_at, close_reason` |
| `course_maintenance_event` | `id` | `item_id, seq, occurred_at, actor_type, actor_id, action, from_assignee_id, to_assignee_id, transfer_id, target_account_id, reason, progress, conclusion` |
| `course_snapshot` | `id` | `course_id, event, content_id, published_flag, review_request_id, taken_at, taken_by` |
| `course_snapshot_binding` | `id` | `snapshot_id, target_type, target_id, material_id, material_name_snapshot, material_version_label_snapshot` |
| `course_publication` | `content_id` | `course_id, expected_published_content_id, publication_epoch, status, attempt, failure_code, input_digest, index_scope, receipt_checked_at, created_at, updated_at` |
| `course_maintenance_command_receipt` | `id` | `item_id, actor_id, idempotency_key, operation, payload_fingerprint, created_at` |

### V4 资料

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V4__material_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `material` | `id` | `name, current_maintainer_id, restrict_new_binding, created_by, created_at, row_version, source_revision` |
| `material_version` | `id` | `material_id, version_no, version_status, version_note, submitted_at, effective_at, file_set_fingerprint, index_input_digest, joint_review_request_id, withdrawn_at, withdraw_reason, created_by, created_at, row_version` |
| `material_object` | `id` | `object_key, object_status, media_type, size_bytes, checksum, checksum_algorithm, created_at, staged_extraction_id, staging_epoch, stage_expires_at, derived_put_pending, delete_retry_at` |
| `material_upload_ticket` | `id` | `object_id, issuer_id, version_id, request_id, file_name, declared_size, media_type, declared_checksum, checksum_algorithm, expires_at, created_at` |
| `material_file` | `id` | `version_id, upload_id, object_id, file_name, media_type, size_bytes, checksum, upload_status, extraction_status, created_at` |
| `material_review` | `id` | `version_id, review_decision, reason, visible_reason_summary, reviewer_id, reviewer_role, decided_at` |
| `material_feedback_revision` | `candidate_version_id` | `feedback_id, material_id, submission_order` |
| `material_create_request` | `issuer_id, request_id` | `request_digest, material_id, version_id, created_at` |
| `material_change_log` | `id` | `material_id, change_type, actor_id, actor_role, before_value, after_value, reason, occurred_at` |
| `material_extraction` | `id` | `material_version_id, material_id, source_file_set_fingerprint, attempt, extraction_status, extractor_name, extractor_version, block_count, char_count, content_hash, started_at, lease_heartbeat_at, finished_at, failure_reason, next_attempt_at, created_at` |
| `material_extraction_block` | `id` | `extraction_id, ordinal, unit_type, unit_ref, file_id, object_id, text` |
| `material_extraction_image` | `id` | `extraction_id, attempt, file_id, source_object_id, derived_object_id, unit_type, unit_ref, image_ordinal, kind, media_type, checksum` |
| `material_extraction_block_image` | `id` | `extraction_id, block_id, image_id, file_id, attempt, relation_type, ordinal` |
| `material_takedown_request` | `id` | `material_id, target_version_id, requested_by, takedown_status, reason, impact_fingerprint, impact_snapshot, impact_confirmed_version_id, impact_confirmed_at, reviewer_id, reviewer_role, decided_at, decision_reason, decided_version_id, auto_withdrawn_version_id, created_at` |
| `material_open_feed_head` | `id` | `last_seq` |
| `material_open_fact` | `event_id` | `visit_id, actor_id, actor_role_snapshot, counts_as_student, occurred_at, material_id, material_version_id, file_id, source, course_id, content_id, section_id, reference_id, feed_seq, target_digest` |

### V5 搜索

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V5__search_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `search_index_attempt` | `kind, subject_id, candidate_id, publication_epoch, attempt` | `input_digest, expected_published_content_id, source_revision, file_set_fingerprint, status, model_generation, vector_dimensions, index_scope, expected_document_count, actual_document_count, verification_digest, projection_generation, projection_dimensions, projection_rules, projection_digest, projection_document_count, failure_code, outcome, next_attempt_at, started_at, finished_at, created_at, updated_at` |
| `search_index_retry` | `idempotency_key` | `kind, subject_id, candidate_id, publication_epoch, attempt, created_at` |
| `search_active_scope` | `subject_kind, subject_id` | `candidate_id, publication_epoch, attempt, model_generation, vector_dimensions, index_scope, updated_at` |
| `search_index_cleanup` | `index_scope` | `kind, subject_id, candidate_id, publication_epoch, status, failure_code, cleanup_attempt, next_attempt_at, created_at, updated_at` |
| `search_embedding_generation` | `generation` | `model_id, vector_dimensions, index_name, generation_status, activated_at, index_deleted_at, cleanup_after, deployment_target, created_at` |
| `search_vector_snapshot` | `kind, subject_id, candidate_id, publication_epoch, model_generation, chunk_key` | `input_digest, model_id, vector_dimensions, embedding, title, text_content, locator, projection_document, created_at` |
| `search_scope_retirement` | `index_scope` | `kind, subject_id, candidate_id, publication_epoch, retired_at` |
| `search_index_revision` | `singleton` | `revision` |

### V6 模型调用

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V6__model_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `model_admission_bootstrap` | `admission_kind` | `initialized_at` |
| `model_task` | `id` | `caller, request_id, business_ref, operation, stage, provider, model, state, deadline, dispatch_no, execution_epoch, execution_deadline, result_ref, created_at, ended_at, payload_hash` |
| `model_task_item` | `id` | `task_id, ordinal, input_ref, state, attempt_count, result_ref, failure_code` |
| `model_attempt` | `call_id` | `provider, model, operation, purpose, started_at, outcome, latency_ms, input_count, dimensions, tokens_in, tokens_out, total_tokens, reasoning_tokens, provider_request_id, error_code, retry_of_call_id, request_key, account_id, budget_mode, pricing_version, estimated_cost, actual_cost, budget_reservation_id, authorized_at, send_before, task_id, item_id, answer_version_id, sent_at, ended_at, cache_hit_input_tokens, execution_epoch, outbound_state, provider_permit_ref, provider_permit_expires_at, lease_expires_at, input_credit_rate, output_credit_rate, cache_hit_credit_rate` |
| `model_completion_receipt` | `task_id` | `generation_id, attempt_id, producer_execution_epoch, final_batch_no, created_at` |

`model_attempt.reasoning_tokens` 为可空的 `bigint`，仅记录生成调用回执中的思考 Token 数。实报值非负，且不能超过已知输出量或总量。未返回时保留 NULL。思考用量已包含在输出量中，费用和额度按原回执结算。

### V7 学习统计

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V7__statistics_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `learning_visit` | `event_id` | `account_id, course_id, content_id, section_id, visit_id, practice_title, actor_role, counts_as_student, occurred_at` |
| `material_open_projection` | `event_id` | `account_id, counts_as_student, occurred_at, material_id, course_id, section_id, source` |
| `material_open_projection_checkpoint` | `checkpoint_id` | `material_open_feed_cursor, updated_at` |
| `student_question_projection` | `event_id` | `session_id, question_id, account_id, occurred_at` |

### V8 反馈

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V8__feedback_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `feedback` | `feedback_id` | `submitter_id, target_type, target_id, target_course_id, target_content_id, target_label, target_file_id, feedback_type, feedback_description, feedback_stage, feedback_revision, assignee_id, assignee_name, assignee_role, transfer_reason, initial_assignee_id, initial_assignee_name, initial_assignee_role, initial_transfer_reason, concluded_by_id, concluded_by_name, concluded_by_role, conclusion_result, conclusion_basis, conclusion_need_revision, concluded_at, accepted_at, evidence_fingerprint, submission_idempotency_key, submission_payload_hash, submitted_at, updated_at, qa_question_version_id, qa_answer_version_id, qa_citation_ids, qa_material_ids` |
| `feedback_related_material` | `related_material_id` | `feedback_id, material_id, material_version_id` |
| `feedback_event` | `event_id` | `feedback_id, event_type, actor_id, actor_name, actor_role, from_stage, to_stage, event_note, event_revision, occurred_at` |
| `feedback_transfer_request` | `request_id` | `feedback_id, requested_by, requested_by_name, requested_by_role, request_reason, requested_at, closed_at, closed_by, close_outcome` |

### V9 通知

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V9__notification_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `notification_outbox` | `id` | `subject_type, subject_id, event_key, event_type, occurred_at, recipient_ids, transfer_id, created_at, delivery_state, dispatch_no, attempt_count, delivered_at, last_error_code` |
| `notification` | `id` | `outbox_id, recipient_id, summary, created_at, read_at` |

### V10 问答

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V10__qa_baseline.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `qa_session` | `id` | `owner_id, origin_type, origin_snapshot, course_id, section_id, material_version_id, active_answer_id, generated_title, title_question_id, history_revision, last_message_delete_revision, stream_seq, last_activity_at, archived_at, archive_reason, deleted_at` |
| `qa_question_version` | `id` | `session_id, question_id, version_no, parent_answer_id, prompt_markdown, created_at, deleted_at` |
| `qa_answer_version` | `id` | `session_id, question_version_id, version_no, state, failure_code, created_at, ended_at, deleted_at, course_evidence` |
| `qa_question_attachment` | `question_version_id, ordinal` | `session_id, attachment_id` |
| `qa_question_activity` | `event_id` | `actor_id, actor_role_snapshot, counts_as_student, session_id, question_id, question_version_id, course_id, section_id, material_version_id, occurred_at` |
| `qa_feedback_evidence` | `feedback_id` | `session_id, question_version_id, answer_version_id, retained_at, citation_ids` |
| `qa_generation` | `id` | `session_id, question_version_id, answer_version_id, actor_id, access_level, request_id, payload_hash, state, stage, stage_revision, active_model_task_id, stream_attempt_id, stream_producer_execution_epoch, committed_batch_no, generation_deadline, intake_deadline, scheduled_deadline, accepted_at, ended_at, dispatch_no, execution_epoch, execution_deadline, requested_query_rewrite_enabled, requested_thinking_level, effective_query_rewrite_enabled, effective_thinking_level, options_version, options_fingerprint` |
| `qa_title_task` | `id` | `generation_id, dispatch_no, task_state, call_id, recover_at, ended_at, failure_code` |
| `qa_generation_context` | `generation_id, ordinal` | `session_id, question_version_id, answer_version_id` |
| `qa_attachment_object` | `id` | `immutable_key, media_type, size_bytes, checksum, object_state, created_at, derived_execution_epoch, derived_put_pending, delete_retry_at` |
| `qa_attachment` | `id` | `session_id, object_id, filename, media_type, size_bytes, stored_at, expires_at, revoked, object_missing_at` |
| `qa_attachment_upload` | `id` | `session_id, issuer_id, request_id, object_id, declared_size, filename, media_type, checksum_algorithm, checksum, spec_hash, latest_signature_expiry, created_at, confirmed_attachment_id` |
| `qa_attachment_extraction` | `id` | `attachment_id, original_checksum, extractor_version, extraction_status, attempt, execution_epoch, started_at, lease_heartbeat_at, completed_at, failure_code, retryable, created_at` |
| `qa_attachment_text_segment` | `id` | `extraction_id, ordinal, unit_type, unit_ref, text` |
| `qa_attachment_image` | `id` | `extraction_id, ordinal, unit_type, unit_ref, image_ordinal, kind, media_type, checksum, object_id` |
| `qa_citation` | `citation_id` | `answer_version_id, material_id, material_version_id, material_file_id, title_snapshot, file_name_snapshot, course_title_snapshot, locator_snapshot, ordinal` |
| `qa_answer_basis` | `answer_version_id, material_version_id` | `material_id` |
| `qa_stream_event` | `session_id, seq` | `event_type, answer_version_id, payload, created_at` |
| `qa_stream_batch` | `generation_id, attempt_id, batch_no` | `producer_execution_epoch, payload_hash, committed_at` |
| `qa_generation_model_stage` | `task_id` | `item_id, generation_id, stage_revision, stage, route, dispatch_no, execution_epoch, task_state, fingerprint, result_ref, result_payload, failure_code, created_at, updated_at, completion_applied_at` |
| `qa_llm_message` | `message_id` | `role, message_status, content, thinking, source, source_version_id, answer_version_id, created_at, updated_at, sealed_at` |
| `qa_llm_call` | `call_id` | `generation_id, stage, call_status, output_status, output_message_id, output_bound_at, created_at, updated_at` |
| `qa_llm_call_input` | `call_id, ordinal` | `message_id` |
| `qa_llm_call_input_object` | `call_id, input_ordinal, object_ordinal` | `message_id, content_offset, channel, object_domain, object_id, qa_attachment_object_id, attachment_id, material_id, material_object_id, material_version_id, material_file_id` |

### V11 学习推荐与知识网络

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V11__semantic_projections.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `semantic_corpus` | `model_generation` | `corpus_revision, network_projection_id, network_revision, minimum_similarity, network_algorithm, course_k, local_k, cross_k, computed_at, inactive_since` |
| `semantic_vector_value` | `vector_digest` | `model_generation, dimensions, embedding, source_count, created_at` |
| `semantic_vector_projection` | `model_generation, node_key, valid_from` | `valid_until, retired_at, course_id, content_id, publication_epoch, section_id, chapter_id, vector_digest` |
| `semantic_network_neighbor` | `network_projection_id, source_node_key, neighbor_family, rank` | `target_node_key, similarity, created_at` |
| `semantic_profile` | `account_id` | `model_generation, corpus_revision, profile_revision, source_digest, interest_embedding, last_visit_at, updated_at, sources` |
| `semantic_recommendation_item` | `account_id, rank` | `course_id, content_id, vector_digest, similarity, reason_course_id, reason_content_id, reason_section_id` |
| `semantic_compute_state` | `task_type, scope_key` | `recovery_epoch, dirty_revision, processed_revision, active_batch_id, pending_batch_id, pending_recovery_scan, pending_from_revision, pending_to_revision, pending_first_dirty_at, pending_last_dirty_at, pending_due_at, pending_hard_due_at, desired_corpus_generation, desired_corpus_revision` |
| `semantic_compute_batch` | `batch_id` | `task_type, scope_key, recovery_epoch, compute_batch_status, captured_from_revision, captured_to_revision, window_first_dirty_at, window_last_dirty_at, window_hard_due_at, corpus_generation, corpus_revision, dispatch_no, execution_epoch, execution_attempt_id, attempt_count, attempt_started_at, attempt_deadline_at, task_deadline_at, retry_at, checkpoint, last_error_code, recovery_scan, retired_at` |
| `semantic_recommend_dispatch_receipt` | `model_generation, corpus_revision, account_id` | `batch_id, registered_at` |
| `semantic_cache_eviction` | `namespace_digest` | `requested_at` |

### V12 维护重投

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V12__maintenance_redrive.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `project2_maintenance.task_redrive` | `task_kind, task_key, recovery_epoch, failed_attempt` | `next_attempt, failure_code, operator_name, database_login, reason, requested_at` |

### V13 恢复账本

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V13__recovery_ledger.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `qa_recovery_tombstone` | `ledger_seq` | `operation_id, entry_digest, pg_txid8, confirmed` |
| `qa_recovery_checkpoint` | `proof_digest` | `manifest, created_at` |
| `project2_maintenance.recovery_session` | `epoch` | `previous_epoch, proof, target, system_id, timeline, operator_name, started_at, applied_head, completed_at` |

### V14 课程练习

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V14__course_practice.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `course_practice` | `id` | `content_id, section_id, questions` |

同一内容版本与可选节仅一份试卷，空节代表整门课。复合外键验证节与内容归属。`UNIQUE NULLS NOT DISTINCT` 同时限制整课和小节位置。详见[练习与学习记录](课程练习与学习记录.md)。

### V15 作答记录

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V15__practice_attempt.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `practice_attempt` | `id` | `account_id, version_id, selections, correct_count, submitted_at` |

每次提交独立关联原试卷版本，按题序保存选择及正确数。错误数为题数减去正确数。

### V16 个人收藏

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V16__learning_favorites.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `practice_favorite` | `id` | `account_id, course_id, section_id, saved_at` |
| `course_favorite` | `id` | `account_id, course_id, saved_at` |

按本人和课程或练习位置保持唯一，读取时定位目前上线版本。

### V17 错题本

[迁移定义](../../../../backend/database-migrations/src/main/resources/db/migration/V17__mistake_notebook.sql)

| 表 | 主键 | 其他字段 |
|---|---|---|
| `practice_mistake` | `id` | `account_id, attempt_id, version_id, question_index, snapshot, selection, added_at` |

`snapshot` 保存带答案的题目。账号、试卷版本和题号唯一，移除该项保留原作答。
