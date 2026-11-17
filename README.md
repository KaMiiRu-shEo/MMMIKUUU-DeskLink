# DeskLink

电脑-手机联动桌搭系统：Android App（Kotlin + Compose）+ Windows PC Agent（Python 3.11）。

手机远程唤醒电脑；电脑开关机时手机自动亮屏/熄屏并切换「桌搭模式」；一键冻结/解冻桌搭应用；控制面板支持主界面与侧边栏悬浮窗两种形态。

> 本 README 目前是骨架，§「首次配置 7 步」与「故障排查 5 条」在 T9.3 补齐。

## 文档

| 文档 | 内容 |
|---|---|
| [任务书.md](任务书.md) | 技术设计书 v1.2（字段名与需求的权威来源） |
| [PLAN.md](PLAN.md) | 实施计划（任务卡、排期、契约、验收） |
| [FEASIBILITY.md](FEASIBILITY.md) | 可行性复核与 F-01…F-22 问题清单（对设计书的技术修正） |
| [docs/SETUP.md](docs/SETUP.md) | 开工前置条件与安装指南 |
| [docs/acceptance.md](docs/acceptance.md) | 逐卡验收记录 |

## 目录

```
android/     Kotlin + Compose 客户端（minSdk 26 / targetSdk 34）
pc_agent/    Python 3.11 后台服务（aiohttp 单端口 8765：/ws + /status）
docs/        SETUP.md、acceptance.md
scripts/     check-env.ps1 等开发脚本
```

## 当前状态

- [x] 仓库初始化、文档就位、环境自检脚本 `scripts/check-env.ps1`
- [x] T0.3 / M1 PC Agent（`pc_agent/`）：配置、单端口 WS+HTTP、连接管理、1074 监听、Collector 骨架、Debug 通道、托盘、单实例
  - `pytest -q` 14 passed；`scripts/smoke_pc_agent.py` 5 项全 PASS
  - 未验证：T1.4 1074 实测、T1.7 托盘/互斥体（需 pywin32 真机）
- [ ] T0.1 工具链就绪（待 Android SDK、Python 3.11、真机）
- [ ] T0.2 Android 空壳工程

## 待办

- [ ] 一键启动：双击根目录 `启动DeskLink.bat`（首次使用先把 `pc_agent/config.example.json` 复制为 `pc_agent/config.json` 并填入 token；字段含义见 [`pc_agent/config.example.说明.md`](pc_agent/config.example.说明.md)）。README 的「首次配置 / 故障排查」正式章节在任务 91 补齐。
- [ ] 关闭行为：**关掉浏览器标签不会退出服务**，8765 与 8766 只在托盘右键「退出」（或 Ctrl+C / 系统关机）时按「先停服务、再停控制台」释放；开机自启命令行固定带 `--silent`，开机时不弹浏览器（任务 30 已实现，正式章节在任务 91 补齐）。

开工自检：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\check-env.ps1
```

## 关键约束

- 不引入设计书 §4 之外的第三方依赖；不用 DI 框架。
- targetSdk 固定 34（升到 35 会触发 `dataSync` 6h 上限与禁止开机自启，见 F-22）。
- Debug 关闭时零开销：所有上报必须写成 `DebugBus.emit { ... }` 的 lambda 形式。
- 一卡一提交，提交信息形如 `T4.3 侧边栏贴边与收起`。
