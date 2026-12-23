# TASK-001 数据与表设计

D0 草案 0.4.6。表名、字段、键、约束、读写事务和迁移验证属于详细设计。袁尚峰负责问答、索引同步、模型调用、提问活动与 OSS 对象层。用户、课程／节、资料／资料版本、反馈分派、统计聚合和 Flyway 编号使用对应工作包契约。后文用 UUID 表示本包主键，外包标识类型沿用所属模块确认结果。时间使用 `timestamptz`，事件和修订号用 `bigint`，正文用 `text`，可演进的结构化元数据用经应用校验的 `jsonb`。DDL 与迁移脚本在实现阶段落地。PostgreSQL 用 pgvector `vector` 类型保存文档向量但不建 ANN 索引，Elasticsearch 保存可重建检索投影。资料引用与索引统一保存"资料版本＋文件＋文件内定位"，不保存浮动当前版。

## 问答、消息和 SSE

| 表 | 主字段 | 键、约束及访问路径 |
|---|---|---|
| `qa_title_task` | `id, generation_id, dispatch_no, task_state, call_id?, recover_at?, ended_at?, failure_code?` | 每次首轮生成至多一个任务，按调用 ID 隔离过时领取，终态不再投递。 |
| `qa_session` | `id, generated_title?, title_question_id?, owner_id, origin_type, origin_snapshot, course_id?, section_id?, material_version_id?, active_answer_id?, history_revision, last_message_delete_revision, stream_seq, last_activity_at, archived_at?, archive_reason?, deleted_at?` | PK `id`；复合外键 `(id, active_answer_id)` 指向本会话回答；本人列表按 `(owner_id, last_activity_at DESC, id DESC)` 对未删除会话索引。入口快照保留提问时归属 |
| `qa_question_version` | `id, session_id, question_id, version_no, parent_answer_id?, prompt_markdown, created_at, deleted_at?` | PK `id`，候选键 `(session_id,id)`，唯一 `(session_id,question_id,version_no)`；父回答允许空，复合外键保证同会话。版本正文及父链只追加，允许标记软删；编辑保持逻辑问题及原父节点；索引父回答 ID 便于查后代 |
| `qa_answer_version` | `id, session_id, question_version_id, version_no, state, failure_code?, created_at, ended_at?, deleted_at?` | PK `id`，候选键 `(session_id,id)`，唯一 `(question_version_id,version_no)`；复合外键保证问题同会话。终态必须有结束时间。按 `question_version_id` 列出未软删的同级版本 |
| `qa_citation` | `citation_id, answer_version_id, material_id, material_version_id, material_file_id, title/file/course 快照, locator_snapshot, ordinal` | 外键关联回答，`(answer_version_id, ordinal)` 唯一。持久化使用非空的 0-based 序号，公开接口转换为 1-based 编号，允许稀疏。按冻结的资料版本打开并重新鉴权 |
| `qa_answer_basis` | `answer_version_id, material_version_id, material_id` | `(answer_version_id, material_version_id)` 为主键，回答外键保证归属，`material_id` 必填。保存本轮实际送入模型的全部来源版本，供轮次比较和 D1 历史依赖校验 |
| `qa_generation` | `id, session_id, question_version_id, answer_version_id, request_id, payload_hash, state, stage, stage_revision, active_model_task_id?, stream_attempt_id?, stream_producer_execution_epoch?, committed_batch_no, generation_deadline, intake_deadline?, scheduled_deadline?, accepted_at, ended_at?` | 延迟复合外键绑定同会话同问题的真实回答。回答和 `(session_id,request_id)` 各自唯一。同会话 `QUEUED/RUNNING` 部分唯一索引。首阶段和首次截止检查随受理事务写 Outbox。阶段和流进展可延长期限，首次延长保留原受理期限供幂等校验。按当前阶段和模型任务幂等消费；流式实际尝试登记原生成代次，水位只接受下一批并与文本、流事件同提交。已提交输出不能由另一实际尝试续接。 |
| `qa_generation_context` | `session_id, generation_id, ordinal, question_version_id?, answer_version_id?` | 主键 `(generation_id, ordinal)`；每条恰指向同会话的一个问题或回答版本，保存受理时固定的上下文引用。任务目标及输出由生成对应回答和其父问题确定。在同一会话锁内与软删除范围比对；不同模型尝试的实际输入另外由调用记录追溯 |
| `qa_stream_event` | `session_id, seq, event_type, answer_version_id?, payload, created_at` | 主键 `(session_id,seq)`；增量事件采用双通道（`delta` 仅 `answerVersionId/channel/textAppend`，`sources` 先于首 delta），原文追加、事件、序号、水位同事务。按会话有界裁剪连续过期前缀，游标不回退/不重用，缺口用一致性快照恢复；删除后禁止回放已删内容 |
| `qa_question_activity` | `event_id, actor_id, actor_role_snapshot, counts_as_student, session_id, question_id, question_version_id, course_id?, section_id?, material_version_id?, occurred_at` | 唯一 `(session_id,question_id)`。普通新提问事务内创建，供 TASK-004 消费；教师／管理员活动保留本人记录但不进入学生汇总；去重、汇总和个人可见性规则沿其契约 |
| `qa_feedback_evidence` | `feedback_id, session_id, question_version_id, answer_version_id, retained_at, citation_ids jsonb` | `feedback_id` 为主键，复合外键保证回答属于绑定会话和问题。延迟守卫逐项校验引用属于回答并保护绑定中的引用。反馈创建与绑定同事务锁会话。会话软删后，已有证据仍按 QA-09 最小投影和处理资格读取 |
| `qa_llm_message`（唯一原文） | `message_id, role, message_status, content, thinking?, source, source_version_id?, answer_version_id?, created_at, updated_at, sealed_at?` | 通过 `qa_llm_message.answer_version_id` 外键和部分唯一索引绑定回答。正文 `content` 恒为字符串，缺失思考以 NULL 保存。生成中由有效生产者受控追加，封存后保持不可变 |
| `qa_llm_call`、`qa_llm_call_input`、`qa_llm_call_input_object` | 调用保存 `call_id, generation_id, stage, call_status, output_status, output_message_id?, output_bound_at?, created_at, updated_at`；输入按 `(call_id, ordinal)` 关联消息；对象按 `(call_id, input_ordinal, object_ordinal)` 记录位置与来源标识 | 每次调用使用真实 `model_attempt.call_id`，提供方、计费、重试、用量等元数据从同一 attempt 读取。输入按 0-based 序号保存，输出指向原文消息。对象引用保存 UUID 元数据，物理对象清理后仍可追溯。统计只投影指标字段，成本预算按 attempt 幂等结算 |
| `qa_attachment` | `id, session_id, object_id, filename, media_type, size_bytes, stored_at, expires_at, object_missing_at?` | 候选键 `(session_id,id)`，对象 ID 唯一。名称和期限独立于对象是否存在，允许保留过期占位。以当前时间及明确缺失标记判断有效性 |
| `qa_question_attachment` | `session_id, question_version_id, attachment_id, ordinal` | 复合外键限制附件与问题在同一会话，问题版本内附件 ID、顺序分别唯一。编辑形成新关联，重生成复用原问题。绑定与接受生成请求同事务 |

消息父链的跨表规则、根节点、关联一致性和合法状态转换由事务验证。问题父回答、附件、生成、上下文、流事件和反馈证据的外键约束会话及版本归属。反馈证据中的引用通过延迟守卫校验。新节点只指向已存在父节点，父链接提交后冻结。会话与活动指针循环外键用先插入空指针再更新的写入顺序。生成任务按会话、生成、回答/唯一原文、证据顺序加锁；消费者从消息读取目标引用，按统一顺序锁定重检。过期任务恢复把短暂未确认供应商发送结果记为不确定，避免再次自动派发。失败保留已提交正文与思考前缀；完整模型上下文、思考原文、调用内部字段及保留证据不进入普通 SSE/统计/未授权反馈投影。D1 历史依赖校验覆盖实际送入但未被正文引用的依据与原绑定附件。

调用记录以实际发送顺序登记有效文本消息与有序对象引用（D4）：每项引用为 domain + objectId（临时原件 `qa_attachment.object_id`、临时图像 `qa_attachment_image.object_id`、正式图像 `EvidenceImage.objectId()`）加来源版本/文件/定位/媒体元数据，禁止任何二进制附件、BLOB、Base64、data URI、SDK 序列化请求快照、对象键或 OSS 签名。原文件与提取内容不写入长期消息/调用记录；问题/回答原文与必要调用事实按历史保留规则保存。对象/附件到期或物理删除后引用仍保留可定位但不可还原字节、不延长 TTL、不产生读取权。D3 关闭 Rewrite 或本地回退未调用时不虚增调用；PLAN 输出独立绑定内部消息，不进入学生可见回答或下轮历史。D5 Embedding/Reranker 长期只留调用元数据，`result_payload` 向量/候选/得分在终态后继不再需要时清空，不删 I02 `search_vector_snapshot`、已发送依据、引用与反馈授权来源。

## 模型执行记录

`model_admission_bootstrap` 以 `admission_kind` 为主键，固定包含 `EMBEDDING`、`GENERATION`、`RERANK` 三类。仅首次启动可将 `initialized_at` 从空更新为数据库时间。应用在专用事务中持有该行锁完成 Redis 原子检查后提交。其他实例无法同时获得同一类的首次授权。初始化不产生调用、预算或用量记录。缺行按已使用处理，不通过 Seed、重启或恢复代次切换补发。

模型模块的 `model_task` 记录业务关联、去重请求 ID、操作、发起主体、`STUDENT_OR_TEACHER / ADMIN_EXEMPT / SYSTEM_EXEMPT` 预算模式、供应商、实际模型配置、输入引用、状态及截止时间，并保存当前 `dispatch_no, execution_epoch, execution_attempt_id, execution_deadline`；按调用方与请求 ID 唯一。`model_task_item` 按任务和子项 ID 唯一；独立子项、尝试及逻辑问题的 ID 均为应用生成的 UUID v4，记录输入顺序、状态、结果引用与本次有效执行关联；待投递时间由公共 Outbox 唯一管理。

`model_attempt` 对每个拟出站尝试记录 `attempt_id`、可空 `account_id`、预算模式、状态、错误、`pricing_version`、估算／实际／未知用量、账号预算 reservation ID、policy revision／reset epoch 指纹、双窗 ID 与供应商请求 ID；原生批量的同一次出站调用可关联多个子项。COM-COST-06 在 PostgreSQL 持久化 `OUTBOUND_AUTHORIZED`、授权时间、`send_before`、可续期的 `lease_expires_at`、授权时的任务执行代次、执行尝试和恢复代次及供应商许可引用。已授权尝试的策略、计价版本和窗口绑定不可变，供应商回执可按原 attempt 单独核销。

7 日和 5 小时窗口、reset 与预算预留由 `account` 模块的 `account_llm_quota_state`、`account_llm_quota_window`、`account_llm_budget_reservation` 等表拥有，详见[账户后台与 LLM 额度管理](账户后台与LLM额度管理.md#数据和事务)。管理员和系统调用不建账号预留，但仍写 attempt 与系统聚合。教师发起的调用使用 `STUDENT_OR_TEACHER`，与学生一样消耗额度。业务受理时预检已结算余额，出站授权事务才登记在途占用。

`model_completion_event` 按任务终态唯一，记录事件 ID、业务结果及不可变完成凭证引用，投递状态仅存公共 Outbox；问答成功的结果引用绑定不可变完成凭证，含生成、模型任务、实际调用、原 QA 执行代次和最终应提交批次，与 Model 成功结果和完成事件同事务持久化；业务处理记录以事件 ID 与消费回执去重。模型执行记录与问答调用追溯按实际尝试 ID 关联，汇总时同一次调用只计一次。临时附件通过受限引用传递，事件载荷只含结果引用与必要状态。见[模型服务与异步任务](模型服务与异步任务.md)与[公共运行时接口](../interfaces/公共运行时.md#模型用量与预算接口)。

## Elasticsearch 检索投影与向量快照

| 表 | 主字段 | 键、约束及访问路径 |
|---|---|---|
| `qa_embedding_generation` | `id, model_id, dimensions, es_index_name, mapping_version, search_recovery_epoch, state`；全库活动配置指针 `active_embedding_generation` | 每个代对应独立 ES 索引和固定 mapping/dimension。激活事务核对所有当前可用资料的 ES manifest、PG 向量快照和提取快照，查询配置与活动指针一起切换。 |
| `qa_index_sync` | `material_id, embedding_generation, publication_epoch?, active_build_attempt?, source_revision, indexed_version_id?, extraction_attempt?` | 主键 `(material_id, embedding_generation)`。记录该全库代中本资料的逻辑发布目标和当前活动 build attempt，或撤下状态。非活动全库代的就绪记录仅供全库激活校验。 |
| `qa_es_projection` | `material_id, embedding_generation, publication_epoch, build_attempt, source_revision, scope_key, index_name, chunk_count, chunk_digest, search_recovery_epoch, state, verified_at?` | 主键 `(material_id, embedding_generation, publication_epoch, build_attempt)`。每个不可变 attempt 独立记录 ES manifest、条数、摘要和恢复纪元；同一逻辑目标可保留多个构建记录。启动、节点恢复或快照回退时推进全库 `search_recovery_epoch`，旧验证失效。 |
| `qa_index_job` | `id, material_id, embedding_generation, publication_epoch, build_attempt?, expected_publication_epoch?, source_revision, target_version_id?, extraction_attempt?, operation, state, stage, stage_revision, pending_model_task_ids, dispatch_no, execution_epoch, execution_attempt_id?, execution_deadline?, retry_count` | 目标键 `(material_id, embedding_generation, publication_epoch)`；各资料和全库代内发布代单调分配。各阶段去重、同事务登记下一意图，任务按阶段等待向量结果。已进入 ES 写入后再次执行时换 build attempt，旧 Bulk 只能写旧 scope。 |
| `qa_index_chunk` | `id, material_id, embedding_generation, publication_epoch, build_attempt, material_version_id, material_file_id, ordinal, text, locator, processing_version, embedding_model, embedding vector` | 唯一 `(material_id, embedding_generation, publication_epoch, build_attempt, ordinal)`。切片 ID 在同 attempt 内重放稳定；应用按 generation 校验模型和维度。`embedding` 不建立 HNSW、IVFFlat 或其他 pgvector 索引。 |
| `qa_index_image` | `id, material_id, embedding_generation, publication_epoch, build_attempt, material_version_id, material_file_id, extraction_attempt, derivative_id?, object_id, locator, media_type` | 在 attempt、来源版本、文件内按图像标识唯一。独立图片绑定原件，文档图绑定冻结的派生对象；内容哈希相同的不同来源仍分开保留定位。 |
| `qa_index_chunk_image` | `chunk_id, image_id, material_id, embedding_generation, publication_epoch, build_attempt, material_version_id, material_file_id, ordinal, relation_type` | 两端复合外键强制同一 attempt、资料版本及文件；按切片批量读取，一图可关联多块。按 KD-03 冻结的跨页关系分别保留文字页与图页。 |

Elasticsearch 使用 attempt 隔离的确定性文档 ID、每 attempt manifest、条数和摘要记录检索投影；PG 向量快照及图文关系与该 attempt 一起暂存，校验同一冻结提取代和可用资格后发布。新 attempt 激活后，旧 Worker 的迟到 Bulk 只能修改旧 scope，不能覆盖线上 manifest 或切片。Bulk 部分失败、`refresh=wait_for` 超时未知、旧执行代次和 PG 激活失败均不得误发布；重放按 attempt 和文档 ID 幂等。缺图修复保留全库 Embedding 代，只分配目标资料的新 publication epoch。ES 回退旧快照或 PG 恢复旧时点时推进 `search_recovery_epoch`，不得沿用旧验证。问答只清理 ES 投影，OSS 对象由资料模块发起清理。实际图片输入记录版本、文件、原文位置、domain 与 objectId；图像字节、Base64、data URI、对象键/签名与完整向量不进入日志或长期调用记录；调用表使用 `qa_llm_call_input_object` 有序引用。详见 [Elasticsearch 检索投影与恢复](Elasticsearch检索投影与恢复.md)。

### 跨存储恢复事实

`qa_recovery_tombstone` 镜像 OSS `recovery-ledger/v1/` 的安全关键事实，主键 `operation_id`，记录序号、操作类型（含撤下、删除、软删、停用、启用）、目标 ID、预期 revision、状态 `PREPARED/COMMITTED/ABORTED`、occurredAt、ledger key/digest 和最近恢复 epoch 的保存结果。PG 变更前先写 PREPARED 并推进 `registeredHead`；只有已解决连续前缀推进 `confirmedHead`。`COMMITTED` 另存 `pg_system_identifier`、`pg_timeline_id`、`pg_txid8`、`pg_commit_upper_lsn`、`commit_proof_state` 和 `proof_digest`；提交上界由提交成功且 WAL 耐久后的 `pg_current_wal_flush_lsn()` 取得，证明不可取得时保留已提交业务语义但不推进检查点。

`qa_recovery_checkpoint` 保存 `pg_system_identifier`、`pg_timeline_id`、`base_backup_start_lsn`、`recovery_target_lsn`、备份时间、`snapshotConfirmedSeq`、`snapshotRegisteredSeq`、两个 head 的 key/ETag/摘要及检查点 `proof_digest`，并在备份目录另存不可变清单。`snapshotConfirmedSeq` 只取目标 LSN、时间线和事务证据支持的连续已解决前缀；`ABORTED` 可越过，`COMMITTED` 必须满足 `pg_commit_upper_lsn <= recovery_target_lsn` 且恢复后事务状态可证明为已提交，首个未决或证明不足项即停止。不得使用检查点之后读取的 `confirmedHead` 回填该下界。

恢复回放下界是 `snapshotConfirmedSeq+1`，上界是恢复时当前 `registeredHead`；不能从 snapshotRegisteredSeq 或当前 confirmedHead 之后开始。没有匹配且证明完整的检查点时，使用同一 system identifier 上较早的可信检查点幂等重放。只应用 COMMITTED，未决 PREPARED 隔离；回放按序号允许合法 ENABLE 覆盖较早 DISABLE。OSS ledger 才是 PG 恢复点之后的独立追加事实，不能用恢复后的 PG 中“无删除记录”反证安全。

## OSS 对象层

`oss_object.id`、`oss_upload_ticket.id` 与引用这些主键的对象或票据列使用 PostgreSQL 原生 `uuid`。OSS 对象键由对象层单独保存。

| 表 | 主字段 | 键、约束及访问路径 |
|---|---|---|
| `oss_object` | `id, bucket_alias, object_key, state, verified_size?, checksum_algorithm?, verified_checksum?, media_type?, confirmed_at?, deleted_at?` | `(bucket_alias,object_key)` 唯一，逻辑对象键不可复用。标记 `BOUND/CLEANUP_PENDING` 的操作使用同一行锁 |
| `oss_upload_ticket` | `id, object_id, issuer_id, scope_kind, scope_id, request_id, declared_size, media_type, declared_checksum, latest_signature_expiry, created_at` | 对象唯一；`(issuer_id,scope_kind,scope_id,request_id)` 唯一；用途为资料草稿、问答附件或账号头像，分别绑定草稿、会话或账号 UUID。签发及续签同事务登记到期 Outbox，旧到期轮次在执行时重判。URL 不入库，续签与过期清理互斥 |
| `oss_cleanup_job` | `object_id, request_id, reason, state, attempt, dispatch_no, execution_epoch, execution_attempt_id?, execution_deadline?, last_error_code?` | `request_id` 唯一；每对象只允许一个有效清理任务。排程由 Outbox 提供，重试复用 requestId。临时附件由 Bucket 生命周期删除；对象缺失视为成功。 |

资料版本的对象绑定由 TASK-003 设计，回执使用对象 ID 与核验信息，绑定及对象状态更新在同一事务。OSS 操作在数据库事务外，确认后重锁复核票据仍可使用，清理失败保留待处理状态。示例 `qa_session=s1` 的活动尾 `a2` 属于 `q1`，与失败版本 `a1` 同级；`c1` 绑定 `a1`，`c2` 绑定 `a2`。若反馈绑定 `a1`，切换到 `a2` 后仍读取 `a1`。资料草稿 `m9-v3` 绑定 `o1`，`o1` 的 OSS 对象键和上传票据独立于资料名。

## 迁移与验证

空库执行 V1—V10 基线。V10 包含首轮标题任务、恢复索引与终态约束。V2 定义邮件投递结果 `delivery_outcome`，V4 和 V10 分别定义资料和问答附件的提取心跳 `lease_heartbeat_at`，V6 定义模型尝试租约 `lease_expires_at`，V10 同时定义生成受理期限 `intake_deadline`、当前到期预约 `scheduled_deadline` 和附件活跃代次索引。见 [存储契约](../../implementation-plan/iteration-03/storage-contract.md)。用隔离空库验证外键、唯一索引、无二进制扫描、事件重放与裁剪，异常只计数和定位。并发用目标 PostgreSQL 多连接覆盖生成槽竞争、实际 attempt/消息关联、MQ 重投后的执行代次隔离、反馈绑定同时删除、同票据确认及绑定/清理竞争。见 [TASK-001 测试设计](../../test-cases/TASK-001-详细设计验证.md)。
