# ChunkGovernor

ChunkGovernor 是 Minecraft Java 1.21.11 的 Fabric 服务端模组。它把一台机器涉及的多个区块作为一组，控制何时持票、冻结和运行，并按队伍查看和限制估算的 tick 开销。适合技术服上的红石机器、农场和大型生产线。

## 安装

运行环境需要 **Java 21 或更新版本**；源码构建使用 **JDK 25**（`build.gradle` 的 toolchain）。在 **Minecraft 1.21.11 Fabric 专用服务端**安装 ChunkGovernor JAR，建议使用构建配置中的 Fabric Loader 0.20.1（元数据最低要求 0.20.0）。把 JAR 放进服务端 `mods/`，移出同一 mod ID `chunkgroups` 的旧文件。服务端本体无需 Fabric API 或客户端模组。

可选的 [CG Map](https://github.com/Lem0nNa/ChunkGovernorMap) 提供客户端地图界面，安装前核对对应版本。

首次试用建议用副本世界。服务端关停后备份完整世界目录，升级后用 `/cg list`、`/cg status` 和 `/cg diag` 检查。

## 快速开始

站在测试机器所在区块，输入：

```mcfunction
/cg create test_machine
/cg add test_machine
/cg pause test_machine
/cg status test_machine
/cg map test_machine
/cg my
```

在聊天地图底部可用 ±25% 按钮、倍率预设和模式按钮。点击当前组已有的区块可将它移出组。

机器跨区块时，把控制电路、活塞及其工作范围都划入同组。使用 `/cg fill test_machine <x1> <z1> <x2> <z2>` 添加矩形，坐标单位是区块。方块 X/Z 除以 16 后向下取整，例如方块 X = −1 位于区块 X = −1。

| 策略 | 行为 |
|---|---|
| `pause` | 玩家进入组的激活范围后恢复运行，离开后保留加载并冻结受控 tick。 |
| `always` | 请求持续持票并执行，受整组就绪与预算策略约束。 |
| `normal` | 默认依赖原版加载，已加载成员可应用组速度。启用组的 `auto` 后，玩家接近时也可以持组票。 |
| `unload` | 释放 CG 组票并交回原版。玩家、其他票源可能继续维持加载。 |

`/cg speed test_machine 0` 可在玩家附近测试冻结，`/cg speed test_machine 100` 回到基础轮次。若组仍设为 `pause`，玩家还须处在激活范围内。`/cg resume test_machine` 会请求切到 `always`，受准入检查。

### 功能与边界

- 组支持区块编辑、批量框选、合并、撤销、队伍归属、组上限和定时切换。
- 速度提供冻结、均匀跳刻降速和额外执行轮次。75% 按三运行一暂停排列，已有成本采样的低速组会按运行刻耗时错相。随机刻另有组倍率与全局模式。
- 队伍支持配额、邀请、审批、区块限制。原版加载模式的已加载组也计费、响应调速，并可在配额治理时降至 0%，组的加载模式保持原版。管理员可查看 MSPT、组与区块成本、审计日志和故障诊断。
- 冻结保留受控计划刻的剩余延迟。恢复时会在首个符合条件的 tick 将可回放的延迟方块事件交回原版处理，不补跑暂停期间本应发生的常规 tick。
- 边界邻居更新可能在冻结期间触发同步变化。需要保持微时序的机器，请在副本里验证冻结恢复和正常停机重启，尤其是 0t、跨组信号和活塞正在移动的场景。

## 当前版本：1.0.0-1.21.11

当前 Release 标签为 `v1.0.0-1.21.11`。它是重新定版的公开发布，不是从 1.1.0 回退；旧版本 `1.1.0+...` 仅作为历史记录保留，发布资产继续沿用已发布的连字符标签。

- 恢复聊天地图的速度和模式操作，支持点击移除组内区块。
- 调整高倍速下的实体推进和跨区块方块实体顺序，减少漏斗、矿车等运输组件在多轮推进时的时序偏差。
- 对 320 熔炉组做了 500% 实服对照。隔离存档中投入 60 个圆石，续跑排空后在产物箱收齐 60 个石头。该用例覆盖这套机器的运行过程。其他 0t 机器、跨维度传送及异常停机恢复仍待验证。

发布包使用 ASCII 文件名。GitHub Release 同时提供：

- `chunkgovernor-1.0.0-1.21.11.jar`：直接放入服务端 `mods/`；
- `ChunkGovernor-1.0.0-1.21.11-release.zip`：包含 JAR、源码、文档的完整发布包。

安装、兼容性与附件说明见 [中文发布说明](docs/RELEASE-NOTES-ZH.md)，版本变更见 [更新日志](CHANGELOG.md)。

## 文档

| 目的 | 文档 |
|---|---|
| 安装、使用和排障 | [用户指南](docs/USER-GUIDE.md) |
| 完整命令索引 | [命令表](docs/COMMANDS.md) |
| 运行语义、源码入口和回归审查 | [维护与审查指南](docs/MAINTAINERS.md) |
| 本地构建、自动化测试 | [构建说明](docs/BUILDING.md) · [测试入口](tests/README.md) · [可选客户端](docs/CGMAP.md) |
| 当前版本发布说明 | [中文发布说明](docs/RELEASE-NOTES-ZH.md) |
| 维护者发布流程 | [发布 Runbook](docs/RELEASE.md) |

本分支面向 Minecraft 1.21.11。其他 Minecraft 版本请查看 [各版本 Release](https://github.com/Lem0nNa/ChunkGovernor/releases)。项目采用 [MIT 许可证](LICENSE)。

## 当前修订与路线图

75% 按三运行一暂停安排。多个低速组按放行刻的实测耗时错相。NORMAL 的已加载区块参与计费、调速和限速。Lithium 漏斗休眠只对加速组做定向适配。Carpet 假人可行动，但不提供玩家票或触发组票。

GitHub 发布页提供对应 Minecraft 版本的 JAR。源码根目录运行 `./gradlew build` 和 `./gradlew check`，Windows 使用 `gradlew.bat`。

- **Tick 分摊计算**。在跳过的刻预计算，在原定运行刻校验输入并按顺序执行。输入变更时回退，临时状态留在内存。比较超时刻、总计算量和物流顺序。
- **spark**。研究可选接入，将组、执行阶段和过载事件与 spark 采样时间对照。
- **FTB Chunks 等常见模组**。验证区块声明、权限、强加载票和卸载的共存行为，再评估可选集成。