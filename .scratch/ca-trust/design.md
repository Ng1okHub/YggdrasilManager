# CA trust 管理模組

延續 HideDBG 的 Material 3 色彩、圓角、App icon 與搜尋／篩選方式；主動作是多選 App 後同步 CA。選取以完整 Android UID 為單位，共用 UID 同步選取，已選項目優先顯示；已套用項目次之。

兩個頁籤分開處理「目標 App」與「使用者 CA」。底部保留選取數量、同步及移除操作，搜尋和 App 清單共用捲動區，適應手機窄螢幕與橫向低高度。載入、處理中、讀取失敗、空清單、過期與無法解析 CA 都有明確狀態。

動效沿用 Material 控制項回饋，加入選取底色過渡、清單排序移動與進度列顯示／收合。未加入裝飾圖像；App icon 與實際 CA 資料是主要視覺內容。保留必要的共用 UID、停止／重啟 App 和權限修復說明。

底層參考來源：`C:/Users/Administrator/Desktop/Yggdrasil/yggdrasil_ca_client.cpp` 與 `yggdrasil_ca_paths.h`，逐位元組複製至 `app/src/main/cpp/`，以 `ygg_ca_manager.cpp` 包裝 root CLI 與只讀 inventory protocol。CA ABI 與 header 版本同步至 2.5.0；自測的版本比對因而跟隨新 ABI。

驗證重點：選取排序、搜尋與篩選保留選取、共用 UID 去重、重新讀取核心、不自動重播設定、批次部分失敗、讀回失敗顯示未知、空 CA 清單仍可移除規則、已安裝 CA 與 managed PEM 指紋一致。

驗證紀錄：相關 18 項 unit tests 連跑三次通過，Android lint 無 error，Debug APK 已打包；APK 中的 arm64 CA client 與產出資產逐位元組一致，兩個參考來源檔也保持一致。裝置於工作期間離線，尚未取得實際畫面、進行裝置操作或獨立視覺評審；未驗證實際視覺，無視覺評分。沒有新增裝飾性文案，初稿未另外刪減文字。

## 2026-12-08 App card 調整

- 使用者與任務：在 Pixel 6 的 1080 × 2400 螢幕中搜尋與多選 App。
- 主角與主動作：App 名稱優先，整張卡片切換選取；規則查看降為 UID 同列的狀態文字與箭頭。
- 基線與偏離：沿用 HideDBG 的 icon／文字／勾選配置，移除撐高卡片的獨立 TextButton。
- 方向：緊湊且對齊的三行 App 清單，縮減垂直空白；長狀態與共用 UID 可自然換行。
- 字體與色彩：沿用 Material 3；名稱使用 titleMedium，package name 與 UID 降為輔助色；未套用使用中性色，已套用保留 primary，無法讀取的 alias 使用 error。
- 動效與狀態：保留選取底色過渡、checkbox 回饋與選取置頂移動；規則入口有獨立語音標籤與點擊回饋。

已安裝 Debug APK 並在實機確認一般、選取、多選、長名稱及 130% 字體狀態；字體設定已還原為 100%。APKPure 的卡片由 314px 縮至 231px。實測選取／取消選取，以及從狀態入口開啟規則詳情；查看詳情保留選取。Kotlin 編譯與 Android lint 通過，沒有 CaTrustScreen 的 lint 問題。本次為局部視覺修改，由主 Agent 對實機截圖自檢，未獨立評審。

截圖：`app-card-comparison.png` 為前後比較，`card-after.png` 為最終畫面；`card-selected.png`、`cards-multiselect.png`、`cards-list.png` 與 `cards-large-font.png` 保留各狀態證據。未修改 CA 同步或移除邏輯。

## 2026-12-10 全局 CA 規則

1. 使用者與任務：沿用 Android 手機介面，從目前使用者的 CA 清單發布全局規則，無需逐一選取 App；參考既有 Pixel 6 畫面。
2. 主角與主動作：新增「全局規則」頁籤，首屏顯示範圍與即時規則，底部固定「同步全局 CA」，清除使用次要按鈕。
3. 基線與偏離：保留現有 App 多選、搜尋、共用 UID 與兩種按鈕層級；全局使用獨立 scope，避免把全選 App 誤當全局。
4. 方向：以即時規則為主體，App 頁面加入可前往全局頁籤的狀態列；規則詳情按 virtual path 處理 UID 優先。
5. 字體、色彩、主視覺：沿用 Material 3 的 titleMedium、bodyMedium、labelLarge 與 surfaceContainerLow；使用既有主色與錯誤色，無新增圖像或視覺系統。
6. 動效與狀態：沿用進度列收合、App 選取底色與排序動效；全局處理載入、未套用、已套用、未知／重試、空 CA 與操作後讀回。

底層對照 `C:/Users/Administrator/Desktop/Yggdrasil/` 的 2.5.1 原始碼，同步 CA client 與 ABI header，保留 Manager 的 thread-local 輸出擷取。全局同步明確指定目前使用者的 source-dir，不傳 repair-permissions；managed-dir 沿用 client 全局預設，清除時不觸及各 UID 的副本。原生入口在全局操作前檢查版本，避免舊核心把 sentinel 當成普通 UID 而誤報全局套用成功。

本次沿用既有頁面與局部元件風格，由主 Agent 檢查程式與既有基線截圖；未執行測試、未操作裝置 CA，未驗證實際視覺，未獨立評審，無視覺評分。

編譯紀錄：以 Android Studio JBR 執行 :app:compileDebugKotlin 與 :app:externalNativeBuildDebug，Kotlin／AIDL 與 arm64 C++ 編譯通過；git diff --check 通過。未新增或執行測試案例，僅補齊既有 fake operations 的介面實作。
