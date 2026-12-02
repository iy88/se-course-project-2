# TASK-001 数据与表设计

D0 草案 0.2.0。表名、字段、键、约束、读写事务和迁移验证属于详细设计。袁尚峰负责问答、索引同步、模型调用、提问活动与 OSS 对象层。用户、课程／节、资料／资料版本、反馈分派、统计聚合和 Flyway 编号使用对应工作包契约。后文用 UUID 表示本包主键，外包标识类型沿用所属模块确认结果。时间使用 `timestamptz`，事件和修订号用 `bigint`，正文用 `text`，可演进的结构化元数据用经应用校验的 `jsonb`。D0 评审确认本设计，DDL、迁移脚本和索引后端按实现阶段和 Q-01 的结论落地。

## 问答、消息和 SSE

| 表 | 主字段 | 键、约束及访问路径 |
|---|---|---|
| `qa_session` | `id, owner_id, origin_type, origin_snapshot, course_id?, section_id?, material_version_id?, active_answer_id?, history_revision, stream_seq, last_activity_at, deleted_at?` | PK `id`；复合外键 `(id, active_answer_id)` 指向本会话回答；本人列表按 `(owner_id, last_activity_at DESC, id DESC)` 对未删除会话索引。入口快照保留提问时归属 |
| `qa_question_version` | `id, session_id, question_id, version_no, parent_answer_id?, prompt_markdown, created_at` | PK `id`，候选键 `(session_id,id)`，唯一 `(session_id,question_id,version_no)`；父回答允许空，复合外键保证同会话。版本只追加，编辑保持逻辑问题及原父节点；索引父回答 ID 便于查后代 |
| `qa_answer_version` | `id, session_id, question_version_id, version_no, state, failure_code?, created_at, ended_at?` | PK `id`，候选键 `(session_id,id)`，唯一 `(question_version_id,version_no)`；复合外键保证问题同会话。终态必须有结束时间。按 `question_version_id` 列出同级版本 |
| `qa_answer_part` | `id, answer_version_id, ordinal, kind, markdown` | 唯一 `(answer_version_id,ordinal)`；同一分段的类型固定，只有执行代次有效且回答进行中时可追加。终态冻结 |
| `qa_citation`、`qa_part_citation` | `citation_id, answer_version_id, material_id, material_version_id, title_snapshot, course_title_snapshot?, locator_snapshot?`；关联 `answer_version_id, part_id, citation_id` | 分段与引用通过复合键限制为同一回答。终态只把真正用于展示的引用挂到正文段 |
| `qa_answer_basis` | `answer_version_id, material_version_id` | 复合主键，保存本轮实际送入模型的依据版本集合，供前后轮比较 |
| `qa_generation` | `id, session_id, answer_version_id, request_id, payload_hash, state, lease_epoch, lease_until?, accepted_at, ended_at?` | 回答唯一；`(session_id,request_id)` 唯一。同会话 `QUEUED/RUNNING` 部分唯一索引；按队列状态、租约到期时间索引。接受请求与入队同事务 |
| `qa_stream_event` | `session_id, seq, event_type, answer_version_id?, payload, created_at` | 主键 `(session_id,seq)`；回答状态、分段追加与对应事件同事务，事件只用于在线衔接。短窗口裁剪，过期后用当前快照恢复；删除时清理含内容的事件 |
| `qa_question_activity` | `event_id, student_id, session_id, question_id, question_version_id, course_id?, section_id?, material_version_id?, occurred_at` | 唯一 `(session_id,question_id)`。普通新提问事务内创建，供 TASK-004 消费；去重、汇总和个人可见性规则沿其契约 |
| `qa_feedback_evidence` | `feedback_id, session_id, question_version_id, answer_version_id, retained_at` 及绑定的引用 ID 集合 | 问答负责受限证据投影，与反馈创建同事务锁会话，按反馈 ID 读取所需原文和版本。允许从旧会话树清理其余正文，保留证据所需节点或等价不可变快照 |
| `qa_llm_call`、`qa_llm_call_input`、`qa_llm_message` | 调用记录模型、状态、时间、可取得的 Token、请求标识和 `output_message_id?`；输入键 `(call_id,ordinal)` 指向不可变消息；消息含角色、正文与来源版本 | 每次实际尝试独立 `call_id`，按 `(model,started_at)` 统计。输入按实际发送顺序保存，可包含系统或检索上下文；受限读取与删除按 BR-50、BR-73。统计接口仅投影指标字段 |
| `qa_index_sync` | `material_id, source_revision, eligible_version_id?, state, attempt, next_retry_at?` | 当前资料 ID 主键；以归属模块提供的单调源修订或等价条件更新，保证旧任务无法发布过时版本。检索存储只定义 `material_version_id, chunk_id, ordinal, text, locator?, processing_version` 的逻辑结构，物理表、索引和参数待 Q-01 |

消息父链的跨表规则、根节点、关联一致性和合法状态转换由事务验证。外键在适用处阻止跨会话关联。新节点只指向已存在的父节点，父链接提交后冻结。会话与活动指针的循环外键用先插入空指针、后更新的写入顺序。生成任务按会话、生成、回答、证据的顺序加锁；取队列候选可先无锁读，再按统一顺序锁定并重检。过期任务恢复把短暂未确认的供应商发送结果记为不确定，避免再次自动派发。失败正文和对外摘要保留；完整模型上下文、调用内部字段及保留证据不进入普通 SSE。

## OSS 对象层

| 表 | 主字段 | 键、约束及访问路径 |
|---|---|---|
| `oss_object` | `id, bucket_alias, object_key, state, verified_size?, checksum_algorithm?, verified_checksum?, media_type?, confirmed_at?, deleted_at?` | `(bucket_alias,object_key)` 唯一，逻辑对象键不可复用。标记 `BOUND/CLEANUP_PENDING` 的操作使用同一行锁 |
| `oss_upload_ticket` | `id, object_id, issuer_id, draft_version_id, request_id, declared_size, media_type, declared_checksum, latest_signature_expiry, created_at` | 对象唯一；`(issuer_id,draft_version_id,request_id)` 唯一；按过期时间扫描。URL 不入库，从票据重新签发；续签与过期清理互斥 |
| `oss_cleanup_job` | `object_id, request_id, reason, state, attempt, next_retry_at, last_error_code?` | 每个对象一条清理执行记录；按状态及下次重试时间索引。只接收资料模块授权的清理意图或对象层确认的未绑定过期票据 |

资料版本的对象绑定由 TASK-003 设计，回执使用对象 ID 与核验信息，绑定及对象状态更新在同一事务。OSS 操作在数据库事务外，确认后重锁复核票据仍可使用，清理失败保留待处理状态。示例 `qa_session=s1` 的活动尾 `a2` 属于 `q1`，与失败版本 `a1` 同级；`c1` 绑定 `a1`，`c2` 绑定 `a2`。若反馈绑定 `a1`，切换到 `a2` 后仍读取 `a1`。资料草稿 `m9-v3` 绑定 `o1`，`o1` 的 OSS 对象键和上传票据独立于资料名。

## 迁移与验证

实现时由 TASK-002 提供 Flyway 目录和编号。先建会话、消息和对象基础表，再加循环引用与跨模块绑定约束；外包标识在所属契约确认后定型。用空库与旧应用兼容升级路径验证外键、唯一索引、事件裁剪、回退窗口。并发用目标 PostgreSQL 多连接覆盖生成抢占、租约回收、与反馈绑定同时删除、同票据确认及绑定／清理竞争。见 [TASK-001 测试设计](../../test-cases/TASK-001-详细设计验证.md)。
