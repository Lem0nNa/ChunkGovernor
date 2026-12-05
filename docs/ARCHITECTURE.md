# ChunkGovernor 架构与版本适配

## 分层

- `chunkgroups.logic` 是可用普通 Java 编译的规则层。这里定义组配置、瞬时状态、区块坐标、附近组计算、占空比、Turbo 倍率和降级档位。策略输入使用值与枚举，输出执行意图。不要在此包引入 Minecraft、Fabric、Mixin 或磁盘 I/O。
- `chunkgroups.execution.minecraft` 是当前 1.21.11 的执行层。它负责世界与玩家观测、RUN 票、门控、计划刻队列、延迟事件和 Turbo。先读取世界状态，调用规则层，再执行相应操作。
- `chunkgroups.core` 保留应用协调、存储、队伍、配额记账和审计。`GroupStore` 接收存档路径并负责 JSON，路径由服务器入口提供。配额守护仍在应用协调层，因为它同时读取采样并触发组修改。
- `chunkgroups.mixin` 和 `chunkgroups.ext.mixin` 接入原版 tick 和区块内部结构。`Groups` 是服务装配和命令入口门面。`command` 与 `ui` 负责权限、参数和回执。

## 组与 tick

`ChunkGroup` 保存持久配置和按插入顺序排列的区块坐标。`GroupRuntimeState` 保存接管状态、离开宽限、占空比位置、待结算偏移和最近降级原因。运行状态由服务端线程更新，无须写入存档或撤销快照。命令修改成员时经过 `Groups.addChunk` 和 `Groups.removeChunk`，由门面处理既有冻结偏移与区块票。

世界 tick 前依次刷新观测、推进组策略、建立门控并结算偏移、执行 Turbo 与延迟事件、检查配额与待修票据。世界 tick 完成后收敛票等级并结算成本。Minecraft 空服暂停时不会进入这套世界 tick 流程。

## 移植检查点

移植时先核对 tick 入口与空服暂停的分支，再核对票据 API、区块等级、方块与流体队列、实体乘客树、成本采样和玩家识别。将映射差异封装在执行层与 Mixin。存档里的模式名称、区块坐标数组、命令参数和 cgmap 接收的 JSON 字段属于兼容契约。修改前应检查已有世界与配套客户端。

当前代码包含一个 1.21.11 执行实现。新增 Minecraft 版本需要对应实现和实服验证。
