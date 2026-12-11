# 更新紀錄

[English](changelog.en.md) | **繁體中文** | [简体中文](changelog.zh-CN.md)

Manager 版本遵循語意化版本規範（SemVer），與 Yggdrasil KPM 模組版本分開管理。Android 更新順序由 `version.properties` 中獨立且遞增的 `versionCode` 決定。

## [尚未發佈]

## [1.1.1] - 2026-12-11

- 新增套用所有 UID 的全局 CA trust 同步、即時規則檢視與清除，支援 UID 專屬路徑優先與 Yggdrasil 2.5.1 相容性檢查。

## [1.1.0] - 2026-12-08

- 新增每 App 使用者 CA trust 管理，支援批次選取、共用 UID 處理、憑證詳情與即時核心規則檢視。
- Android 14 以上同時發布 system 與存在的 APEX CA alias，各目錄獨立分配 hash suffix，支援 Java 與 Flutter 信任。
- 同一憑證的多條 alias 共用一份 managed PEM，修復重複建立檔案失敗，並保留更新、移除與失敗回滾行為。

## [1.0.0] - 2026-11-27

- 管理 arm64 系統呼叫觀察、硬體斷點、Hide DBG 與 Hide Maps。
- 提供瀏覽器控制台，檢視系統呼叫與 HWBP 事件及呼叫堆疊。
- 內附可獨立執行的 arm64 Yggdrasil 模組自測程式。
- 新增簽名 release 建置、集中式 Manager 版本管理，以及 GitHub Actions 驗證與發佈流程。
