# I03 PostgreSQL、索引与对象归属

以 [D0 数据表](../../detailed-design/key-designs/TASK-001-数据与表设计.md) 与 I02 实际迁移为输入。当前 main V32 已有 search_active_scope/search_vector_snapshot/model_attempt，V20 有 material_extraction_block 及对象，V45 反馈、V47 通知；以 #114 合并后的 V3／V20／V32 为已实现基线。不要创建 D0 旧 qa_index_*、qa_embedding_generation 或第二 model_attempt。无生产兼容要求；允许在同一责任内合并无必要拆分 SQL；不写兼容双读/双写，不删除 seed。

## Flyway 预留（从最终 I02 最大版本复核后登记，以下候选号不提前写空迁移）

01 V60–69；02 V70–79；03 V80–89；04 V90–99；跨切片 FK V100+ 由 03 统一登记，先目标表后引用。若 I02 实际占用重新统一分配。各自迁移独立可执行、跨域引用先 UUID + 本域校验，在最终共享基线/合流加 FK；不得用跨模块外键的缺失绕过业务资格。最终清库执行完整候选，核对 Flyway validate。数据表下列未标 ? 必填，UUID PK、timestamptz、bigint 非负序号、text 非空业务枚举 CHECK、JSONB 结构由同源 fixture 验证；credits 账目用 numeric 精确非负（沿用 I02 的 numeric(38,12)），窗口 settled 可超额。所有 ID 由服务端生成，除 requestId 由调用方提供。历史正文保留与删除访问隔离。

| owner | 表 | 列与约束/索引 |
|---|---|---|
| 01 | qa_session | id PK,owner_id,origin_type,origin_snapshot jsonb,course_id?,section_id?,material_version_id?,active_answer_id?,history_revision default 0,last_message_delete_revision default 0,stream_seq default 0,last_activity_at,archived_at?,archive_reason?,deleted_at?；归档原因时间成对；owner/last_activity_at desc/id desc partial 未删 |
| 01 | qa_question_version | id PK,session_id,question_id,version_no int >0,parent_answer_id?,prompt_markdown,created_at,deleted_at?；unique(session_id,id),(session_id,question_id,version_no)，parent index |
| 01 | qa_answer_version | id PK,session_id,question_version_id,version_no int>0,state,failure_code?,created_at,ended_at?,deleted_at?；unique(session_id,id),(question_version_id,version_no)，终态必须 ended_at，失败有 code；父复合 FK 同 session，循环 active FK 后置 |
| 01 | qa_question_attachment | session_id,question_version_id,attachment_id,ordinal int>=0；PK(question_version_id,ordinal)，unique(question_version_id,attachment_id)；复合 FK 同会话附件 |
| 01 | qa_question_activity | event_id PK,actor_id,actor_role_snapshot,counts_as_student,session_id,question_id,question_version_id,course_id?,section_id?,material_version_id?,occurred_at；unique(session_id,question_id)，occurred_at 统计索引 |
| 01 | qa_feedback_evidence | feedback_id PK,session_id,question_version_id,answer_version_id,retained_at, citation_ids jsonb；精确版本，反馈删除/消息删除不级联物理删证据 |
| 02 | qa_attachment | id PK,session_id,object_id unique,filename,media_type,size_bytes bigint>0,stored_at,expires_at,object_missing_at?；unique(session_id,id)，expires_at>stored_at；对象用途独立 |
| 02 | qa_attachment_upload | id PK,session_id,issuer_id,request_id,object_id unique,declared_size,media_type,checksum_algorithm,checksum,latest_signature_expiry,created_at,confirmed_attachment_id?；unique(issuer_id,session_id,request_id)，规格 hash 防冲突；不存 URL |
| 02 | qa_attachment_object | id PK,immutable_key unique,media_type,size_bytes?,checksum?,state,created_at；私有问答桶，状态与确认原子；签名不存 |
| 03 | qa_generation | id PK,session_id,answer_version_id unique,request_id,payload_hash,state,stage,stage_revision,active_model_task_id?,stream_attempt_id?,stream_producer_execution_epoch?,committed_batch_no default 0,generation_deadline,accepted_at,ended_at?,dispatch_no,execution_epoch,execution_deadline?；unique(session_id,request_id)，partial unique(session_id) where state in QUEUED/RUNNING；终态有结束时间 |
| 03 | qa_generation_context | session_id,generation_id,ordinal,question_version_id?,answer_version_id?；PK(generation_id,ordinal)，恰一版本，复合 FK 同 session；不可变 |
| 03 | qa_answer_part | id PK,answer_version_id,ordinal,kind,markdown；unique(answer_version_id,ordinal)，kind 固定；只在活动有效生成追加 |
| 03 | qa_citation / qa_part_citation | citation_id PK,answer_version_id,material_id,material_version_id,material_file_id,title_snapshot,file_name_snapshot,course_title_snapshot?,locator_snapshot jsonb；part 关联 PK(part_id,citation_id)，复合键同回答；终态仅实际使用证据 |
| 03 | qa_answer_basis | PK(answer_version_id,material_version_id)，实际出站来源版本，按前后成功回答比较；临时附件版本依赖从已绑定附件与实际调用记录取 |
| 03 | qa_stream_event | session_id,seq,event_type,answer_version_id?,payload jsonb,created_at；PK(session_id,seq)，created_at 清理索引；只裁连续过期前缀，不重用 seq；通过 01 nextStreamSeqInTx 唯一推进 session.stream_seq |
| 03 | qa_stream_batch | generation_id,attempt_id,producer_execution_epoch,batch_no,payload_hash,committed_at；PK(generation_id,attempt_id,batch_no)，重复 hash 相同 no-op，异 hash 冲突；水位连续 |
| 03 | model_task | id PK,caller,request_id,business_ref,operation,stage,provider,model,state,deadline,dispatch_no,execution_epoch,execution_deadline?,result_ref?,created_at,ended_at?,payload_hash；unique(caller,request_id)；任务状态按 D0 |
| 03 | model_task_item | id PK,task_id,ordinal,input_ref,state,attempt_count,result_ref?,failure_code?；unique(task_id,ordinal)，成功项不重发 |
| 03 | model_attempt（已有） | 保留 V32 列，扩 task_id?,item_id?,answer_version_id?,sent_at?,ended_at?,cache_hit_input_tokens?,execution_epoch?；purpose 扩 QA_*，区分 PREPARED/未确认发送/确认发送；复用 account_id、pricing_version、authorized_at、estimated_cost、actual_cost、budget_reservation_id 与 send_before，call_id 即 attemptId 唯一账目键 |
| 03 | model_completion_receipt | generation_id,task_id,attempt_id,producer_execution_epoch,final_batch_no,created_at；task_id PK，凭证不可变；只在最终水位确认后写 |
| 03 | qa_llm_message / qa_llm_call_input | message_id PK,role,authorized_text_or_ref,source_refs jsonb；call_id,ordinal,message_id，PK(call_id,ordinal)；只保存允许的实际出站追溯内容，禁止凭据/签名/原始媒体字节，统计不读正文 |
| 04 | 现有 I02 预算表 | 复用 llm_quota_policy、llm_quota_policy_change、account_llm_quota_state、account_llm_quota_window、account_llm_budget_reservation、account_llm_quota_usage、account_llm_quota_reset_event；不重建；补管理、审计、缺列、索引，reservation attempt 唯一；策略单例，账号状态 PK，窗类型/epoch/limit 快照，旧窗不删未结预留 |
| 04 | feedback / notification / statistics 既有表 | 扩 target 枚举、证据引用、提问统计投影及去重回执（event_id unique），通知使用现有 registration/outbox；不另建问答反馈/通知账本 |

跨域外键与删除：QA generation/context/part/citation/stream 引用 01 版本，01 attachment binding 引 02，证据绑定 feedback 引 04；后置复合 FK 核对同会话，软删除绝不级联物理删。Account/model attempt 跨模块账本可用 call_id FK 后置（以 I02 实际列为准）。唯一写入与锁序见 cross-slice。

## 索引与对象

I02 已有 SearchIndex Hit(documentId,chunkId,score)；search_vector_snapshot PK(kind,subject_id,candidate_id,publication_epoch,model_generation,chunk_key) 有 text_content/locator/projection_document；03 用当前 search_active_scope 同键回读原文及定位，先验 active scope 和当前资料资格；不使用课程聚合结果/搜索排名缓存作为 RAG 证据，不新建向量/全文库。当前 MaterialPorts.Block 仅有 blockId/fileId/ordinal/unitRef/text，未声明文档派生图关系；02 先核对最终 I02 是否已具备派生图及冻结关系。如缺，补 material_extraction_image（version/file/extraction_attempt/derivative_id/object_ref/locator/media_type，复合唯一）及 block-image 关联（同 file/version/attempt），03 只补 search snapshot 的图关联 locator 或同 scope 关系，纳入现有 manifest digest、失效/重建，不重做索引。未确认图文能力不能标已交付。附件不入 ES；私有 OSS 桶生命周期清理，应用 expires_at 为访问硬截止，确认缺失保留元数据；OSS 超时不是 EXPIRED。对象 key 不传浏览器业务 DTO/MQ/Redis，不跨桶。
