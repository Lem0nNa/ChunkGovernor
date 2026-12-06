# ChunkGovernor 1.0.1-1.21.11 发布说明

面向服主与玩家的中文发布说明。维护者发布步骤见 [RELEASE.md](https://github.com/Lem0nNa/ChunkGovernor/blob/main/docs/RELEASE.md)。

## 本版要点

- 新增原版治理锁 `/cg vanilla [off|throttle|strict]`：`throttle` 禁止超频（最高 100%），`strict` 仅允许 0% 冻结与 100% 原速；两种模式均锁定原版随机刻。
- 组进入加速前主动唤醒组内已休眠的 Lithium 方块漏斗；原速组与组外区块仍保留 Lithium 原有的漏斗休眠机制。
- `/cg dump` 补上组管理权限校验；静默模式存档改为临时文件 + 原子替换。
- 无归属区块的实体与方块实体跳过计时；Lithium 漏斗休眠归属查询改为 O(1) 缓存。
- 修复 Mixin 卫生与错误安全问题（`@Unique`、登录钩子异常捕获收窄）。

## 安装

1. 使用 Minecraft **1.21.11**、**Java 21+** 的 Fabric 专用服务端。
2. 安装 Fabric Loader **0.20.1**（元数据最低 0.20.0）。
3. 把 `chunkgovernor-1.0.1-1.21.11.jar` 放进服务端 `mods/`。
4. 移出同一 mod ID `chunkgroups` 的旧 JAR，避免重复加载。
5. 服务端本体不需要 Fabric API 或客户端模组；首次使用建议先备份/复制世界。

## 两个附件的区别

| 附件 | 用途 |
|---|---|
| `chunkgovernor-1.0.1-1.21.11.jar` | 直接放入服务端 `mods/` 的运行文件 |
| `ChunkGovernor-1.0.1-1.21.11-release.zip` | 完整发布包，含 JAR、源码和文档 |

## 兼容性

- Minecraft 1.21.11 / Fabric Loader 0.20.0+。
- 运行 Java 21+；源码构建 JDK 25。
- 数据版本 2 不变，旧世界的 `world/chunkgroups.json` 可继续使用；原版治理模式默认 `off`。
- 命令面保持兼容，新增 `/cg vanilla` 子命令；`speed` 等回执文本以当前版本为准。
- Lithium：仅加速组（>100%）使用定向漏斗唤醒适配，原速组与组外区块保留 Lithium 原有的休眠机制。
- 可选客户端 [CG Map](https://github.com/Lem0nNa/cgmap) 独立发布，安装前核对版本。

## 验证与限制

- 179 项单元测试全部通过（0 失败 / 0 错误 / 0 跳过）。
- Lithium + C2ME 同装实服：500% 投入 60 个圆石，首阶段产物 52 个石头，续跑排空收齐 60 个。
- OP 三态命令（off / throttle / strict）、非法速度与随机刻拦截、正常停服后 strict 保留均通过。
- 其他 0t 机器、跨维度传送、异常停机恢复仍需按具体机器验证；需要保持微时序的机器，请在副本中验证冻结恢复与正常停机重启。

## 校验

Release 附件包含 `SHA256SUMS.txt`。下载后按 `<hash>  <filename>` 核对 JAR 与 ZIP；也可以直接从 GitHub Release 页面重新下载复测。
