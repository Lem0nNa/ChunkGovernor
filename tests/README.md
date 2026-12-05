# Minecraft 1.21.11 验证

## 本地构建与自动化检查

使用 JDK 25 和仓库内的 Gradle Wrapper 9.9.2。Windows：

```powershell
.\build.ps1    # Gradle build，生成 build/libs/chunkgovernor-1.21.11-1.1.0.jar
.\test.ps1     # Gradle check，执行 JUnit、JaCoCo、Checkstyle 和 SpotBugs
```

Linux/macOS 用 `./gradlew build` 或 `./gradlew check`。只运行 JUnit 可用 Gradle 的 `test` 任务。
JUnit XML 在 `build/test-results/test/`，覆盖率报告在 `build/reports/jacoco/test/`。
GitHub Actions 执行同一个 `build` 任务。服务端回归独立运行。

## Fabric 隔离服回归

使用 Minecraft 1.21.11、Fabric Loader 0.20.1、Java 25 和刚构建的 JAR。
使用可丢弃的世界，脚本会修改方块、临时组和存档。启用 RCON，仅从本机连接，
设置 `pause-when-empty-seconds=-1`，保持空服运行。标准用例使用 `/cg testnear` 模拟
距离判断，单独的 Carpet 假玩家用例需要对应版本的 Carpet。

在仓库目录设置环境变量后，按顺序执行：

```powershell
$env:CG_RCON_HOST = '127.0.0.1'
$env:CG_RCON_PORT = '25591'
$env:CG_RCON_PASSWORD = '<测试服密码>'
$env:PYTHONUTF8 = '1'
python tests/cgtest_v1.py
python tests/capcheck.py
python tests/leakcheck.py
```

| 脚本 | 验收 |
|---|---|
| `cgtest_v1.py` | 22 项，覆盖模式、冻结恢复、速度、半径、跨维度及原版 `/reload` |
| `capcheck.py` | 9 项，覆盖操作范围阈值和控制台命令；普通玩家权限需单独测 |
| `leakcheck.py` | 3 项，覆盖 NORMAL 无人时撤票及 PAUSED 冻结 |

脚本失败时返回非零退出码。RCON 客户端适合短响应，查询超长输出时应换用支持多包的客户端。

### 停服和重载

以下两阶段必须指向同一个全新测试世界。先执行：

```powershell
python tests/lifecycle_12111.py before --world <测试世界目录>
```

脚本验证错误配置被拒绝且未被自动保存覆盖，并布置冻结中的流体刻。正常停服并用同一 JAR、同一世界重启后执行：

```powershell
python tests/lifecycle_12111.py after --world <测试世界目录>
```

第二阶段验证流体刻保持冻结、解冻后执行，以及定时模式切换完成后在磁盘上清除预约。

### F13 修复复验

在全新的隔离世界运行 `python tests/f13_repair_12111.py before --world <测试世界目录>`。
该阶段复验混合加载组解冻、重载、清空、预约撤销，并临时阻挡临时文件路径，验证预约补存、合并失败回滚与撤销重试。
正常停服并重启同一世界后，运行 `python tests/f13_repair_12111.py after --world <测试世界目录>`，
验证未加载区块的偏移欠账随干净停服保留，区块加载后结算并从存档移除。

### 覆盖范围

- JUnit 覆盖批量操作边界、成本空闲衰减、NORMAL 计费投影、计划刻单次计费、组去重、门控时间轴、逐容器偏移、票据重试、保存结果及日志世界隔离。
- 定时切换失败路径、Undo 的端到端权限和快照恢复，以及 F06/F07 的实服故障注入仍需要专项验收。
- `entity_bench2.py`、`freeze180.py` 和成本采样计划用于性能专项。负载基准和兼容性验证单独记录。

### 线程归属

用新的隔离世界启动，设置 JVM 参数 `-Dchunkgovernor.traceTickThreads=true` 后运行
`python tests/thread_12111.py`。脚本会建组、设置加速、放置方块实体与流体并生成实体。
`/cg diag` 的 `tickThread` 和 `workerSkipped` 分别列出观察到的服务器线程钩子和被跳过的工作线程钩子。
启用 JVM 参数后，服务端日志记录每种线程归属首次命中时的调用栈。

| Minecraft 1.21.11 / Fabric Loader 0.20.1 组合 | F12 结果 |
|---|---|
| Fabric + ChunkGovernor | 7 个钩子全部在 Server thread |
| Fabric + Lithium 0.21.4 + ChunkGovernor | 7 个钩子全部在 Server thread |
| Fabric + C2ME 0.3.6.0.0 + ChunkGovernor | 7 个钩子全部在 Server thread |
| Fabric + Lithium 0.21.4 + C2ME 0.3.6.0.0 + ChunkGovernor | 7 个钩子全部在 Server thread |

以上为小型隔离世界、默认模组配置下的线程证据。ChunkGovernor 通过模组元数据关闭 Lithium 的
`mixin.world.tick_scheduler`，因为这项优化会替换计划刻容器及其保存路径。
计量、归属快照与随机刻补跑使用服务器线程。若被测钩子出现在其他线程，ChunkGovernor 记录诊断并保留该调用的原版执行。
