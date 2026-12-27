# I03 PostgreSQL、索引与对象归属

以 [D0 数据表](../../detailed-design/key-designs/TASK-001-数据与表设计.md) 与迁移源码为准。数据库按所选发布包的版本顺序执行全部迁移，执行租约与投递状态由各模块直接建表定义。引用直接归属回答版本，不恢复已废弃的段落表和事件。

## 迁移清单

下表列出当前[迁移目录](../../../../backend/database-migrations/src/main/resources/db/migration)中的脚本。验收时以所选发布包实际包含的脚本为准。

| 文件 | 范围 |
|---|---|
| `V1__shared_baseline.sql` | 共享异步运行状态、Outbox 及其全局和分路由到期索引、消费回执、死信回执 |
| `V2__account_baseline.sql` | 账号、会话守卫/撤销、邀请/资格/安全、验证码投递结果 `delivery_outcome`、额度策略/窗口/状态/预留/用量/reset event/幂等命令、`pg_trgm` 与 `account_llm_quota_consumption` 视图 |
| `V3__course_baseline.sql` | 课程、章节节、资料绑定、审核/维护/发布快照 |
| `V4__material_baseline.sql` | 资料版本、对象、上传票、文件、审核、提取块/图像、提取心跳 `lease_heartbeat_at`、撤下与打开事实 |
| `V5__search_baseline.sql` | 索引尝试/重试/退休、活动范围、Embedding 代、向量快照（含 `vector` 扩展）与索引 revision 触发器 |
| `V6__model_baseline.sql` | 模型限流首次初始化记录 `model_admission_bootstrap`、`model_task`、`model_task_item`、`model_attempt` 和执行租约 `lease_expires_at`、`model_completion_receipt` 及不可变触发器 |
| `V7__statistics_baseline.sql` | 学习访问（含练习记录入口 `practice_title`）、资料打开投影/检查点、`student_question_projection` |
| `V8__feedback_baseline.sql` | 反馈主表（含 QA 引用数组与 `feedback_qa_scope` CHECK）、相关材料、事件、转办请求 |
| `V9__notification_baseline.sql` | 通知 Outbox 与通知 |
| `V10__qa_baseline.sql` | `qa_answer_version.course_evidence` 记录生成时使用的课程片段标识，允许 SQL 空值或 JSON 数组。QA 会话（`generated_title` 与同会话的 `title_question_id` 成对写入）、首轮标题任务（`qa_title_task` 按生成 ID 去重）/问题/回答/活动、反馈证据、生成与上下文、受理期限 `intake_deadline`、到期预约 `scheduled_deadline`、附件及提取心跳 `lease_heartbeat_at` 和活跃代次索引、现行引用 `qa_citation` 与依据 `qa_answer_basis`、流事件/批次、模型阶段、`qa_llm_message`/`qa_llm_call`/输入与对象引用、跨切片守卫 |
| `V11__semantic_projections.sql` | 课程语料、学习索引、推荐与网络投影、活动网络算法及三族 K、异步任务及回执 |
| `V12__maintenance_redrive.sql` | 维护角色专用的索引清理重投函数和轮次审计表 |
| `V13__recovery_ledger.sql` | 业务事务回执、待确认索引、检查点清单和数据库实例标识 |
| `V14__course_practice.sql` | 课程版本下的课程练习和小节练习，按位置唯一 |
| `V15__practice_attempt.sql` | 本人每次作答的版本、选择和判题记录 |
| `V16__learning_favorites.sql` | 课程收藏与练习收藏，按账号及逻辑目标去重 |
| `V17__mistake_notebook.sql` | 错题快照、原作答和题号 |

## 现行存储契约

- **唯一原文**：`qa_llm_message` 实际列为 `message_id, role, message_status, content, thinking, source, source_version_id, answer_version_id, created_at, updated_at, sealed_at`；`role` 为 SYSTEM/USER/ASSISTANT，`message_status` 为 PREPARING/STREAMING/COMPLETED/FAILED/UNKNOWN，`source` 为 SYSTEM_TEMPLATE/APPLICATION_CONTEXT/QUESTION_VERSION/ANSWER_VERSION/PLAN_OUTPUT/ASSISTANT_OUTPUT/EFFECTIVE_INPUT。每回答至多一条原文消息由部分唯一索引 `qa_llm_message_answer_version`（`answer_version_id IS NOT NULL`）约束；`qa_llm_text_is_trace_safe` 约束 content/thinking；CHECK 覆盖来源配对、ASSISTANT thinking、非空 thinking、sealed/status 配对与 COMPLETED 必须有内容或思考；`qa_llm_message_guard` 禁止改写/删除已封存消息，并强制 content/thinking 仅追加、状态合法推进与 updated_at 不回退。回答原文和思考只存在该表，`qa_answer_version` 不存正文副本，缺失思考为 NULL、不得造空串。
- **回答、会话与活动**：`qa_session` 保存入口来源及 CHECK、归档配对、历史/删除/流序号非负；`(id, active_answer_id)` 延迟复合 FK 指向回答，问题父回答复合 FK `qa_question_parent_answer_fk` 使用 RESTRICT；问题/回答/活动均按会话复合归属，活动保持 `(session_id, question_id)` 唯一。`qa_question_attachment` 以 `(question_version_id, ordinal)` 为 PK、`(question_version_id, attachment_id)` 唯一，并用 `(session_id, attachment_id)` 复合外键关联同会话的已确认附件。
- **调用与对象引用**：`qa_llm_call` 保存业务阶段、调用/输出状态、输出消息与时间，`call_id` 以延迟 FK 绑定唯一实际 `model_attempt(call_id)`，`output_message_id` 以延迟 FK/唯一约束绑定 `qa_llm_message`；`qa_llm_call_guard` 与 `qa_llm_call_output_guard` 强制身份/输出不可变、合法状态推进、仅已发送调用可绑定输出、GENERATE 输出必须匹配回答版本且 COMPLETE 必须为已封存完成消息；`qa_llm_call_trace` 视图联接 `model_attempt` 提供调用事实，不在 call 表复制正文。`qa_llm_call_input` 主键 `(call_id, ordinal)`，ordinal 为 0-based `>= 0`，并约束 `(call_id, message_id)` 与 `(call_id, ordinal, message_id)` 唯一；`qa_llm_call_input_object` 主键 `(call_id, input_ordinal, object_ordinal)`，通过复合 FK 归属输入消息，domain-pair CHECK 区分附件/资料对象，`qa_llm_call_input_object_guard` 核验消息存在、content_offset 在正文长度内、资料文件/版本归属及附件原件匹配。对象表只存 UUID 元数据，不设到附件/资料对象的存活外键，不存字节、对象键、签名或向量。
- **引用与依据**：`qa_citation` 直接以 `answer_version_id` 归属回答，`(answer_version_id, citation_id)` 唯一，`(answer_version_id, ordinal)` 唯一；`ordinal` 非空且 `>= 0`，对外转换为 1-based 编号并允许稀疏，`locator_snapshot` 必须为 JSON 数组或对象；快照只存展示标题/文件名/课程名与定位，不存对象键/URL，打开仍实时鉴权。`qa_answer_basis` 主键 `(answer_version_id, material_version_id)`，`material_id` 非空，记录实际送入依据（含未引用证据）。引用与依据均以外键关联回答，资料标识以冻结值保留，资料撤下或对象清理后仍可追溯。
- **生成与流**：`qa_generation` 以 `unique(session_id, request_id)`、`unique(id, session_id)`、单活动 partial unique、终态/截止/选项 CHECK 约束；`(session_id, question_version_id, answer_version_id)` 延迟复合外键保证生成绑定的回答属于该会话和问题。写入方显式提供冻结请求、有效选项和配置指纹，请求可省略的选项由业务层解析。`qa_generation.stream_attempt_id` 与 `stream_producer_execution_epoch` 成对，是逻辑流尝试 UUID，不是 `model_attempt.call_id`，**禁止建立到 `model_attempt` 的外键**。`qa_generation_context` 以 `(generation_id, ordinal)` 为 PK，问题/回答版本复合 FK 与恰一版本 CHECK 保证归属。`qa_stream_event` 以 `(session_id, seq)` 为 PK，payload 必须为 JSON 对象，`qa_stream_event_delta_contract` 要求 delta 恰有三个字符串字段，`answerVersionId` 等于绑定回答版本，`channel` 为 CONTENT 或 THINKING，`textAppend` 非空。外键保证事件会话存在及所绑定回答同会话。`qa_stream_batch` 以 `(generation_id, attempt_id, batch_no)` 为 PK，`batch_no`/`producer_execution_epoch` 下限与非空 hash 约束，FK 关联生成，延迟守卫在写入批次时核对逻辑流尝试及执行代次，换代后保留已提交批次。`qa_stream_batch.attempt_id` 不建到 `model_attempt` 的 FK。
- **模型与回执**：`model_task`/`model_task_item` 保持请求唯一、子项有序唯一与状态/截止约束；`model_attempt` 已含 `model_attempt_task_fk`、`model_attempt_task_item_fk`、`model_attempt_retry_fk` 与 `model_attempt_task_item_pair`、outbound_state/费率/缓存命中/execution_epoch CHECK，长期只保留元数据。`model_completion_receipt` 以 `task_id` 为主键并有到 `model_task` 的 FK、`(generation_id, attempt_id)` 唯一与不可变触发器，`model_completion_receipt` 可独立于 QA 保留，有关联生成时由 `model_completion_receipt_stream_guard` 核验逻辑流尝试及执行代次。`model_completion_receipt.attempt_id` 不绑 `model_attempt`。流式生成出站前以已领取的阶段任务和子项 ID 登记 `model_task`、`model_task_item`，与实际调用和额度授权一同提交。成功结算时一并完成任务、子项与回执。`qa_generation_model_stage` 仅有到 `qa_generation` 的 FK、阶段/路由配对/终态结果/失败码 CHECK 与 `result_payload` 对象 CHECK，终态清理其临时向量/候选/得分，不存原文/图像。
- **衍生图的发布和清理** 由对象行锁串行化。正式资料在 V4 记录暂存提取 ID、代次和到期时间，问答附件在 V10 记录提取代次、写入是否结束及待重查时间。仅本次提取的 `STAGED` 对象可发布，清理领取后转入 `CLEANUP_CLAIMED`。清理跳过租约有效的提取代次。两类对象均在发送 PUT 前记录写入未决，收到确认后才清除。写入结果未知时，首次 DELETE 后仍按 `delete_retry_at` 复查并重新清理，避免进程退出后迟到的字节长期遗留。
- **附件与提取**：`qa_attachment_object` 冻结不可变键唯一/状态；`qa_attachment` 和 `qa_attachment_upload` 均通过外键关联会话。`qa_attachment` 的 `object_id` 唯一 FK 对象并保留 `(session_id, id)` 候选键与 `expires_at > stored_at` CHECK。OSS 未给出期限时 `expires_at` 为空，`revoked` 单独记录主动撤销；`qa_attachment_upload` 以 `(issuer_id, session_id, request_id)` 唯一，`object_id` FK 对象，`(session_id, confirmed_attachment_id)` 复合 FK 核验同会话确认且签名仅存截止期；`qa_attachment_extraction`/`qa_attachment_text_segment`/`qa_attachment_image` 以级联 FK 归属提取与对象，图像/文本有 ordinal 唯一。提取缓存可删，不删调用原文/历史消息/引用/反馈证据。
- **反馈与统计**：`qa_feedback_evidence` 以 `feedback_id` 为主键，复合 FK 关联同会话、同问题的真实回答。`citation_ids` 为 JSON 字符串数组，延迟守卫逐项核验真实引用属于绑定回答，并保护已绑定引用的归属。V8 `feedback` 以 `feedback_qa_scope` CHECK 冻结 QA 目标、数组非空/无 NULL 与回答/引用目标配对，反馈投影可独立保留，QA 记录存在时 `feedback_qa_scope_guard` 核验问题/回答配对、引用及资料归属。反馈与统计均只存投影字段。`student_question_projection` 可从已受理消息写入。QA 活动存在时，AFTER 守卫核验已写入投影的 event/session/question 对应，幂等冲突跳过时保留已有行。
- **账户额度（V2）**：保留 `pg_trgm`、`llm_quota_policy`/`account_llm_quota_window`/`account_llm_quota_state`、`account_llm_budget_reservation` 进度列与最近结算索引、`account_llm_quota_usage`、`account_llm_quota_reset_event` 的 scope/epoch/positive CHECK、`account_llm_quota_command` 摘要/响应 CHECK 与 `account_llm_quota_consumption` 视图。D7 不增第二账本；无状态行查询投影 `accountResetEpoch=1` 且不插行；不得用 `row_version` 作为选择基线。

## 无二进制与对象引用规则

所有现行/新增表禁止新增 `bytea`、`blob`、`oid`、SDK 序列化请求列、对象签名字符串或 data URI 列。`qa_llm_message` 只存角色、状态、原文 content、可空 thinking、来源与回答版本关联；`qa_llm_call_input_object` 只存有序对象引用元数据（domain、objectId、输入/对象序号、内容偏移及来源标识），不存 media_type/size/checksum 等未落地列，也不以存活外键强制对象长期存在。按 D4，对象引用不授予存活保证；对象 ID 来源固定为临时原件 `qa_attachment.object_id`、临时图像 `qa_attachment_image.object_id`、正式图像 `MaterialSourcePorts.EvidenceImage.objectId()`，不存 `immutable_key`/对象键/临时签名。提取缓存与实际调用文本/消息原文分开，前者可清理、后者保留。

## 只读诊断（当前基线）

`qa_integrity_inventory.sql` 与 `qa_read_only_consistency.sql` 仅执行 SELECT：

- 预检覆盖问题父回答、附件确认/会话归属、生成与上下文归属、现行引用/依据、唯一原文消息/调用绑定/封存、流事件仅现行 delta 契约、逻辑流 attempt 批次与完成回执、模型 task/item/retry、反馈证据/反馈 QA scope、统计投影对应及额度 reset event；所有违规计数应为 0。
- 一致性覆盖未验证约束计数、原文/调用/输入/对象引用/流/回执/引用/依据/反馈/生成/附件/bytea 等，并输出约束校验清单与现行 `qa_llm_message`/`qa_citation`/`qa_answer_basis`/`qa_feedback_evidence` 只读行数统计；违规计数应为 0。
- 两个脚本只返回计数、约束名/主键定位，不输出正文、对象键、签名或配置值；不统计旧格式或旧数据，不自动删除/改写任何行。

## 空库执行与验收边界

1. 在空库顺序执行所选发布包的全部迁移。逐项核对 Flyway 历史中的版本号与脚本名，确保与发布包清单一致且全部成功。核验 Hibernate 结构、两份只读诊断及重复启动幂等。
2. 开发阶段将网络算法、课程和跨课节的 K 并入 V11，随后又在 V1 调整 Outbox 路由索引。已执行这些改动前的 V1、V2、V4、V6、V10 或 V11 的开发库可能有校验和差异，基线验证使用独立空库。不得修改 Flyway 历史绕过校验。
3. `QaKContractMigrationTest` 核对脚本版本、模块归属及约束，`QaKContractMigrationIT` 验证空库建表、Outbox 路由索引、租约字段、附件活跃代次索引、邮件状态约束、问答与额度守卫。正式发布前仍须独立登记证据。
