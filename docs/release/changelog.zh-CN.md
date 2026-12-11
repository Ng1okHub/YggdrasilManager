# 更新日志

[English](changelog.en.md) | [繁體中文](changelog.zh-TW.md) | **简体中文**

Manager 版本遵循语义化版本规范（SemVer），与 Yggdrasil KPM 模块版本分开管理。Android 更新顺序由 `version.properties` 中独立且递增的 `versionCode` 决定。

## [尚未发布]

## [1.1.1] - 2026-12-11

- 新增面向所有 UID 的全局 CA trust 同步、实时规则查看与清除，支持 UID 专属路径优先与 Yggdrasil 2.5.1 兼容性检查。

## [1.1.0] - 2026-12-08

- 新增每 App 用户 CA trust 管理，支持批量选择、共享 UID 处理、证书详情与实时内核规则查看。
- Android 14 及以上同时发布 system 与存在的 APEX CA alias，各目录独立分配 hash suffix，支持 Java 与 Flutter 信任。
- 同一证书的多条 alias 共用一份 managed PEM，修复重复创建文件失败，并保留更新、移除与失败回滚行为。

## [1.0.0] - 2026-11-27

- 管理 arm64 系统调用观察、硬件断点、Hide DBG 与 Hide Maps。
- 提供浏览器控制台，查看系统调用与 HWBP 事件及调用栈。
- 内置可独立运行的 arm64 Yggdrasil 模块自测程序。
- 新增签名 release 构建、集中式 Manager 版本管理，以及 GitHub Actions 验证与发布流程。
