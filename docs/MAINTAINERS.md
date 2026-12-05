# 维护与审查指南

## 源码导航

包根为 `src/main/java/chunkgroups`。构建以 `gradle.properties`、`build.gradle`、`fabric.mod.json` 和两个 mixin 配置为准。

| 入口 | 审查内容 |
|---|---|
| `GroupMod`、`Groups`、`GroupRuntime` | 注册、服务端生命周期、状态入口、重载与持久化。 |
| `GroupEditor`、`command/*`、`ui/*` | 命令树、权限、准入、批量编辑、面板及客户端依赖的回执。 |
| `logic/GroupPolicy`、`DutyMath`、`Projection`、`QuotaPolicy` | 状态意图、占空比、加速轮次、成本折算和预算决策。 |
| `execution/minecraft/GroupTicker`、`TicketService`、`RunTicketLedger`、`GateService` | 接近判定、票的成对管理、就绪检查、每 tick 门控。 |
| `TurboService`、`RandomTickControl`、`mixin/*`、`ext/mixin/*` | 额外轮次、随机刻、实体、方块实体、计划刻、流体与方块事件注入点。 |
| `ScheduledShiftService`、`ShiftRegistry`、`OffsetScheduledTickQueue`、`PackedScheduledTicks` | 计划刻时间偏移、队列索引、脱离活动堆的异常刻和恢复。 |
| `f06/DimensionTickBus`、`DimensionTimeAxis`、`AccountingFaultRegistry`、`FaultAckService` | 按维度与 Level 实例确认世界时间推进、故障锁定、确认恢复。 |
| `core/CostService`、`core/Quotas`、`ext/CostMeter`、`ext/GroupChunkIndex` | 估算、采样、负载归属、预算和过载策略。 |
| `core/GroupStore`、`GroupReloadValidator`、`Teams`、`Apply`、`Quiet`、`OpLog` | 配置、数据版本、写入保护、申请幂等、通知偏好及审计。 |

## 执行与时间语义

1. 命令读入参数并检查身份、归属、坐标范围、区块占用和准入。编辑器执行组及成员变更。审查拒绝路径时，在命令前后对比成员索引、票、持久状态和撤销记录。
2. `GroupTicker` 按维度评估组策略、玩家范围与就绪。运行票决定加载意图，门控决定该 tick 能否运行。审查加区块、换组、切模式及维度卸载时，应同时核对票台账和门控快照。
3. `GroupPolicy` 统一定义占空比、附加轮次及计量比例。成本侧估算和实际执行都依赖该规则。修改速度策略时要同时覆盖普通执行和额外轮次，确认暂停组的执行成本归属为零。
4. 维度时间确认后根据实际门控推进记录结算计划刻偏移，维护方块与流体各自的队列和索引。冻结前已存在的刻保留剩余延迟，冻结期间新排入的刻按自身入队边界处理。重点比对门控开合、队列入队时间、原优先级和同优先级次序。
5. `DeferredBlockEvents` 按入队顺序保存位置、维度、方块注册表 ID 及两个事件参数。门控或计划刻偏移待结算时先暂存。解除后首个符合条件的 tick 重新调用 `ServerLevel.blockEvent`，由原版消费并验证目标方块。区块未就绪、维度不可用或注册表缺失的记录继续等待。重放没有固定条数截断，积压会影响恢复 tick 的耗时。
6. 受控时间的偏移和方块事件队列属于不同机制。审查时分辨原版邻居回调、计划刻、方块事件和活塞方块实体内部进度。递交顺序正确只能证明方块事件路径，对 0t 装置仍需比较整条链路。

## 保存与恢复

| 世界内文件或数据 | 内容 |
|---|---|
| `chunkgroups.json` | 组、队伍配额、成员、调度配置与待结算数据，含 CG 暂存方块事件。读写和重载以 `GroupStore` 为准。 |
| 区块存档 | 原版区块状态和计划刻，由相应 mixin 补充异常刻暂存数据。 |
| `chunkgroups-apps.json` | 申请及审批记录。审批效果在组存储中另有幂等识别。 |
| `chunkgroups-quiet.json` | 玩家通知偏好。 |
| `chunkgroups-oplog.jsonl` 及滚动文件 | 运维与编辑审计。 |

正常停机须观察服务端完成世界保存及 CG 写入。进程内身份、计量采样和运行期故障登记重启后重新建立。损坏或更高版本的存储可能触发写入保护，先保留原文件再诊断。CG JSON 与区块存档是独立写入，故障注入时不能从 JSON 替换成功推断两者已共同落盘。

## 审查与回归矩阵

| 路径 | 应比较的证据 |
|---|---|
| 组生命周期 | 单维度与跨维度、负坐标、重叠拒绝、编辑回滚、组删除、票释放、重载；比较命令前后状态。 |
| 暂停与速度 | 有人/无人、0/非 0、原版外部票、整组部分就绪；逐 tick 记录实体位置、方块实体进度、随机刻、方块与流体计划刻。 |
| 延迟回放 | 将玩家操作和边界信号单独注入；比较恢复首 tick 的事件数及顺序、无暂停基线、长积压是否分帧。 |
| 精密红石 | 同一版本及地图比较不中断、原版卸载、CG 冻结、速度 0 后正常重启；记录活塞事件顺序、装置终态和下一周期。 |
| 配额与归属 | 各模式、准入失败、队伍迁移、审批重试、手工采样/实际采样、快速降级；比较持久化结果和计量。 |
| 兼容与协议 | Fabric 单跑、Lithium、C2ME、组合模式；核对 mixin 应用和运行结果。回执变化同步对照 cgmap 和 RCON。 |

先跑 [Gradle 构建与质量检查](BUILDING.md)，再在副本世界执行 [集成脚本](../tests/README.md)。记录源码提交、JAR SHA-256、Java/Fabric 与每个模组版本、世界种子或压缩包、观察值和完整复现步骤。区分编译成功、单测通过和实服通过。


## 变量与单位

| 字段 | 意义 |
| --- | --- |
| name、dimension、owner | 持久组名、维度 ID 和归属。运行实例身份使用 GroupRuntimeId。 |
| state、activate、speedPercent | 加载模式、接近激活开关、速度百分比。NORMAL 仍调节已加载成员。 |
| budgetChunks、randomTicks、dueTick、dueState | 区块上限（0 为不限）、随机刻配置（-1 为自动）、定时切换的维度刻与目标模式。 |
| runtime.active、holding | 组票与持有状态，计划刻门控和整组就绪须另核对。 |
| dutyCounter、dutyPhase、dutyTickNanos | 20 刻周期槽位、相位偏移和运行刻平滑成本（纳秒）。相位在周期边界改变。 |
| pendingShift、ShiftRegistry | 尚待结算暂停刻和区块级计划刻偏移。分别检查方块与流体容器。 |
| TurboTickContext.round | 当前组额外轮次。计划刻轮次与原版世界时钟用途不同。 |
| measuredPasses、executionPasses、share | 样本内的轮数、平均执行轮数和归因比例。采样内部纳秒，对外微秒，配额用毫秒。 |

## 实际运行与兼容

TurboService 推进计划刻、方块事件、实体与方块实体，原版随后运行普通轮。TurboEntityRoster 处理新生实体和跨组边界。TurboBlockEntityRoster 保留维度的 ticker 注册顺序，阶段中新注册的 ticker 从后续轮开始。DutyPhasePlanner 读取实际放行刻成本，用预测峰值安排相位。错相与配额计费使用不同聚合口径。

Lithium 的计划刻队列优化通过元数据关闭。LithiumHopperWakeup 在采集快照前唤醒开始加速的区块中的漏斗，LithiumHopperSleepMixin 在加速期间阻止它们再次休眠。普通组、熔炉和矿车沿用各自的 tick 路径。升级 Lithium 时要确认可选钩子真的命中。C2ME 重点核对主线程、异步发布就绪与保存顺序。Carpet 假人只执行动作，不提供玩家加载票，也不触发附近真人判定。命令和 JSON 回执变更须复核 CGMap 与脚本。

## 已知边界和待验证问题

| 类别 | 复核重点 |
| --- | --- |
| 暂停期间 | 同步边界更新仍可能引发变化。恢复首刻检查暂存事件的资格和顺序，区分原本计划刻与暂停期间新排入的刻。 |
| 存盘 | CG JSON 与区块存档分别保存，异常停机不保证完整恢复。正常重启复核是否重复投递。 |
| 调度性能 | 错相只分散不同组的完整运行刻，负载变化仍可导致尖峰，跨组信号相位也可能变化。单组计算分摊属于后续工作。 |
| 测试空白 | 极限 0t、跨维度传送、长期高负载、Carpet 的 hopperCounters 等可选规则以及其他模组版本尚未完整覆盖。 |

## 移植步骤

1. 为 1.21.1、1.20.1 各自建立目标分支，记录 Java、Fabric Loader、映射与依赖，先跑纯逻辑测试。
2. 对照 Mixin 描述符、注入语义与线程。先查维度时钟、计划刻收集与解包、实体和乘客、方块实体注册，再查票据、保存与重载。
3. 核对注册表、存储接口、旧数据读取、命令权限和聊天组件。使用目标版本的独立测试存档。
4. 用生产映射 JAR 跑纯 Fabric、Lithium、C2ME、Carpet 以及组合，覆盖 0/25/50/75/100/500%、红石及流体、跨区块物流、票据、配额和重启。先对比事件顺序和物料账，再测 MSPT。
5. 留存测试地图或最小脚本、版本表、基线、日志和 JAR 哈希，分别标记启动、语义、性能是否通过。
