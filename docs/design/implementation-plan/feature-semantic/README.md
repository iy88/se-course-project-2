<!--
Version: 0.1.3
Version-Datetime: 2026-12-24T12:36:21+08:00
-->

# 学习推荐与课程知识网络

[设计 #126](https://github.com/iy88/se-course-project-2/pull/126) 与[实现 #130](https://github.com/iy88/se-course-project-2/pull/130) 已合入 main。2026-12-24 的实现版本为 `7c12aad5`。业务范围见 [Q-06](../../decisions/questions/Q-06-语义推荐与跨课程知识网络.md) 和 [US-08](../../../appendices/user-stories/US-08-学习推荐与网络探索.md)。

## 学习路径

学习空间根据本人确认阅读的节推荐至多四门尚未访问的课程。学生可从课程卡片进入课程，或在课程网络按标题定位，展开章节后沿关联打开正文。课程主页同时提供章节网络、目录与续读入口。

推荐和网络共用检索模块已核验的向量。后台按内容相似度计算课程、同课节与跨课节的关系。浏览请求读取已发布结果，按当前资格和课程状态过滤。

[Q-06 的计算调整](../../decisions/questions/Q-06-语义推荐与跨课程知识网络.md#知识网络计算方案调整)将三类网络近邻迁入 Worker 的 EJML 单精度分块计算，超过内存预算时分批读取向量并合并 Top-K。

## 设计交付

| 文件 | 内容 |
| --- | --- |
| [计算与架构](semantic-compute.md) | 聚合、EMA、三类近邻、增量更新、缓存、后台节流、容量 |
| [公共契约](contracts.md) | 存储、版本、模块 Port、MQ、API、配置与安全 |
| [前端 UI](ui-design.md) | Dashboard、全站课程网络、章节展开、桌面/移动交互与异常 |
| [实施与验证](implementation.md) | 独立切片、共享契约封板、测试矩阵、上线/恢复 |
| [实现记录](delivery.md) | 运行角色、数据库迁移、消息投递与联调 |
| [测试报告](../../test-cases/reports/coverage/学习推荐与知识网络.md) | 10 个业务场景、后端 CI 与浏览器回归 |
| [构建对照](../../evidence/loadtest/知识网络构建对照.md) | 三平台单线程预研、分块与线程对照、全量、增量及分批投影计时 |
| [压测报告](../../evidence/loadtest/语义接口压测.md) | 四项读操作的时延与吞吐量 |
