# I03 共享契约封板门禁

I03 在 I02 的 `a9d1ff56` 上扩展问答、模型与反馈契约。四条业务线在 [#128](https://github.com/iy88/se-course-project-2/pull/128) 合入 `7d632c20`，跨实例问答复验使用 `9805b852`。下表按 `109bc433` 复核实现位置，运行结果按测试版本登记。

表内数量对应 I03 合流版本。课程练习接入后的接口和迁移数量见[实现与设计反向核对](../../reviews/实现与设计反向核对.md#课程练习接入后的复核)。

| 核对项 | 实现或验证记录 |
|---|---|
| D1—D7 | [公共契约](00-public-contract.md)区分新附件与历史依赖。回答正文和思考分别保存，增量按 `channel` 区分，A-32 以所选账号和双窗口代次检查冲突 |
| HTTP 与客户端 | [OpenAPI](../../../../backend/backend-app/src/main/resources/static/openapi.json)共 138 个操作，方法和路径均有设计对应。I02 原有 86 个操作的方法、路径及标识一致。[客户端](../../../../frontend/packages/api-client/src/qa.ts)处理问答请求与事件 |
| 跨模块数据 | [端口约定](cross-slice-contracts.md)确定消息、对象引用、证据及用量归属。[问答模块](../../../../backend/qa/src/main/java/io/github/iy88/project2/qa)处理会话与状态转换，[模型模块](../../../../backend/model/src/main/java/io/github/iy88/project2/model)管理调用 |
| 数据约束 | [迁移目录](../../../../backend/database-migrations/src/main/resources/db/migration)包含 V1—V13，V6、V8、V10 分别承载模型、反馈和问答。[迁移集成用例](../../../../backend/qa/src/test/java/io/github/iy88/project2/qa/migration/QaKContractMigrationIT.java)核对数据库约束 |
| 运行与投递 | [运行契约](runtime-dependencies-contract.md)定义投递、执行代次及租约。[三角色验收](../03-阶段准入与验收安排.md)记录角色隔离、消费和恢复。跨实例验证由两个 API 分别完成问答提交与事件接收 |
| 样例与断言 | [v3 合成样例](contract-fixtures.json)提供请求、回答、引用和计价数据。[T01—T18](05-api-acceptance.md)列出检查点，实际执行证据见该文的运行记录 |
| 独立验证 | [附件与引用候选](../../evidence/i03-02/integration-candidate.md)记录模块验证及跨模块接入。[浏览器回归](../../test-cases/reports/frontend-playwright/测试报告.md)使用前端替身，[额度回归](../../acceptance/阶段准入与合并回溯.md)使用临时 PostgreSQL 和模型替身 |
| 交付与复核 | [任务分工](README.md)登记交界责任，[阶段清单 #116](https://github.com/iy88/se-course-project-2/issues/116)按归档证据结案。[验收单](../../acceptance/阶段验收单.md)区分合流、发布和后续修订 |

## #114 合并后契约对齐

| 已有基线 | I03 契约增量 |
|---|---|
| 本人额度 `GET /api/v1/account/llm-quota` 已实现，返回 CREDIT 与剩余额度，省略在途金额 | 04 复用本人读取与双窗进度组件，完成 A-13／A-14 扩展及 A-29～A-32；覆盖 reset 并发、审计和旧回执。 |
| 查询 Embedding 已使用 ModelBudgetPort、预算快照和 PostgreSQL 原子结算，过期未确认请求有恢复扫描 | 03／04 复用相同账本，接入生成、重排与问答 Embedding；冻结额度预检、供应商许可、真实出站、结算与恢复的先后关系。 |
| model_attempt 已含预估／实际 credits、授权期限、供应商与模型组合筛选、北京时间聚合 | 03 增加 QA 用途、缓存命中原始计数及发送确认；04 延伸 ST-05～07，保留 I02 聚合与分页语义。 |
| 正式资料打开事实已记录本人 visit、课程／节、引用及实际文件版本；资料纠错校验该证据 | 02、04 保留正式节引用的现有规则，约定 QA 引用／附件的凭证、只读证据及反馈绑定，不能用页面版本代替打开事实。 |
| 关键词搜索已有共享构建、服务端最长 24 秒与客户端 28 秒期限 | 03 复用现有检索和向量快照，通过内部端口读取细粒度证据；异步问答与 SSE 使用独立任务截止和回放契约。 |
| 课程、资料与问答的联合验收 | [I03-05](05-release.md#生产发布与发布后验证)验证双端授权、检索、跨实例问答及引用原件访问。隔离测试与实际业务验证分别记录。 |

I03 设计封板以 01～05 的共享接口、权限状态、数据归属、事务与恢复、配置与可观测性、正反例及验收责任均可追踪为出口。文档、OpenAPI、生成类型、编译通过的共享端口与合同测试分开记录。
