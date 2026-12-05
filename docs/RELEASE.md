# 发布指南

将发布包 source 作为仓库根目录。选定 GitHub 分支、提交与 tag 后执行 Gradle build 和 check，核对 JAR 版本、生产映射、SHA-256，并用实际资产复测。当前 JAR 采用已验证的定向 Lithium 兼容构建。Windows 本地 Gradle 检查任务完成后退出阶段遇到 Preferences 权限错误，实测 JAR 经 TinyRemapper 转为生产映射。
