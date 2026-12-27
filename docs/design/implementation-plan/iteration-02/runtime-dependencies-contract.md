# I02 持久化依赖与消息契约

本节仅约束 I02。公共启动、V1 Outbox／回执、`MessageEnvelope` 与 [公共运行时](../../detailed-design/interfaces/公共运行时.md) 继续作为唯一信封和投递协议。新增业务表不并入框架模块。不新增问答流式会话或问答 Redis 键。

## RabbitMQ

沿用已部署 vhost、`project2.task` Direct、`project2.event` Topic、`project2.dead` Direct。三条索引任务使用[Q-03](../../decisions/questions/Q-03-索引消息负载格式与投递交接.md) 固定键，其他任务键 `queueGroup.shard`，事件键 `eventType.subscriber.shard`。分片以业务 UUID 规范字符串的 UTF-8 SHA-256 前四字节无符号值对实际分片数取模；同一工作重放保留登记时的精确路由。每条消息只传冻结数据的引用（`payloadRef`）和运行时信封，不传正文、向量、OSS Key、签名 URL 或密钥。

| 队列组 | 业务键／提供与消费 | 冻结业务负载 |
| --- | --- | --- |
| `material.extract` | 资料版本 ID；02 登记、02 执行 | materialId、materialVersionId、fileId、fileSetFingerprint、extractionAttempt；写回校验仍是同一版本、文件和代次 |
| `material.repair`（仅现有资料设计所需派生修复） | 资料版本 ID；02 登记、02 执行 | 上述提取身份＋要修复的派生定位；修复新一轮不能写旧结果 |
| `course.search` | 01 登记并发布，03 执行 | COURSE 平铺写入负载 |
| `qa.index.write` | 02 登记并发布，03 执行 | MATERIAL 平铺写入负载 |
| `qa.index.cleanup` | 01/02 登记，02 发布，03 执行 | COURSE 或 MATERIAL 精确 scope 退役负载 |
| `notification.inbox`、`oss.cleanup` | 已有通知意图／对象清理请求 ID | 复用各自模块已定义负载；I02 不自建通知信封，也不让索引 worker 执行 OSS 清理 |

资料索引不得发送到 `course.search`。课程和资料退役均投递到 `qa.index.cleanup`及精确 scope，不按 courseId 删整课索引；独立的全库重建沿用已有恢复设计，本契约不增加新的操作者入口。多阶段写回以当前 attempt、来源指纹及恢复代次条件更新；ACK 只在业务状态／下一 Outbox／回执提交后发送。重复或失效投递不改变活动指针。暂态错误由现有延迟 Outbox 处理，不即时无限 requeue。测试替身断言入队引用及顺序，不用进程内数组声称验证了真实 broker ACK。

## Redis

Redis 每个查询范围使用一个排名键 `<namespace>:search:ranking:v2:{<范围摘要>}`，原子保存有界排名、模型代和 PostgreSQL 索引修订号。每次请求从 PostgreSQL 读取当前版本，Redis 不设全局版本键。用单键 Lua 原子比较修订号及模型代，匹配时返回排名并将 TTL 重置为 300 秒；未命中或版本不符时不续期，重新召回、复核后回填。匿名与登录分键。

冷未命中时，同一排名指纹跨修订号及模型代共用同槽租约键 `<namespace>:search:ranking:v2:{<范围摘要>}:build`（TTL 300 秒，值为随机所有者，不含账号身份）。仅取得租约的调用者二次核对排名后出站建榜并发布；其余调用者有界等待（每 25 毫秒检查，至多 2 秒）已发布排名并复用，等待超时不自行建榜。持有者无论成功或失败（含个人预算拒绝）都须按所有者比较释放租约，使其他合格调用者可重新争用；比较与释放避免过期或旧所有者误删新租约。Redis 故障仍返回搜索 500，不绕过缓存建榜。

- 不为 I02 新建课程、资料资格、草稿、访问统计、读者缓存或 ES 活动指针键；权威数据留在 PostgreSQL。相邻节预取仍是浏览器当前标签内存；会话结束清掉，不进 Redis、IndexedDB 或 service worker。
- 账号会话／登录与已有请求限制沿用 I01。业务端读、管理端审核和资料打开均复用既有会话与角色解析，不另增 key 或延长既有 TTL。
### Embedding 供应商准入

03 的模型适配层唯一持有此边界，搜索与索引共用，不按学生、用途或实例分桶。工作区与部署地域共同决定供应商配额边界；同一实际共享配额的实例必须用同一个稳定 `EMBEDDING_QUOTA_GROUP`，组名不含 AK、工作区密钥或 URL。开发与生产样例分别使用 `dev` 和 `prod` 配额组。两份样例均为每分钟 6,000 次请求、500 万 UTF-8 输入字节和最多 16 个在途请求，使用前按实际配额核准。`EMBEDDING_CALL_TIMEOUT_MS=10000` 是样例中的显式请求截止时间。正式启动要求提供全部模型和准入配置，缺失、空白或非法值使启动失败。

应用已经存在活动模型代时，查询和日常索引均使用 PostgreSQL 当前活动代保存的模型、维度及 ES 索引名。修改模型或维度配置只声明候选代；首次建立索引时才用配置初始化首个活动代。新代只有在全库构建并核验完成、正式切换提交后才进入查询。


| 配置项（后端 .env） | 约束 |
| --- | --- |
| `EMBEDDING_QUOTA_GROUP` | 非空，[a-z0-9_.-]，最长 64；同一有意共享的配额组采用相同值 |
| `EMBEDDING_REQUESTS_PER_MINUTE` / `EMBEDDING_INPUT_UNITS_PER_MINUTE` / `EMBEDDING_MAX_IN_FLIGHT` | 正整数；按真实环境供应商与运维配额填写，不在业务代码里兜默认值 |
| `EMBEDDING_SEND_WINDOW_MS` | 从许可发放到发送确认的最长毫秒数，正整数，样例为 5,000 |
| `EMBEDDING_CALL_TIMEOUT_MS` | 整次出站墙钟硬超时，正整数且至多 60,000；超时后不保留发送通道，未确认的出站不得原样重发 |

`P` 为现有 `REDIS_NAMESPACE`；一组使用三个同槽键 `P:{embedding:<group>}:budget`、`P:{embedding:<group>}:inflight` 和 `P:{embedding:<group>}:continuity`。预算键为 Hash，字段 `minute`、`requests`、`units`；以 Redis 服务端 TIME 的 UTC 整分钟编号做固定窗，窗换时原子归零，TTL 为当窗剩余时间加 60 秒。并发键为 sorted set，成员为许可 UUID，score 为到期毫秒；取得与归还按许可 UUID 幂等，key TTL 不早于最后一个有效许可的到期。连续性键为无 TTL 的 Hash，字段 `version`、`runId`、`quarantineUntil`、`budgetUntil`、`inflightUntil`、`activeCount`、`activeUntil`，记录 Redis 服务端 `run_id`、预算与并发键的预期自然到期时间、活跃许可数量和最晚到期时间以及同组共享的隔离屏障。每次申请在一个原子操作中先校验连续性与三项限额，再清理过期许可、扣本窗预算并占一个并发席位；任何一项不足都不增加计数或创建许可。相同 attemptId 在同一活跃许可期间复用（许可 UUID 即 attemptId），不能重复扣减。许可已释放或过期后，模型调用方仍须通过 PG 的现有一次性 attempt 约束拒绝再次发送；Redis 不替代出站幂等。计数按一次请求与请求中所有 Embedding 文本的 UTF-8 字节数记保守的本地输入预算，最小 1；这不是供应商 TPM 或已计费 Token，模型用量仍仅取供应商回执。

许可含 `permitId`、`grantedAt`、`sendBefore`、`expiresAt`。`sendBefore` 为发放时间加 `EMBEDDING_SEND_WINDOW_MS`，`expiresAt` 再加 `EMBEDDING_CALL_TIMEOUT_MS`。发送前按原许可校验 Redis 连续性和在途状态，复核不重复扣款。在授权和发送期限内由 PostgreSQL 确认一次出站。明确结束则释放并发槽，已扣窗口预算不退，超时／进程丢失由到期清除。自然窗切换、预算键自然到期、许可释放或到期、最后一个活跃许可结束后的并发键自然清空不是连续性异常。连续性键缺失或字段缺失、键类型或预期自然存在状态异常、活跃许可计数或到期不符、Redis `run_id` 变化（含重启后新实例）或 Redis 不可用，均不得签发新许可：异常或首次缺失连续性凭据且无新库授权时，原子脚本删除不可信预算／并发键并写入共享隔离屏障，`quarantineUntil` 为检测时刻加一个完整计数窗（60 秒）加最长许可生命周期（`EMBEDDING_SEND_WINDOW_MS` 加 `EMBEDDING_CALL_TIMEOUT_MS`），拒绝为 `UNAVAILABLE` 且 `retryNotBefore` 为该时刻；并发启动由同一原子脚本串行，首个调用建立屏障，其余调用共享该屏障且不得重置、绕过或继续丢失状态。屏障到期后的首次准入才重建干净计数。连续性只使用 Redis 共享状态，不从单个调用方的本地计数恢复；真实出站记录仍在 PG。搜索失败按既有 `500 COURSE_SEARCH_UNAVAILABLE` 约定；后台任务走有界重试，不把本地快速失败记成模型出站。QA 的预算、SSE 和缓存键不纳入 I02。

新库例外仅在应用启动时生效。V6 为 Embedding、生成和重排各写一条一次性初始化记录。第一个实例在独立短事务内按类别更新未使用的记录，同类实例等待事务完成。Redis 原子检查预算、并发和连续性三个键，只有本次取得初始化权且三键均不存在时，才写入对应 Redis 进程的空闲连续性状态。该步骤不创建许可、不扣预算、不请求供应商。普通重启复用已有状态。旧库改命名空间、连续性丢失、部分残留或进程变化均不享有新库授权，按原隔离规则处理。正常请求没有初始化权限。

Redis 必须运行在 `maxmemory-policy noeviction`，禁止运行期驱逐或局部删除 `REDIS_NAMESPACE` 下的配额键与连续性键。故障恢复按共享屏障执行：确认 Redis 已恢复且仍为 `noeviction`，同组所有实例使用相同 `REDIS_NAMESPACE` 与 `EMBEDDING_QUOTA_GROUP`，不要手工修改、删除或预置 `budget`／`inflight`／`continuity` 键绕过隔离；应用在检测到重启、故障或键丢失时自动暂停同组，等待完整计数窗及最长已发许可生命周期后放行首次恢复准入。Redis 快照或副本恢复必须整组一致，局部恢复按计数丢失处理；修复驱逐策略前不得重新开放许可。

Java 共享边界见 `EmbeddingAdmissionPort`。调用不持 PG 业务锁。测试替身可注入固定时间窗与拒绝结果；真实适配器验两个调用方同槽争最后名额、失败不扣、重复许可不重复扣、不可用不出站、崩溃过期释放、跨实例共享连续性、重启或部分键丢失后的共享恢复屏障和首次恢复准入。

## 验证

冻结指纹可在同一代重建；重复投递不会增发索引结果。课程和资料的资格都从提供方当前投影取，不根据 Redis 旧缓存或 ES 命中反推权限。跨会话资料绑定、资料撤下、旧 attempt 回执与 ACK 失败重放作为独立测试场景，真实数据库与 MQ 验收沿用既有安排。
