<!--
Version: 0.1.3
Version-Datetime: 2026-12-24T11:13:34+08:00
-->

# 测试报告索引

[九项本地定向复验](九项本地定向复验.md)涵盖浏览器、事务重试、能力投影、问答归档和恢复隔离。

[测试用例执行与覆盖追踪矩阵](测试用例执行与覆盖追踪矩阵.md) · [逐项追踪表](coverage/逐项追踪.csv) · [CI 逐类结果](coverage/CI逐类结果.csv)

[测试报告汇总](汇总.md)按执行版本和验证范围列出结论。各专项报告记录环境、步骤、检查点和实际结果。

| 专项 | 测试对象 | 数据与依据 |
|---|---|---|
| [业务集成与发布验证](integration/测试报告.md) | 会话、资料发布、学习统计、消息重投、问答引用与额度 | [阶段记录](../../acceptance/阶段准入与合并回溯.md) · [部署验收](../../acceptance/最终部署验收记录.md) |
| [Playwright 自动化测试](frontend-playwright/测试报告.md) | 管理端、业务端与问答交互 | [运行摘要](frontend-playwright/执行摘要.txt) · [文件统计](frontend-playwright/回归统计.csv) |
| [loadtest 性能测试](loadtest/测试报告.md) | 普通操作、混合负载、首段正文与完整问答 | [性能记录](../../evidence/本地性能验证.md) · [复验统计](loadtest/混合负载统计.csv) |

[测试策略](../../implementation-plan/02-测试策略与依据.md) · [报告模板](模板.md)
