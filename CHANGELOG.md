# 更新日志

## 1.0.0-1.21.11

- 发布包使用 ASCII 文件名。
- 方块实体计量使用 WrapOperation。
- 周期保存仅在持久状态变化时写盘。


## 1.21.11 合并修复候选

- 冻结期间保留受控计划刻剩余延迟，恢复时结算方块刻与流体刻。
- 暂存并持久化门控方块事件，在首个符合条件的 tick 回交原版。
- 更新运维手册、完整命令索引与维护审查指南。

以下为历史记录。


最新版本在最上面。

---

## 1.1.0+1.21.11 — 1.21.11 移植版

- 功能与 1.1.0 对齐：静默模式、状态回执、守卫修复、计划刻时间轴、成本计量。
- 构建切换为 Minecraft 1.21.11 + 官方 mappings；mixin/API 按 1.21.11 适配。
- jar：`chunkgovernor-1.21.11-1.1.0.jar`。

## 1.1.0+26.3 — 重构收口 + 三个实测缺陷修复 + 静默模式（2026-11-27）

> **版本号说明**：本仓库上一个公开版本是 `v1.0.0`。本版是 `1.1.0`，包含结构性重构、缺陷修复，
> 并新增 `/cg quiet`、调整状态/速度回执格式。
> 请先移出旧的 `chunkgroups-*.jar`，不要与新版本混放（同一 mod id 会冲突）。

### 一、新增：静默模式 `/cg quiet`

给"用图形客户端时不想让聊天栏被刷屏"的玩家一个开关。核心是把**主动推送**和**命令回执**拆开：

| 命令 | 说明 |
| --- | --- |
| `/cg quiet` · `/cg quiet status` | 查看当前开关 |
| `/cg quiet on` | 开启：不接收模组的主动推送 |
| `/cg quiet off` | 关闭（默认） |

- 新增 `core/Quiet`：每玩家一份开关，落盘 `world/chunkgroups-quiet.json`，`onServerStarted` 时恢复。
- 新增 `core/Say`：`broadcast` / `to` 成为主动推送的**唯一出口**，静默玩家不接收。
- 已接入的推送点：配额守护紧急降载、配额降级私信、超支提示、`ServerLoad` 的 MSPT 告警。
- **命令回执不走 `Say`** —— 这是"聊天栏安静、客户端照常取数"能同时成立的关键：
  客户端的数据源是回执，不是广播。
- 控制台 / RCON 没有聊天栏，执行时直接回"静默只对玩家生效"。

### 二、变更：状态变更后回一份权威面板

`pause` / `resume` / `always` / `normal` / `unload` 成功后，**对玩家**调用 `Menu.panel(src, group, true)`
补一份组面板；控制台 / RCON **保持一行回执不变**（脚本解析不受影响）。

`speed` 回执统一为 `speed <组> = N%`；组为 `normal` 时追加
"原版组不受速度影响：要真加速先用 `/cg pause <组>`"。

> 为什么改：以前只回一行 `paused <组>`，而客户端镜像只认"面板首行"和"列表行"，
> 认不出单行回执 → 服务端已经变了、界面还显示旧状态，观感就是"操作没生效"。

### 三、修复：守卫不再把 `normal`（原版）组冻住

- **现象**：新建组 → 点加速 → 过一会儿组变成"冻结"，客户端还显示"原版"。
- **根因**：`Quotas.mitigate` / `emergencyMitigate` 把 `normal` 组当成可降速对象，
  按 `500→200→100→50→0` 走完阶梯后返回 -1，于是 `setState(PAUSED)`。
  原版组**没有速度把手**，唯一的降级手段就是把它冻住 —— 玩家从未要求过这个副作用。
- **修法**：两处候选筛选都加 `state == NORMAL → continue`，原版组不再进入降级阶梯。
- **证据链**：审计日志里 `18:01:45~47` 的一串 `speed 275%→500%`（每 25% 一档，是客户端按钮发的）
  与 `18:01:48` 的一条**独立** `state NORMAL -> PAUSED` 是两件事，时间上相邻造成了因果错觉。

### 四、修复：三处"静默型"结构缺陷

| 位置 | 原来的问题 | 现在 |
| --- | --- | --- |
| `core/GroupSnapshot` | 只存 9 个分量，漏了 `name / budgetChunks / dueTick / dueState`。删组撤销后配额上限变 0（= 不限）、预定的定时切换被取消 | 扩成 **13 分量 record**，并加两条结构性测试：反射遍历 `Groups.Group` 的持久字段，要求每个都在快照里有同名分量（反向再防拼错） |
| `core/DimIds` | 维度 id 用字符串 `==` 比较，永不命中（跨维度挂票失效的根） | 抽成纯函数 + intern 缓存，可单测 |
| `core/Cooldown` | 面板冷却表只增不减 | 抽成纯函数，按 UUID 可测，带上限 |

### 五、重构（行为等价，为"可测"服务）

- 写路径收口：`GroupEditor` 统一状态/速度/半径/删除的 quota、audit、undo、ticker 调用；
  `ChunkOps` 成为区块增删的**唯一实现**（归属冲突、体积上限、配额准入、加票、落盘、撤销、审计都在里面）。
- 命令层拆分：`CommandRoot` 分成 `playerCommands()` / `adminCommands()`；
  `QuotaCommands` 拆成 `TeamCommands` / `QuotaAdminCommands` / `CostCommands`。
- 门面化：`Groups` 回归纯门面；`GroupTicker.tick` 对 `refresh` / 采样 / flush / 守护各自 try 隔离，
  单点异常不再中断整 tick。
- 删死代码：`TicketService.shift` / `reanchor`、`Diag.reanchoredTicks`、HOLD/33 整条链路、
  `Group.warming`、重复的 `Fmt.bar` 实现。

### 六、质量闸门（本版起 `check` 就是发布门槛）

| 项目 | 结果 |
| --- | --- |
| checkstyle | `maxErrors=0`、`maxWarnings=0`（info 级不计入） |
| SpotBugs | 0 缺陷（`spotbugsMain` 挂进 `check`） |
| JUnit 5 | **23 个用例**，全部通过 |
| JaCoCo | 纯逻辑类行覆盖门槛 ≥90%（`Cooldown 100%` / `GroupSnapshot 100%` / `DutyMath 100%` / `Fmt 100%` / `NearGroups 97%` / `DimIds 94%`） |
| 构建 | `gradlew check --rerun-tasks` → BUILD SUCCESSFUL |

静态分析真扫出来并修掉的问题：10 个只写不读的死字段、3 处 dead store、
6 处 `getPlayer()` 双调用 NPE 隐患、2 处 `getParent()` 可能为 null、
`Math.max` 写在循环条件里每轮重算、12 处无用 import、1 处超长行。

### 七、真机验证

- 服务端启动：`ChunkGovernor 26.3 initialised` / `Done (0.330s)` / `loaded 5 group(s)` / RCON 25591。
- RCON 路径：`cg quiet`（控制台）回"静默只对玩家生效"；临时组 `create → pause → always → speed 175 → delete`
  全部成功，回执分别是 `paused tmpchk` / `group tmpchk is now always-loaded` / `speed tmpchk = 175%`，
  **没有**因为面板回显把 RCON 输出变成多行。
- 审计链完整（`world/chunkgroups-audit.log` 五条连续记录）。

### 八、兼容性与升级

- **数据版本 2 不变**，`world/chunkgroups.json` 路径与字段不变，可直接用旧世界。
- **命令面只增不减**，旧命令语法全部保留；`speed` 回执文本有变（有解析脚本的话改一下）。
- **RCON 输出不变**，仍是单行。
- 升级方式：停服 → 移出旧的 `chunkgroups-*.jar` → 放入 `chunkgovernor-26.3-1.1.0.jar` → 启动。
- 配套客户端：`cgmap 1.1.0`（首次公开发布）。

### 九、已知限制（不修 / 待定）

- **配额 `ENFORCE` 下 `always` 仍可能被拒**（如 `超出队伍配额：需要 1.20ms，配额 0.10ms`）——这是既定策略，本版只让它"说得清楚"，没有放宽。
- 面板回显会增加聊天输出体积（每次状态变更多一块面板）；要压缩得两端同时改格式，**本版没做**。
- 覆盖率门槛仍是**白名单**：新增纯逻辑类若不加进 `jacocoTestCoverageVerification` 的 include 就免检。彻底解法是收进独立包，本版没做。

---

---

## 1.0.0+26.3 — 首个公开发布

- 组级冻结：`PAUSED` = 区块保持 31 + 100% 门控（不降等级，结构上不产生 32）。
- 加速：随机刻 / 计划刻 / 方块实体 / 非玩家实体，200% = 2×，500% = 5×。
- 四种模式：`pause` / `always` / `normal`（可 `auto`）/ `unload`。
- 激活半径可配置（默认 2 区块），离开 40 tick 宽限；登录救援；维度隔离。
- 面板：按钮 + 13×13 地图，点击强制刷新。
- 持久化：`chunkgroups.json`（原子写入）。
- 诊断：`/cg status`、`/cg probe`、`/cg diag`。

---

