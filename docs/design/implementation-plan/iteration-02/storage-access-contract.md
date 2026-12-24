# I02 访问事实与统计存储契约

适用 M-16、节资料打开及 `POST /learning/visits`。这是 I02 的物理归属与键约束，覆盖旧文档中把三类事实笼统放进 `access_event` 的描述。生产数据仍由各自切片实现迁移；此 PR 不运行迁移、不建线上表。

## 02：资料打开事实

`material_open_fact`，仅 02 建表与写入（V4），04 不查私表，仅通过 `LearningPorts.MaterialOpenFacts` 消费已提交记录。

| 列 | PostgreSQL 类型与约束 |
| --- | --- |
| event_id、visit_id、actor_id | uuid NOT NULL；event_id 为 PK；UNIQUE (actor_id, visit_id) |
| actor_role_snapshot、counts_as_student | varchar(16)、boolean NOT NULL；角色限定 STUDENT／TEACHER／ADMIN；counts_as_student 与事件时角色一致 |
| occurred_at | timestamptz NOT NULL；由服务端生成 |
| material_id、material_version_id、file_id | uuid NOT NULL；确认对象与版本及文件须匹配；本模块键引用本模块表 |
| source | varchar(16) NOT NULL；COURSE_PAGE／SECTION_PAGE／REFERENCE／DIRECT_LINK |
| course_id、content_id、section_id | uuid NULL；course/content 成对；section 必须有 course/content；服务端不能核实来源就全部为空 |
| feed_seq | bigint NOT NULL UNIQUE；只用于已提交事实的稳定顺序，不对外暴露 |
| reference_id | uuid NULL，正文引用来源关联具体引用 |
| target_digest | varchar(64) NOT NULL；区分同一 actor+visitId 的已授权请求目标；不含短签 URL 或凭据 |

写入要求：签发成功后提交事实，提交成功才返回 302。重放仍鉴权，同键同目标复用事实、异目标 409。302 计为资料访问，OSS 之后返回错误也不反冲；预取、管理预览、鉴权或签发失败不写。02 单独拥有 `material_open_feed_head(id smallint PK CHECK id=1, last_seq bigint NOT NULL CHECK >=0)`，初始 `(1,0)`。首次打开在短写事务的末尾以 `UPDATE ... RETURNING` 分配 `feed_seq` 后插入事实；同事务提交或回滚，已成功重放不分配。围绕排序行不做签发或网络调用。`readCommitted(cursor,limit)` 按 `feed_seq ASC` 查询大于游标的已提交事实；游标为不透明的最后一个序号，首次为零，空页不推进水位。04 在同一事务写入投影后才推进自身游标；晚提交不因较小的事件时间被漏掉。已提交事实与聚合不可在同一个模块重复写。

新访问事实和 statistics.material-open 的 Outbox 意图同事务写入。Worker 按 eventId 调用 findCommitted 并投影，幂等重放不重复插入。恢复扫描用 readCommitted 按页补齐，单条消息和扫描都先锁定检查点。空页不推进，非空页的游标缺失或未前进则失败。即使整页都已由消息投影，也须推进游标。

## 04：课程／节事实及投影

| V7 表 | 约束及用途 |
|---|---|
| learning_visit | event_id 为主键，account_id 与 visit_id 联合唯一。记录 course_id、content_id、可空 section_id、actor_role、counts_as_student 和 occurred_at。课程与节以 section_id 是否为空区分，正文 GET 和预取均不写入 |
| material_open_projection | event_id 为主键，含账号、学生计数标记、时间、资料、可选课程和节及来源。按逻辑资料和学生去重，不按版本重复计算 |
| material_open_projection_checkpoint | checkpoint_id 固定为 1，游标与本批投影在同一事务提交 |
| student_question_projection | event_id 主键，session_id 与 question_id 唯一，编辑和重新生成不重复计作新问题 |

统计以已提交事实和投影为依据，按学生标记和账号去重。历史记录不随外部对象级联删除。查询失败不得伪造零值。

## 验证场景

1. 同一个学生通过两个课程打开同一逻辑资料的两个版本：02 两条独立访问事实，04 的资料累计学生数只加一次。
2. 同一打开收到重复浏览器请求或重复消费：02 重签不新增事实，04 按事件去重；同键改目标拒绝。
3. 课程／节已预取但未确认展示：04 零事实；资料未签发时 02 零事实；都不碰对方的表。
4. 已提交资料事实随后才被消费，且恢复后重复投递：04 仍只投影一次，失败事务回滚投影和本批游标。
