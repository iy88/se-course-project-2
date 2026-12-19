# I02 PostgreSQL 列与约束补充

本节固定前一版[表归属登记](domain-storage-registry.md)中仍欠缺的列级契约。只写规格和可复验的约束，不在共享 PR 预先运行或抢占各切片迁移。列默认 NOT NULL，标 `?` 的列可空。时间戳为 timestamptz；ID 是 PostgreSQL uuid。各域对自己的写入、约束与迁移负责。

## 01：目录与改名提案

分类与标签各用独立表 `course_category`、`course_tag`。两表列同形：`id uuid PK, name text, normalized_name text, status text, directory_revision bigint DEFAULT 0, proposed_for_course_id uuid?, sort_order int DEFAULT 0, updated_at timestamptz`。状态只允许 PROPOSED／ACTIVE／DISABLED；修订不小于零；PROPOSED 时必须记录提出课程，非 PROPOSED 不依赖该课程获得资格。规范化采用 [目录设计](../../detailed-design/key-designs/课程分类与公开发现.md) 约定，同一类型各自建部分唯一索引 `UNIQUE(normalized_name) WHERE status = 'ACTIVE'`。线上目录读路径只查 ACTIVE。已存在上线绑定时，拒绝停用的判断与状态写入同事务；不把历史行改成删除。

`course_category_rename_proposal` 与 `course_tag_rename_proposal` 分表：`content_id uuid FK, directory_id uuid FK, expected_directory_revision bigint, original_name text, proposed_name text, proposed_normalized_name text`；PK `(content_id,directory_id)`，目录 FK 指各自类型；非负修订。草稿更新在内容修订检查成功后全量更新本稿提案，冻结候选复制一份同形数据到候选 `content_id`，候选快照不可变。新建仍只用目录中的 PROPOSED 行，不进改名提案表。锁目录后比较修订与名称唯一性，拒绝时完整保留已上线内容与目录名称。

## 03：索引与模型事实

- `search_index_attempt` 延用登记键 `(kind,subject_id,candidate_id,publication_epoch,attempt)`；全部 UUID 身份中 kind 为 COURSE/MATERIAL，publication_epoch、attempt 为非负 bigint。候选输入摘要 `input_digest text`；`model_generation text?, vector_dimensions int?, index_scope text?, expected_document_count int?, actual_document_count int?, verification_digest text?, failure_code text?`。`started_at timestamptz?, finished_at timestamptz?`；`outcome text?` 为空表示尚无终态回执，有值只允许 PublicationPort.Outcome 已定义值。VERIFIED 要求模型、正维度、scope、校验摘要和两个非负且相等的数量。读当前尝试按候选五元组处理，写回用锁或条件更新拒绝迟到结果；精确 scope 不因归档而可复用。
- `search_vector_snapshot` 使用登记中的联合键，避免给同一冻结来源在同一代重复存向量。记录 `input_digest text, model_id text, vector_dimensions int, embedding vector, locator jsonb, created_at timestamptz`，CHECK `vector_dimensions > 0 AND vector_dims(embedding)=vector_dimensions`。定位 JSON 必含来源类别、来源版本、块标识，正文来源含节 ID 与范围，资料来源含文件 ID 与单位定位；不存短签 URL。检索只读 ES，PG 不建向量 ANN 索引；核验才允许 01/02 切活动指针。
- 模型调用扩展既有 `model_attempt`，不另造 I02 调用事实表。公共统计投影列：`call_id uuid UNIQUE, provider text, model text, operation text, purpose text, started_at timestamptz, outcome text, latency_ms bigint?, input_count int?, dimensions int?, tokens_in bigint?, tokens_out bigint?, total_tokens bigint?, provider_request_id text?, error_code text?, retry_of_call_id uuid?`。数值有报才入库，非空值不可负；Embedding／Rerank 的输出为空。逐请求排序索引 `(started_at DESC, call_id DESC)`，模型筛选索引 `(provider,model,started_at DESC,call_id DESC)`。统计聚合按 provider+model，不以单独 model 归并供应商；是否出站由已提交的尝试事实判定，不靠 HTTP 响应号是否存在。适用 ST-06/ST-07 既定口径，未知而非 0；正式的预算与一次性授权仍在同一条模型事实链路。03 另加内部列 `request_key text?`，只用于把重发的调用关联到首次调用，不属于统计投影，04 不读取。
- 个人预算在 `model_attempt` 记录账号、预算模式、计价版本元数据、预计和实际 credit、预算预留、授权及发送期限，供调用事实与账户预算在同事务收口。账户预留保存输入、输出、缓存命中费率快照，按授权时的费率折算 Token；credit 消耗精确到十二位小数。两个窗口分别按固定 168 小时和 5 小时计时。

## 04：个人可见学习记录

`learning_record` 为 04 投影：`event_id uuid PK, actor_id uuid, actor_role_snapshot text, object_type text, object_id uuid, occurred_at timestamptz, course_id uuid?, content_id uuid?, section_id uuid?`。课程／版本成对，节有值必含对应课程版本；无可信上下文的资料只进无课程记录。索引 `(actor_id,occurred_at DESC,event_id DESC)` 与 `(actor_id,course_id,occurred_at DESC,event_id DESC)`。按 `event_id` 幂等插入；与适用的资料回执、学生去重插入及计数更新同一事务。本人读只看自己的记录，不把教师／管理员历史计入学生人数；这张表不作为累计去重事实来源。

## 验证样例

- 同类目录正被两个候选启用或改名：同名只允许一方提交，失败方保留旧活动版本。
- 固定向量代的维度不匹配直接拒绝写入；旧核验和新尝试并发不能覆盖新 scope。
- 同名不同供应商的调用应分别生成两组；缺用量不补零；一笔真实重试有独立 callId。
- 同一访问事实重复回放只产生一个个人活动记录；个人记录读取不改变累计人数。

## 检索排名版本

03 负责 `public.search_index_revision`（迁移归并在 V32）。以 singleton=true 为单行主键，revision bigint 初值为 0。核验、退役、活动代切换及提供方通过 visibilityChanged 登记的资格变化随事务递增。版本只比较相等性，回滚不失效。
