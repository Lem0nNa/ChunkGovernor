# 发布 Runbook（维护者）

面向维护者的 ChunkGovernor 1.21.11 发布流程。当前发布标识：`1.0.0-1.21.11`，Release 标签：`v1.0.0-1.21.11`。

## 1. 发布前检查

- [ ] 确认 `gradle.properties` 的 `mod_version=1.0.0-1.21.11`、`minecraft_version=1.21.11`、`loader_version=0.20.1`。
- [ ] 确认 README、CHANGELOG、`docs/RELEASE-NOTES-ZH.md` 的版本号一致。
- [ ] 确认没有“候选”“rc”措辞；正式 Release 不勾选 pre-release。
- [ ] 在副本世界跑一次 `/cg list`、`/cg status`、`/cg diag` 冒烟。
- [ ] 涉及 500% 的改动，用隔离存档按投料/排空/收产物复测，不直接在生产服试。
- [ ] 确认根目录没有提交 JAR/ZIP；构建产物只走 Release。

## 2. 标准构建与打标

```powershell
.\gradlew.bat check
.\gradlew.bat build
Get-FileHash .\build\libs\chunkgovernor-1.0.0-1.21.11.jar -Algorithm SHA256
```

Linux/macOS：

```bash
./gradlew check
./gradlew build
sha256sum build/libs/chunkgovernor-1.0.0-1.21.11.jar
```

构建要求 **JDK 25**；运行只要求 **Java 21+**。版本号来自 `gradle.properties`，不要把旧 JAR 名写死在脚本里。

```powershell
git add README.md CHANGELOG.md docs
git commit -m "Prepare 1.0.0-1.21.11 release"
git push origin main
git tag v1.0.0-1.21.11
git push origin refs/tags/v1.0.0-1.21.11
```

如果 tag 已存在，不要 force-move；新建补丁版本标签。

## 3. 资产校验与上传

发布资产：

```text
build/libs/chunkgovernor-1.0.0-1.21.11.jar
ChunkGovernor-1.0.0-1.21.11-release.zip
SHA256SUMS.txt
```

生成校验文件：

```powershell
Get-FileHash .\chunkgovernor-1.0.0-1.21.11.jar -Algorithm SHA256
Get-FileHash .\ChunkGovernor-1.0.0-1.21.11-release.zip -Algorithm SHA256
```

`SHA256SUMS.txt` 使用 `<hash>  <filename>` 两空格格式。上传后从 Release 页面重新下载一次，核对 JAR 能启动、README 与仓库一致。

```powershell
gh release create v1.0.0-1.21.11 `
  .\chunkgovernor-1.0.0-1.21.11.jar `
  .\ChunkGovernor-1.0.0-1.21.11-release.zip `
  .\SHA256SUMS.txt `
  --repo Lem0nNa/ChunkGovernor `
  --verify-tag `
  --title "ChunkGovernor 1.0.0 for Minecraft 1.21.11" `
  --notes-file .\docs\RELEASE-NOTES-ZH.md
```

仅在发布说明里保留附件用途差异：JAR 直接进 `mods/`，ZIP 是含源码/文档的完整发布包。不要在仓库根目录提交这两个二进制。

## 4. 已知环境问题

- **Windows Gradle Preferences 权限**：本地 `check` 结束后可能在退出阶段报 Preferences 权限错误。先确认 `build/libs` 产物存在、`gradlew check` 已成功；不要把该退出错误当成编译失败。
- **定向 Lithium 兼容构建**：当前 JAR 的 Lithium 漏斗休眠适配只对加速组生效；验证时同时覆盖“装 Lithium”和“不装 Lithium”两组对照。
- **映射**：1.21.11 使用 `loom.officialMojangMappings()`；不要套用 26.3 的 identity mappings。发布前用实际 JAR 启动一次，确认没有 mixin remap 错误。
- **CI**：Actions 使用 Temurin JDK 25，需要能访问 Mojang/Fabric Maven。