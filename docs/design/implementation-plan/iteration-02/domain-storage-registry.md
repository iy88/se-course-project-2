# I02 领域表、向量投影与迁移所有权

本节将 [KD-01](../../detailed-design/key-designs/KD-01-课程组织审核与上线.md)、[KD-02](../../detailed-design/key-designs/KD-02-资料版本共享绑定与撤下.md)、[KD-03](../../detailed-design/key-designs/KD-03-资料提取检索资格与访问事件.md) 和本轮实施计划合在同一张所有权表。已有逐列表定义继续有效；本节只明确 I02 新增或跨切片有歧义的键与投影。没有列在某齐备契约里的约束不许由两个切片各提一份迁移。

| 切片 | 单独写入的表或投影 | 切片以外的读写边界 |
| --- | --- | --- |
| 01 | `course`、`course_content`、`course_chapter`、`course_section`、`course_binding`、`course_maintainer`、`course_maintainer_event`、`course_review_request`、`course_snapshot`、`course_snapshot_binding`、`course_maintenance_item`、`course_category`、`course_tag` 及课程自己的关联表 | 只以资料及逻辑文件 ID 调 02；01 独占课程上线指针。02 不跨写课程表，撤下时由 01 的事务端口更改 |
| 02 | `material`、`material_version`、`material_file`、`material_review`、`material_feedback_revision`、`material_takedown_request`、`material_change_log`、`material_extraction`、`material_extraction_block`、`material_extraction_image`、`material_extraction_block_image`、`material_open_fact` | 只通过 01 的课程端口和 04 的反馈范围端口；02 独占活动资料版本及提取快照。03 读冻结结果，不更新资料私表 |
| 03 | 索引候选／执行／核验、PG 向量快照、`model_attempt`、ES 投影 | 01/02 只发意图及应用核验结果；04 只读模型聚合／明细，不查 03 私表 |
| 账户预算 | `llm_quota_policy`、`llm_quota_policy_change`、`account_llm_quota_state`、`account_llm_quota_window`、`account_llm_budget_reservation`、`account_llm_quota_usage`、`account_llm_quota_reset_event` | 账户域拥有建表及写入，查询 Embedding 通过预算端口授权、结算和释放；固定 1 credit = 1,000,000 Embedding Token，无费率目录表 |
| 04 | `feedback`、`feedback_evidence`、`feedback_conclusion`、`feedback_dispute`、`feedback_assignment`、`feedback_transfer_request` 及[访问确认、回执和聚合](storage-access-contract.md) | 02 提供资料打开事实，04 单独投影；01、03 批查课程人数，不写聚合 |

既有 Outbox／执行回执、账号和平台对象层沿用共享模块的迁移，不拷贝到领域目录；调用公共写入端口不等同于获得表结构写权限。01/02/03/04 的迁移范围依次 V8–V19／V20–V31／V32–V43／V44–V55；跨切片物理 FK 如需要，只由共享文件负责人在 V56+ 登记，两端表均已存在再加。历史快照、证据和访问不能用跨域级联删除。

账户预算建表并入 V3，模型调用预算字段与索引并入 V32 的建表定义。该候选按空库重建执行完整 Flyway 迁移链。

## 内容、绑定与版本化的具体键

- `course_content` 延用 UUID 主键与稳定 `course_id`，草稿部分唯一 `UNIQUE(course_id) WHERE kind='DRAFT'`；`draft_revision bigint NOT NULL CHECK >= 0` 作条件更新。课的活动指针指内容行，不指可变草稿。章节与节都在内容版本内按稳定逻辑 ID 查，物理行 ID 不传作逻辑 ID。
- 分类标签为正式关系而不是 JSON：课程版本的 `category_id uuid NULL` 指 `course_category`，`course_content_tag(content_id uuid, tag_id uuid)` 联合主键且两列均 FK；可见筛选只从已上线内容和 ACTIVE 目录读。重命名提案的目标 ID 和预期目录修订继续随课程候选冻结，不直接改活动目录。
- 节正文 `body_markdown text` 归课程版本。节引用独立关系 `course_section_reference(content_id uuid, section_id uuid, reference_id uuid, logical_file_id uuid, display_mode text, ordinal int)`：主键 `(content_id, reference_id)`，通过 `(content_id, section_id)` 引用节，`(content_id, section_id, ordinal)` 唯一，显示类型 IMAGE/PDF/DOWNLOAD。由于资料版本可以轮替，正文标记永不保存物理 fileId 或 OSS 地址。来源资料的有效性留给资料解析端口，不做跨模块级联。
- 资料版本 `UNIQUE(material_id, version_no)`，每料最多一个 AVAILABLE，审核中与通过待发布共享单候选约束；原件确认后以 material/version/file/指纹串联提取和索引。文件替换不能回写旧版本的证据，活动版更新前旧 AVAILABLE 保持可读。
- 反馈证据以实际提交时能见的目标版本为准；反馈唯一键 `(submitter_id,evidence_fingerprint,type)` 不按阶段过滤。处理结果、异议、分派历史追加而非覆盖。课程和节证据包含 courseId 与 contentId，资料证据包含 materialId 与 materialVersionId；历史关联保留，撤下后只改变可访问资格。

## 03 的 PG 快照与 ES 映射

`search_index_attempt` 归 03，键 `(kind, subject_id, candidate_id, publication_epoch, attempt)`；`kind` 限 COURSE/MATERIAL。候选 ID 为课程内容或资料版本；`input_digest text`、`model_generation text`、`vector_dimensions int CHECK > 0`、`status text`、`index_scope text`、文档数量与核验摘要归该次执行。状态变化按当前 attempt 条件更新；终态回执记录不能由晚到消息覆盖。核验通过的执行另记 `projection_rules text`，即核验该 scope 时适用的投影规则版本；同一 attempt 因规则版本变化重建后，`projection_digest text?` 和 `projection_document_count int?` 保存最近一次核验的投影，回执优先给出它们，原始文档数量与核验摘要不改写。

`search_vector_snapshot` 归 03，唯一键 `(kind, subject_id, candidate_id, publication_epoch, model_generation, chunk_key)`；`chunk_key` 从冻结来源、逻辑对象和片序稳定导出。保存输入摘要、定位、模型 ID、维度和 pgvector `vector`。仅对已校验向量入库，维度须等于活动模型代配置；不用 PG ANN。重建同一安全快照可复用向量，不同模型代或切片输入不可混用。这里只定义共享判断与数据键；迁移应把正整数、唯一、版本约束实际落 SQL。

| ES 字段族 | 类型与使用 |
| --- | --- |
| scope、subjectId、candidateId、publicationEpoch、modelGeneration、chunkKey、kind | UUID／枚举／scope 用 keyword，发布代用 long；精确资格过滤及幂等文档键。build scope 固定到 attempt，清理按精确 scope |
| courseId、contentId、chapterId、sectionId、materialId、materialVersionId、fileId | 适用时为 keyword；资料结果反查当前有效节绑定，不在 ES 保存授权判定 |
| title、body、excerpt 来源 | title/body 为 text 用于 BM25；定位和原文范围只用于受授权证据投影，不存文件字节或短签 |
| embedding | dense_vector，维度同 `EMBEDDING_DIMENSIONS`、同模型代；kNN 和 BM25 均先缩到允许的版本和 scope。匿名不查私有节正文／资料投影 |

课程主指针由 01 执行、资料主指针由 02 执行；先核验 PG/ES 再切换，一处失败不发布新版本。ES 不承载最终权限或唯一活动资料版本。同一候选可以有多个尝试，但只有当前核验通过的 scope 可参与查询。

## 迁移与验证归属

表归属和主要关系不代表全部 DDL 已完成。[列级补充](domain-columns-contract.md) 与 [访问事实契约](storage-access-contract.md) 已收拢目录提案、模型与索引事实及学习游标。实际迁移仍须验证历史约束的兼容，并回归真实依赖。SQL 迁移、Java ORM、ES 程序配置均由各自实现切片落地，不从本文直接运行。

## 检索排名版本

03 负责 `public.search_index_revision`（迁移归并在 V32）。以 singleton=true 为单行主键，revision bigint 初值为 0。核验、退役、活动代切换及提供方通过 visibilityChanged 登记的资格变化随事务递增。版本只比较相等性，回滚不失效。
