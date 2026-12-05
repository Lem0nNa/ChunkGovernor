# 贡献指南

## 反馈 / 贡献渠道

- QQ 群：**1135303984**
- GitHub Issues：https://github.com/Lem0nNa/chunkgovernor/issues

一般使用问题、配置讨论、功能建议和 PR 可以先在群里沟通；  
**安全漏洞不要发在群里**，请按 [SECURITY.md](SECURITY.md) 私下报告。

## 先读什么

- [README.md](README.md)：功能、安装、快速开始
- [docs/COMMANDS.md](docs/COMMANDS.md)：全部命令一页速查
- [docs/COMMAND-HANDBOOK.md](docs/COMMAND-HANDBOOK.md)：语法、权限、参数、错误说明
- [docs/RELEASE-NOTES-ZH.md](docs/RELEASE-NOTES-ZH.md)：版本、兼容性、安装升级、已知限制
- [CHANGELOG.md](CHANGELOG.md)：每版改了什么；新增/变更行为必须在这里留一条

## 开发环境

- JDK **25**
- Minecraft **26.3** 服务端 jar
- Fabric Loader **0.20.1**、sponge-mixin **0.17.5**
- Windows PowerShell 5.1+ 或 Linux/macOS shell；主构建使用 Fabric Loom + Gradle Wrapper

Minecraft/Fabric 依赖由 Loom 下载，不随仓库分发。构建说明见 [docs/BUILDING.md](docs/BUILDING.md)。

## 构建与自测

```powershell
.\gradlew.bat build
# 产物：build\libs\chunkgovernor-26.3-1.0.0.jar

.\gradlew.bat unitCheck
# UNIT: 40/40 passed
```

Linux/macOS 用 `./gradlew build`。  
旧版无 Gradle 直编（`build.ps1`/`test.ps1`）仍保留，见 [docs/BUILDING.md](docs/BUILDING.md)。

`unitCheck` / `test.ps1` 只做纯逻辑检查（成本因子、Fmt、Undo、数据版本、CostMeter、归属缓存等）。  
RCON 集成回归需要测试服 + Carpet + RCON，见 [tests/README.md](tests/README.md)。

## 提交前

- `gradlew build` 通过、`unitCheck` **40/40**
- 若改 tick/冻结/加速/随机刻/成本：至少跑一次 RCON 回归（`cgtest_v1.py` 22 项）
- 不提交 `build/`、`dist/`、测试世界、日志、服务端 jar 或私有路径
- 新命令/配置/行为变化同步 `docs/COMMANDS.md`、`docs/COMMAND-HANDBOOK.md`、`CHANGELOG.md`
- 不要在没有迁移说明的情况下改 `chunkgroups.json` 字段或 `version`

## 代码风格

- 4 空格缩进，UTF-8，文件末尾换行
- 核心逻辑放 `core/`，命令只做参数/权限/输出，UI 只做渲染
- 新子系统优先放在 `ext/`，通过接口和适配器接入，不要把 MC 依赖散进纯逻辑
- mixin 目标必须写清楚 26.3 的类/方法来源；换版本要重新 `javap` 核对

## PR 说明

请写清楚：

1. 解决什么问题（复现步骤）
2. 行为变化/兼容性（数据版本、命令、配置）
3. 测试方式与结果
4. 是否有已知风险或延后项