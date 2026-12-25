<!--
Version: 0.1.2
Version-Datetime: 2026-12-25T15:47:02+08:00
-->

# 架构图目录

[应用架构](../02-总体架构与模块职责.md)按业务职责组织模块。[部署架构](../05-部署与运行架构.md)按进程角色组织运行实例。同一份后端应用按进程角色装配接口、消费任务和定时调度。

| PNG 预览 | 说明 | 可编辑源文件 |
|---|---|---|
| [应用架构](application-architecture.png) | 双端入口、七个业务领域、异步任务和公共技术能力 | [SVG](application-architecture.svg) |
| [生产部署拓扑](production-deployment.png) | 公网访问路径、进程角色、内网基础设施和云服务 | [SVG](production-deployment.svg) |

两张图均为 16∶9。修改 SVG 后，在本目录用 librsvg 的 `rsvg-convert` 导出 3840 × 2160 的 PNG。为保持中文字体和文字宽度一致，建议安装 Noto Sans CJK SC。

```sh
rsvg-convert -w 3840 -h 2160 application-architecture.svg -o application-architecture.png
rsvg-convert -w 3840 -h 2160 production-deployment.svg -o production-deployment.png
```
