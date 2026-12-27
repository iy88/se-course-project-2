<!--
Version: 0.1.10
Version-Datetime: 2026-12-27T20:20:06+08:00
-->

# 测试报告索引

[百炼与跨存储恢复实测](百炼与跨存储恢复实测.md)记录 TC-SEC-07 与 TC-QA-28 的外部依赖验证。

[九项本地定向复验](九项本地定向复验.md)涵盖浏览器、事务重试、能力投影、问答归档和恢复隔离。

[测试用例执行与覆盖追踪矩阵](测试用例执行与覆盖追踪矩阵.md) · [逐项追踪表](coverage/逐项追踪.csv) · [CI 逐类结果](coverage/CI逐类结果.csv)

[测试报告汇总](汇总.md)按执行版本和验证范围列出结论。各专项报告记录环境、步骤、检查点和实际结果。

| 专项 | 测试对象 | 数据与依据 |
|---|---|---|
| [业务集成与发布验证](integration/测试报告.md) | 会话、资料发布、学习统计、消息重投、问答引用与额度 | [阶段记录](../../acceptance/阶段准入与合并回溯.md) · [部署验收](../../acceptance/最终部署验收记录.md) |
| [练习与课程演示](../../implementation-plan/03-阶段准入与验收安排.md#练习与课程演示验证2026-12-26) | 练习送审、判分、收藏、错题和练习问答 | [问答入口分项记录](coverage/问答与模型.md#问答入口分项记录) · [演示数据](../../../../backend/maintenance/src/main/resources/demo/qa/README.md) |
| [Playwright 自动化测试](frontend-playwright/测试报告.md) | 管理端、业务端与问答交互 | [运行摘要](frontend-playwright/执行摘要.txt) · [文件统计](frontend-playwright/回归统计.csv) |
| [loadtest 性能测试](../../evidence/loadtest/测试报告.md) | 三组单机验收、[关闭附加观测的补充验收](../../evidence/loadtest/测试报告.md#附加观测对照)及[查询优化后基准](../../evidence/loadtest/测试报告.md#查询优化后基准)，共五轮，覆盖九类普通操作、流式问答和额度审计 | [性能汇总](../../evidence/本地性能验证.md) |

[测试策略](../../implementation-plan/02-测试策略与依据.md) · [报告模板](模板.md)

## 课程网络扩展

[学习推荐与知识网络](coverage/学习推荐与知识网络.md)新增 10 项，全部通过。原有 226 项与新增用例合计 236 项，其中 25 项通过、209 项部分覆盖、2 项范围调整。新增记录在逐项表的执行依据栏关联 CI 475 或本地 Playwright。性能结果见[最新压测报告](../../evidence/loadtest/测试报告.md)。
