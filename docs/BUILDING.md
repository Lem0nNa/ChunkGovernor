# 构建说明（ChunkGovernor 1.21.11）

本项目使用 **Fabric Loom 1.19.4 + Gradle Wrapper 9.9.2** 构建。

## 依赖

| 依赖 | 版本 | 用途 |
|---|---|---|
| 运行 Java | **21+** | 服务端运行（class 文件 release 21） |
| 构建 JDK | **25** | `build.gradle` toolchain |
| Gradle | 9.9.2（wrapper 自动下载） | 构建 |
| Fabric Loom | 1.19.4 | 构建 |
| Minecraft | **1.21.11** | 目标版本 |
| Fabric Loader | 0.20.1（元数据最低 0.20.0） | 加载器 |

“运行 Java 21+”和“构建 JDK 25”是两件事，不要混用。CI 使用 Temurin JDK 25 编译。

## 构建

Windows：

```powershell
.\gradlew.bat build
# 产物：build\libs\chunkgovernor-<version>.jar
# 当前版本：build\libs\chunkgovernor-1.0.1-1.21.11.jar
```

Linux/macOS：

```bash
./gradlew build
# 产物：build/libs/chunkgovernor-<version>.jar
```

只跑单元测试/质量闸门：

```powershell
.\gradlew.bat check
```

Windows 也可运行 `.\build.ps1` 或 `.\test.ps1`。两个入口分别委托给 `build` 和 `check`，并传回 Gradle 退出码。

版本号来自 `gradle.properties` 的 `mod_version`，不要从旧文档里抄固定 JAR 名。

## mappings

1.21.11 使用 Loom 的官方 mappings：

```groovy
mappings loom.officialMojangMappings()
```

不要套用 26.3 的 `noIntermediateMappings()` + `gradle/identity-mappings.tiny` 方案。

## 26.3 与 1.21.11 的关系

- 两个版本共用 1.1.0 功能与命令面；
- 1.21.11 是移植分支，不替换 26.3 的主源码；
- 两端 JAR **不能互换**：mixin 目标、mappings 和 Minecraft API 不同。

## 集成测试

需要一台可丢弃的 1.21.11 Fabric 测试服：

- RCON 地址/密码通过环境变量提供；
- 首轮单独使用 Fabric 与 ChunkGovernor；标准套件使用 `/cg testnear`，Carpet 仅用于旧脚本的可选场景；
- Lithium、C2ME 分别验证，组合环境另测；当前记录见 [tests/README.md](../tests/README.md)。

测试前备份世界；脚本会建/删临时组。

## GitHub Actions

`.github/workflows/build.yml` 使用：

- checkout；
- Temurin JDK 25；
- Gradle setup；
- `./gradlew build`；
- 上传 `build/libs/*.jar`。

Loom 会从 Mojang/Fabric Maven 下载 1.21.11，CI 需要能访问这些源。