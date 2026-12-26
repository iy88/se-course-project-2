<!--
Version: 0.1.3
Version-Datetime: 2026-12-26T16:00:53+08:00
-->

# 架构图目录

[应用架构](../02-总体架构与模块职责.md)按业务职责组织模块。[部署架构](../05-部署与运行架构.md)按进程角色组织运行实例。同一份后端应用按进程角色装配接口、消费任务和定时调度。

| PNG 预览 | 说明 | 可编辑源文件 |
|---|---|---|
| [应用架构](application-architecture.png) | 双端入口、七个业务领域、异步任务和公共技术能力 | [SVG](application-architecture.svg) |
| [部署架构参考](production-deployment.png) | 站点入口、进程角色、数据与消息服务 | [SVG](production-deployment.svg) |

本目录的部署图展示通用架构。另见 [README 中的演示站点拓扑](../../../../.github/readme/production-deployment.png)和[对应 SVG](../../../../.github/readme/production-deployment.svg)，图中的接入路径和实例数仅适用于该示例。

两张图均为 16∶9。修改 SVG 后，在本目录用 librsvg 的 `rsvg-convert` 导出 3840 × 2160 的 PNG。为保持中文字体和文字宽度一致，建议安装 Noto Sans CJK SC。

```sh
rsvg-convert -w 3840 -h 2160 application-architecture.svg -o application-architecture.png
rsvg-convert -w 3840 -h 2160 production-deployment.svg -o production-deployment.png
```
