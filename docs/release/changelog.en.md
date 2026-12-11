# Changelog

**English** | [繁體中文](changelog.zh-TW.md) | [简体中文](changelog.zh-CN.md)

Manager versions follow Semantic Versioning and are independent of the Yggdrasil KPM module version. Android update ordering uses the separate, increasing `versionCode` in `version.properties`.

## [Unreleased]

## [1.1.1] - 2026-12-11

- Add global CA trust sync, live rule inspection and clearing for all UIDs, with per-UID path precedence and Yggdrasil 2.5.1 compatibility checks.

## [1.1.0] - 2026-12-08

- Add per-app user CA trust management with batch selection, shared UID handling, certificate details and live kernel rules.
- Publish CA aliases to both system and available APEX stores on Android 14 and later, allocating hash suffixes independently for Java and Flutter trust.
- Share one managed PEM per certificate across aliases, avoiding duplicate file creation failures while preserving update, removal and rollback behavior.

## [1.0.0] - 2026-11-27

- Manage arm64 syscall observation, hardware breakpoints, Hide DBG and Hide Maps.
- Provide browser consoles for syscall and HWBP events and backtraces.
- Bundle the standalone arm64 Yggdrasil module self-test.
- Add signed release builds, centralized Manager versioning and GitHub Actions verification and release workflows.
