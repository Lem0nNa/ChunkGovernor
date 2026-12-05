# ChunkGovernor 命令总表（1.1.0）

> 所有命令以 `/cg` 开头。`<必填>`，`[可选]`。  
> 权限：**玩家**=任何玩家；**队员**=该组所属队伍的成员；**OP**=权限等级 ≥2；控制台/RCON 等同 OP。  
> 队伍名：`@玩家名` 是个人队；手动命令写 `"@名字"`（带引号）或省略 @ 写 `名字`；带空格的队名必须用引号，如 `"my team"`。面板按钮会自动加引号。

## 1. 面板 / 总览

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg` | 玩家 | 玩家打开我的队伍面板；控制台打开服务器面板 |
| `/cg my` | 玩家 | 我的队伍：配额、已用、组排行、服务器 MSPT |
| `/cg my top` | 玩家 | 我的组按消耗排序 |
| `/cg my groups` | 玩家 | 我的全部组；OP/控制台为全服 |
| `/cg my chunks <组>` | 队员/OP | 组的全部区块（可点击切换） |
| `/cg panel server` | OP | server 队面板 |
| `/cg panel team <队>` | OP/本队 | 队伍详情；按钮：额度 ±1、**±0.1**、设为 5/10、组列表 |
| `/cg panel group <组>` | 队员/OP | 组面板/地图 |
| `/cg admin` | OP | 服务器总览 + 入口按钮 |
| `/cg admin groups` | OP | 全服组列表 |
| `/cg admin chunks <组>` | OP | 组内全部区块 |
| `/cg help` | 玩家 | 中文命令帮助 |
| `/cg quiet [on\|off\|status]` | 玩家 | 静默开关：只看命令回执，不接主动推送（1.1.0 起） |

## 2. 组的创建 / 区块

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg new` | 玩家 | 自动命名并创建空组 |
| `/cg create <组>` | 玩家 | 建空组（归自己的队） |
| `/cg delete <组>` | 队员/OP | 删组（可撤销） |
| `/cg add <组>` | 队员 | 脚下区块加入 |
| `/cg remove <组>` | 队员 | 脚下区块移出 |
| `/cg addat <组> <x> <z>` | 队员 | 按区块坐标加入 |
| `/cg removeat <组> <x> <z>` | 队员 | 按区块坐标移出 |
| `/cg fillat <组> <x1> <z1> <x2> <z2>` | 队员 | 矩形加入（单次 ≤4096 区块） |
| `/cg fill <组> <x1> <z1> <x2> <z2>` | 队员 | 同上，带撤销 |
| `/cg toggle <组> <x> <z>` | 队员 | 在组内则移出，否则加入 |
| `/cg clear <组1> [组2 …]` | 队员 | 清空一个或多个组的区块（可撤销） |
| `/cg copy <源> <新组>` | 队员 | 复制区块/状态/速度/半径/随机刻 |
| `/cg merge <源> <目标>` | 队员 | 源组并入目标后删除源组（可撤销） |
| `/cg undo` | 玩家/OP | 撤销自己的操作/本队组操作；OP 可撤最后一条 |

## 3. 状态 / 速度 / 随机刻

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg pause <组>` | 队员 | 有人靠近运行，无人冻结（31 + gate） |
| `/cg resume <组>` | 队员 | 切到 always，受准入检查 |
| `/cg always <组>` | 队员 | 常加载（受配额/准入） |
| `/cg normal <组>` | 队员 | 不挂组票；speed>100 仍加速已加载区块 |
| `/cg unload <组>` | 队员 | 释放 CG 组票 |
| `/cg radius <组> <0-32>` | 队员 | PAUSED 激活半径（区块，0=sim+2） |
| `/cg speed <组> <0-500>` | 队员 | 速度（100 原版，200/500 加速，<100 减速） |
| `/cg randomtick <组> <auto\|0\|1\|2\|4\|5>` | 队员 | 组级随机刻倍率；0 停随机刻但 BE/实体继续 |
| `/cg randomtick <组>` | 队员 | 显示解析值/来源/全局模式 |
| `/cg randomtick mode <follow-speed\|vanilla-parity\|off>` | OP | 全局模式；`vanilla-parity`/`off` 会覆盖组设置（面板显示 `全局=...`，组值仍保存） |
| `/cg randomtick max <1-8>` | OP | auto 上限（默认 5，保持旧 500%=5×） |
| `/cg auto <组> <on\|off>` | 队员 | NORMAL 在靠近时由 CG 持票 |
| `/cg later <组> <秒> <状态>` | 队员 | 定时切换（1 秒–24 小时）；状态用 PAUSED、ALWAYS、NORMAL、UNLOADED |
| `/cg budget <组> <n>` | 队员 | 组区块上限（0=不限） |
| `/cg status [组]` | 玩家 | 看脚下区块或指定组 |
| `/cg list` | 玩家 | 当前维度的组 |

组面板动作：`/cg menu <组> pause|always|normal|add|remove|map|delete|s0|s25|s50|s100|s200|s500|rtauto|rt0|rt1|rt2|rt4|rt5`。

## 4. 队伍

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg team create <队> [ms]` | OP | 建队；`ms` 支持小数（0.1），0=限额0 |
| `/cg team delete <队>` | OP | 删队（server 不可删） |
| `/cg team join <队>` | OP | 自己加入 |
| `/cg team add <队> <玩家>` | OP | 在线玩家加入（会离开原队） |
| `/cg team remove <队> <玩家>` | OP | 静默移除 |
| `/cg team kick <队> <玩家>` | OP | 踢人并通知 |
| `/cg team invite <队> <玩家>` | OP/队员 | 邀请 |
| `/cg team accept` / `deny` | 被邀请人 | 接受/拒绝 |
| `/cg team leave` | 玩家 | 离开队伍；个人队空后删除 |
| `/cg team list` | OP | 全部队伍/额度/组/成员/邀请 |
| `/cg team info <队>` | OP | 队伍面板；普通玩家可用 /cg my |
| `/cg team own <组> <队>` | OP | 改组归属 |
| `/cg panel team <队>` | OP/本队 | 队伍管理面板（含 ±0.1 按钮） |

## 5. 配额 / 预算 / 申请

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg quota list` | OP | 总预算/池/预留/每队已用与额度 |
| `/cg quota set <队> <ms>` | OP | 手动额度，支持小数（如 `2.5`） |
| `/cg quota add <队> <±n>` | OP | 增减额度；支持 `+0.1`/`-0.1` |
| `/cg quota auto <队>` | OP | 回到“默认/人 × 人数” |
| `/cg quota default <值>` | OP | 默认/人，支持小数和 ± |
| `/cg quota pool <ms>` | OP | 可分配池（总预算=池+预留） |
| `/cg quota reserve <ms>` | OP | 预留 |
| `/cg quota budget <ms>` | OP | 总预算；0 可强制测试 |
| `/cg quota mode off\|soft\|enforce` | OP | 统计/告警降速/严格 |
| `/cg apply quota <ms>` | 玩家 | 申请追加额度（支持小数） |
| `/cg apply chunks <n>` | 玩家 | 申请追加区块上限 |
| `/cg apply group <名>` | 玩家 | 申请自动命名并创建空组 |
| `/cg apply [list]` | 玩家/OP | 查看待批 |
| `/cg apply approve <id>` / `reject <id>` | OP | 批准/驳回 |
| `/cg apply history` | OP | 已处理历史 |

## 6. 成本 / 诊断 / 运维

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg cost` | OP | 当前维度成本表；real 时显示 R/E/BE/S |
| `/cg cost <队或组>` | OP | 过滤队伍/组；**队伍名写 `"@名字"` 或 `名字`** |
| `/cg cost top [n]` | OP | 最贵的组 |
| `/cg cost json` | OP | 机器可读 JSON |
| `/cg cost real <on\|off>` | OP | 真实成本开关（默认 off；5 秒窗口采样 40%） |
| `/cg cost reset` | OP | 清空成本采样 |
| `/cg diag` | OP | 计数器：MSPT、guard/emergency、costReal/costSample、rt、schedIndex… |
| `/cg probe <x> <z>` | OP | 区块票/状态/门控诊断 |
| `/cg blocks <盒>` | OP | 方块分布（体积 ≤100 万） |
| `/cg count <盒> <方块>` | OP | 方块计数 |
| `/cg find <方块> <盒>` | OP | 找方块坐标 |
| `/cg mem` | OP | 堆内存 |
| `/cg sync` | OP | 重挂当前维度票 |
| `/cg reload` | OP | 重读 `chunkgroups.json`，不重启 |
| `/cg limit` / `limit chunks <n>` / `limit team <n>` | OP | 区块上限 |
| `/cg admin newgroup` | OP | 脚下建 server 组 |
| `/cg admin addchunk <组>` / `removechunk <组>` | OP | server 组脚下加/减区块 |
| `/cg top groups [n]` / `top chunks [n]` / `top teams [n]` | OP | 排行 |
| `/cg log [n]` | OP | 审计日志 |

## 7. 测试钩子（OP，正式服不用）

| 命令 | 说明 |
|---|---|
| `/cg selftest` | 内置冻结/恢复自检 |
| `/cg testnear <x> <z>` | 伪造附近有玩家 |
| `/cg testnearclear` | 清除伪造 |
| `/cg debug <x> <z>` | 区块加载/状态 |
| `/cg debug cost <组> <ms>` / `debug cost clear` | 注入/清除假成本 |

## 8. 5 秒策略（1.0.0 起，现行）

- 正常配额检查：**100 tick（5 秒）**，`overStrikes=2`；单窗口尖峰不降级。
- 快速跳闸：每 **20 tick（1 秒）** 检查，连续 3 次 >2× 总预算 → 最贵活跃组降一档，10 秒冷却。
- 真实成本：每 5 秒窗口开头/末尾各采 20 tick（40%）；`/cg diag` 的 `costSample` 看当前是否采样。
- 配置：`checkIntervalTicks/overStrikes/emergencyIntervalTicks/emergencyMsptFactor/emergencyStrikes`。

## 9. 静默与回执（1.1.0 起）

### 9.1 静默开关

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg quiet` · `/cg quiet status` | 玩家 | 查看自己的静默开关（默认 off） |
| `/cg quiet on` | 玩家 | 只收命令回执；不接收紧急降载、配额降级私信、超支提示、MSPT 告警 |
| `/cg quiet off` | 玩家 | 恢复接收主动推送 |

- 逐玩家生效，落盘 `world/chunkgroups-quiet.json`，重启后保留。
- 控制台 / RCON 没有聊天栏，执行时回"静默只对玩家生效"。

### 9.2 回执格式（写解析脚本时照这个来）

| 场景 | 回执形态 | 备注 |
|---|---|---|
| `pause` / `resume` | `paused <组>` / `resumed <组>`，玩家额外**补一份组面板** | 面板与 `/cg menu <组>` 同一份文本 |
| `always` | `group <组> is now always-loaded`，玩家补面板 | |
| `normal` | `group <组> is now normal`，玩家补面板 | |
| `unload` | `unloaded <组>`，玩家补面板 | |
| `speed` | `speed <组> = N%` | 组为 `normal` 时注明原版加载与已加载区块的调速行为 |
| 控制台 / RCON | **只有上面那一行，没有面板** | 脚本解析不会被多行输出打断 |

> 客户端 `cgmap` 靠这几条 + 面板首行 + `/cg list` 行对齐界面；改回执格式等于改协议，需要两端同时发版。

### 暂存计划刻恢复（OP）

- `/cg parked <区块X> <区块Z>` 显示当前维度中已加载区块的暂存方块刻、流体刻数量。
- `/cg parked <区块X> <区块Z> block|fluid recover <延迟tick> <条数>` 恢复指定类型的前一批。延迟为 1–1200 tick，每次至多 256 条。
- 对偏移溢出的条目，恢复命令从当前世界时间重新设定到期时间，按暂存顺序选取条目，并保留原优先级和同优先级的顺序编号。区块仍在门控、补时或所属组存在待确认故障时，须先解除阻塞。

## 补充命令与完整参数

以下子命令按本候选的 `CommandRoot` 及各子命令注册类核对。矩形的两个角点均为区块坐标，方块查询使用方块坐标。`<盒>` 依次展开为 `<x1> <y1> <z1> <x2> <y2> <z2>`。

| 命令 | 权限 | 说明 |
|---|---|---|
| `/cg menu [组 [动作]]` | 玩家／组管理者 | 打开菜单或执行组菜单动作。 |
| `/cg map <组> [中心X 中心Z [半径]]` | 组管理者 | 显示组地图。自定义中心默认半径 6，允许 1–12。 |
| `/cg dump <组> [page <页>]` | 组管理者 | 带分页的成员导出。 |
| `/cg createfill <组> <x1> <z1> <x2> <z2>` | 玩家 | 用矩形创建组，接受准入和范围校验。 |
| `/cg removefillat <组> <x1> <z1> <x2> <z2>` | 组管理者 | 从组内删除矩形成员。 |
| `/cg xorbit <组> <x1> <z1> <x2> <z2>` | 组管理者 | 翻转矩形成员，受其他组归属限制。 |
| `/cg state <状态> <组1> [组2 …]` | 组管理者 | 批量设置 pause、always、normal 或 unload。 |
| `/cg rename <旧名> <新名>` | 组管理者 | 改名。 |
| `/cg color <组> [颜色]` | 组管理者 | 查看或设置地图颜色，颜色可用 #RRGGBB 或 none。 |
| `/cg undo list [数量]` | 玩家／OP | 查看撤销记录。 |
| `/cg later <组> off` | 组管理者 | 取消延时切换。 |
| `/cg list json` | 玩家 | 机器可读组列表，遵循列表可见范围。 |
| `/cg panel my`、`/cg panel admin` | 玩家／OP | 对应个人和管理员面板。 |
| `/cg admin chunks <组> page <页>` | OP | 管理员区块列表分页。 |
| `/cg apply list json` | 玩家／OP | 机器可读申请列表。 |
| `/cg apply approve all` | OP | 批量审批待办。 |
| `/cg limit speed <0-500>`、`/cg limit rand <0-8>` | OP | 配置速度和随机刻上限。 |
| `/cg cost chunk <X> <Z>` | OP | 单区块成本。 |
| `/cg cost area <x1> <z1> <x2> <z2> [速度]` | OP | 矩形区域成本。 |
| `/cg ack <组>` | OP | 检查并确认组的计时故障，以命令给出的恢复条件为准。 |
| `/cg dup` | OP | 检查重复归属。 |
| `/cg debug <X> <Z> belist` | OP | 列出诊断区块的方块实体。 |
| `/cg log page <页>`、`/cg log cat <分类> [数量]`、`/cg log find <文本>` | OP | 翻页及分类、关键词检索。 |
| `/cg log group <组> [page <页>]`、`/cg log chunk <X> <Z> [page <页>]`、`/cg log by <名称> [page <页>]` | OP | 按组、区块或操作者查询。 |
| `/cg log since <分钟> [page <页>]`、`/cg log q <页> <查询式>` | OP | 按时间或复合条件查询。 |
| `/cg log stat`、`/cg log json [数量]`、`/cg log export` | OP | 日志统计、机器可读输出与导出。 |

