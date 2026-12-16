# I02 访问事实与统计存储契约

适用 M-16、节资料打开及 `POST /learning/visits`。这是 I02 的物理归属与键约束，覆盖旧文档中把三类事实笼统放进 `access_event` 的描述。生产数据仍由各自切片实现迁移；此 PR 不运行迁移、不建线上表。

## 02：资料打开事实

`material_open_fact`，仅 02 建表与写入（V20–V31），04 不查私表，仅通过 `LearningPorts.MaterialOpenFacts` 消费已提交记录。

| 列 | PostgreSQL 类型与约束 |
| --- | --- |
| event_id、visit_id、actor_id | uuid NOT NULL；event_id 为 PK；UNIQUE (actor_id, visit_id) |
| actor_role_snapshot、counts_as_student | text、boolean NOT NULL；角色限定 STUDENT／TEACHER／ADMIN；counts_as_student 与事件时角色一致 |
| occurred_at | timestamptz NOT NULL；由服务端生成 |
| material_id、material_version_id、file_id | uuid NOT NULL；确认对象与版本及文件须匹配；本模块键引用本模块表 |
| source | text NOT NULL；COURSE_PAGE／SECTION_PAGE／REFERENCE／DIRECT_LINK |
| course_id、content_id、section_id | uuid NULL；course/content 成对；section 必须有 course/content；服务端不能核实来源就全部为空 |
| feed_seq | bigint NOT NULL UNIQUE；只用于已提交事实的稳定顺序，不对外暴露 |
| target_digest | text NOT NULL；区分同一 actor+visitId 的已授权请求目标；不含短签 URL 或凭据 |

写入要求：签发成功后提交事实，提交成功才返回 302。重放仍鉴权，同键同目标复用事实、异目标 409。302 计为资料访问，OSS 之后返回错误也不反冲；预取、管理预览、鉴权或签发失败不写。02 单独拥有 `material_open_feed_head(id smallint PK CHECK id=1, last_seq bigint NOT NULL CHECK >=0)`，初始 `(1,0)`。首次打开在短写事务的末尾以 `UPDATE ... RETURNING` 分配 `feed_seq` 后插入事实；同事务提交或回滚，已成功重放不分配。围绕排序行不做签发或网络调用。`readCommitted(cursor,limit)` 按 `feed_seq ASC` 查询大于游标的已提交事实；游标为不透明的最后一个序号，首次为零，空页不推进水位。04 在同一事务落回执与聚合后才推进自身游标；晚提交不因较小的事件时间被漏掉。已提交事实与聚合不可在同一个模块重复写。

资料模块插入新访问事实后，在同一事务内发布无载荷的 `LearningPorts.MaterialOpenWritten` 事件。幂等重放不发布事件。统计模块在事务提交后异步启动投影，事务回滚不触发投影。投影通过 `LearningPorts.MaterialOpenFacts.readCommitted` 读取已提交事实并持久化游标，定时轮询负责故障恢复。

## 04：课程／节事实及投影

| 表 | 关键字段与约束 | 写入方 |
| --- | --- | --- |
| learning_visit_fact | event_id uuid PK；actor_id、visit_id、course_id、content_id uuid NOT NULL；section_id uuid NULL；kind text CHECK COURSE／SECTION；COURSE 无 section，SECTION 必有 section；actor_role_snapshot text、counts_as_student boolean、occurred_at timestamptz；UNIQUE (actor_id, visit_id)，同键复核目标元组 | 04；仅成功的客户端确认，正文 GET／预取都不写 |
| learning_material_receipt | event_id uuid PK、processed_at timestamptz NOT NULL | 04；同一资料事件最多投影一次，与派生记录及计数同事务写入 |
| learning_student_access | object_type text CHECK COURSE／SECTION／MATERIAL、object_id uuid、actor_id uuid、first_accessed_at timestamptz，前三项为复合 PK；只有 counts_as_student=true 的事实进入 | 04；课程、节、资料使用各自的逻辑稳定 ID，资料不按版本或课程去重 |
| learning_access_counter | object_type、object_id 复合 PK；student_count bigint NOT NULL CHECK >=0、updated_at timestamptz NOT NULL | 04；只有新去重行插入成功才递增，与去重记录同事务；不是访问总次数 |

外部对象 ID 先按领域端口验证，不用跨模块级联删除历史。跨模块物理 FK 若需加入，另登记 V56+，不能让 02 与 04 分别改同表。个人学习记录和总访问量的查询不以去重表替代原事实；访问失败不伪造零值。

## 验证场景

1. 同一个学生通过两个课程打开同一逻辑资料的两个版本：02 两条独立访问事实，04 的资料累计学生数只加一次。
2. 同一打开收到重复浏览器请求或重复消费：02 重签不新增事实，04 回执不重复计数；同键改目标拒绝。
3. 课程／节已预取但未确认展示：04 零事实；资料未签发时 02 零事实；都不碰对方的表。
4. 已提交资料事实随后才被消费，且恢复后重复投递：04 仍只投影一次，失败事务回滚回执与计数。
