# I02 持久化依赖与消息契约

本节仅约束 I02。公共启动、V1–V7 Outbox／回执、`MessageEnvelope` 与 [公共运行时](../../detailed-design/interfaces/公共运行时.md) 继续作为唯一信封和投递协议。新增业务表不并入框架模块。不新增问答流式会话或问答 Redis 键。

## RabbitMQ

沿用已部署 vhost、`project2.task` Direct、`project2.event` Topic、`project2.dead` Direct。任务键 `queueGroup.shard`，事件键 `eventType.subscriber.shard`。分片以业务 UUID 规范字符串的 UTF-8 SHA-256 前四字节无符号值对实际分片数取模；同一工作重放保留登记时的精确路由。每条消息只传冻结数据的引用（`payloadRef`）和运行时信封，不传正文、向量、OSS Key、签名 URL 或密钥。

| 队列组 | 业务键／提供与消费 | 冻结业务负载 |
| --- | --- | --- |
| `material.extract` | 资料版本 ID；02 登记、02 执行 | materialId、materialVersionId、fileId、fileSetFingerprint、extractionAttempt；写回校验仍是同一版本、文件和代次 |
| `material.repair`（仅现有资料设计所需派生修复） | 资料版本 ID；02 登记、02 执行 | 上述提取身份＋要修复的派生定位；修复新一轮不能写旧结果 |
| `course.search` | 课程 ID；01 在审核事务登记、03 执行 | `PublicationPort.Intent`（COURSE，candidateId 指向冻结内容，expectedPublishedContentId 可空）；执行身份、回执及清理按共享端口 |
| `qa.index.write` | 资料 ID；02 在审核事务登记、03 执行 | `PublicationPort.Intent`（MATERIAL，candidateId 指向版本，须携带 sourceRevision 和 fileSetFingerprint）；这里只复用现有索引路由，不开启问答 |
| `qa.index.cleanup` | 资料 ID；02 关联退役、03 执行 | `PublicationPort.RetiredScope`；只处理精确旧 scope，核实不可激活后删除 |
| `notification.inbox`、`oss.cleanup` | 已有通知意图／对象清理请求 ID | 复用各自模块已定义负载；I02 不自建通知信封，也不让索引 worker 执行 OSS 清理 |

资料索引不得发送到 `course.search`。课程退役使用同一课程任务边界及精确 scope，不按 courseId 删整课索引；独立的全库重建沿用已有恢复设计，本契约不增加新的操作者入口。多阶段写回以当前 attempt、来源指纹及恢复代次条件更新；ACK 只在业务状态／下一 Outbox／回执提交后发送。重复或失效投递不改变活动指针。暂态错误由现有延迟 Outbox 处理，不即时无限 requeue。测试替身断言入队引用及顺序，不用进程内数组声称验证了真实 broker ACK。

## Redis

- 不为 I02 新建课程、资料资格、草稿、访问统计、读者缓存或 ES 活动指针键；权威数据留在 PostgreSQL。相邻节预取仍是浏览器当前标签内存；会话结束清掉，不进 Redis、IndexedDB 或 service worker。
- 账号会话／登录与已有请求限制沿用 I01。业务端读、管理端审核和资料打开均复用既有会话与角色解析，不另增 key 或延长既有 TTL。
- Embedding 调用若走既有供应商限流端口，沿用 `acquireDistributedQuota` 的命名空间和许可生命周期；禁止各业务切片自定义 Redis 键、固定 TTL 或 Redis 直连绕过端口。实际许可引用与调用回执在 PG；不可取得有效许可不发新请求，搜索按 I02 既定依赖失败口径返回，不降级关键词。
- 尚未封板：需以真实模型适配器和共享运行时配置核对供应商限流键的维度、窗口、TTL 及容量；不得用猜测的 key 写进调用代码，也不把 QA 的 user budget／SSE 键当成 I02 新增键。

## 验证

冻结指纹可在同一代重建；重复投递不会增发索引结果。课程和资料的资格都从提供方当前投影取，不根据 Redis 旧缓存或 ES 命中反推权限。跨会话资料绑定、资料撤下、旧 attempt 回执与 ACK 失败重放作为独立测试场景，真实数据库与 MQ 验收沿用既有安排。
