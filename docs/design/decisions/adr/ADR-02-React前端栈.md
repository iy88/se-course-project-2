# ADR-02 React 前端栈

| 字段 | 内容 |
|---|---|
| 状态 | 已确认，纳入 DB-01。袁尚峰已确认 React、全站 Ant Design（antd）与问答使用 assistant-ui（`@assistant-ui/react`）。袁尚峰已确认 Zustand 与 TanStack Query。袁尚峰已确认 TanStack Router，接入在公共骨架中验证；金婉怡（TASK-002）负责协调公共接入。 |
| 关联 | [Issue #11](https://github.com/iy88/se-course-project-2/issues/11)、[TASK-002 工程骨架](../../tasks/TASK-002-账号教师资格与公共工程骨架.md)、[问答接口](../../detailed-design/interfaces/问答与历史.md) |
| 生效范围 | 替代 ADR-01 前端栈中 Vue、Vue Router 和 Pinia 的组合。Rsbuild、Axios、Spring、Session 和 QA 接口维持现行设计。 |

## 应用组织

按 PR #30 补充要求采用业务端和独立管理端。学生、待批教师、教师共用业务端，资格变化后重新读取身份并刷新路由。使用 pnpm workspace 共享身份、CSRF、API 客户端、类型和必要的 UI。两端独立路由、构建与测试，各自通过独立 HTTPS 主机名的根路径发布。每端同源访问共享后端并持有本主机的 Session 与 CSRF Cookie。业务端提供 PWA 和完整移动端流程，管理端 Desktop First 并支持窄屏基本操作。部署、PWA 和构建门禁见[双端前端与质量门禁](../../detailed-design/key-designs/双端前端与质量门禁.md)。

## 路由

采用 **TanStack Router**（`@tanstack/react-router`）。每个 SPA 的路由上下文共享该应用的 QueryClient，loader 用 TanStack Query 预载，页面直接复用该查询缓存。用 `validateSearch` 统一课程与资料筛选、排序及分页参数。首选代码式路由树接入 Rsbuild，减少对构建插件和自动生成的依赖。一级入口路由允许匿名访问，匿名时只加载公开页面内容。二级业务路由统一放在受保护布局，`beforeLoad` 在业务 loader 前检查 Session。一级页面的服务操作接入同一登录引导，覆盖无路由跳转的业务按钮。未登录时保留站内目标；成功登录后重新进入正常路由与资源授权流程。Spring 独立校验所有业务接口。规则见[匿名入口和业务鉴权](../../detailed-design/02-共享接口约定.md#匿名入口和业务鉴权)。部署验证深链刷新及 API／静态文件的路由边界。[外部数据加载](https://tanstack.com/router/latest/docs/guide/external-data-loading) · [代码式路由](https://tanstack.com/router/latest/docs/guide/code-based-routing)

React Router Data Mode 作为备选，可使用同一个 QueryClient，但路径与搜索参数通常由应用另行约定。实现阶段由 TASK-002 在 Rsbuild 验证受保护深链、筛选返回、共享缓存及首页加载。实时问答继续由 Zustand 处理游标与版本，TanStack Virtual 负责长会话渲染。

## 状态管理

采用 **Zustand + TanStack Query**，以降低前端状态的接手和理解成本。问答更新沿一条可追踪路径进入页面：订阅服务拿到事件，调用 `applyEvent`，纯函数核对会话与游标并计算下一状态，assistant-ui 通过 External Store 读取状态。HTTP 快照与 SSE 快照走同一更新规则。

| 状态 | 所属与职责 |
|---|---|
| URL | 路由保存页面、资源 ID、筛选、分页和排序 |
| 普通服务端数据 | TanStack Query 通过共享 Axios 客户端缓存身份、课程、资料、反馈、统计和会话列表。查询键与失效策略集中定义，loader 如需预载，使用同一查询客户端 |
| 实时会话 | Zustand 按会话 ID、消息版本 ID 保存消息、活动路径、修订号和游标。快照、增量、终态进入同一更新入口，旧游标丢弃，缺口重新取快照。SSE 连接、定时器和 AbortController 由订阅服务持有 |
| 页面临时状态 | React 局部状态或 antd Form 管理草稿、弹窗、折叠与滚动位置 |

示例：游标 42 的快照后收到增量 43，再收到迟到的 HTTP 快照 40，最终仍保留 43。将游标判断和版本归并写成纯函数，用固定事件序列测试。Redux Toolkit + RTK Query 的命名 action、reducer 和查询约定有利于统一大型团队的排错方式，作为备选。活跃消息树统一由问答 store 持有；退出或 Session 失效时关闭订阅并清理相应状态与缓存。问答内容与凭据仅存于运行时内存。[Zustand](https://github.com/pmndrs/zustand) · [TanStack Query](https://tanstack.com/query/latest/docs/framework/react/overview) · [assistant-ui External Store](https://www.assistant-ui.com/docs/runtimes/custom/external-store)

## 联调判据

验证匿名一级入口、二级深链和刷新、登录后返回站内目标、过期 Session 和筛选分页返回；验证学生、教师和管理员各自的业务权限；验证路由切走仅关闭本地订阅、重进快照完整衔接增量、迟到响应不覆盖当前消息；验证审核和反馈更新后目标查询失效。使用固定 SSE 样例覆盖版本与多页同步。实际依赖及版本在实现阶段锁定。
