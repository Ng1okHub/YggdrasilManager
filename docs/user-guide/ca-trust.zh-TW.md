# CA trust

需要 Root 權限，以及支援 CA trust ABI v1 的 Yggdrasil（2.5.0 起）；全局功能需要 Yggdrasil 2.5.1 以上。

1. 在 Android 設定中安裝使用者 CA。
2. 開啟 YggdrasilManager → 功能 → CA trust。
3. 在「目標 App」依名稱或 package name 搜尋，可選取多個 App；選取項目排在前方。共用 UID 的 App 會一起選取及套用。
4. 先停止目標 App，再按「同步 CA」。同步會以目前 Android 使用者的 CA 清單取代各選取 UID 的既有規則。
5. 確認後重新啟動目標 App。

同步確認視窗預設勾選「修復 CA 目錄權限與 SELinux label」，使用 client 的 `--repair-permissions`：將預設使用者 CA 目錄設為 0755、憑證設為 0644，並執行 `restorecon`。如果已自行管理權限，可取消勾選。

Android 14 以上預設同時發布 `/system/etc/security/cacerts` 與存在的 `/apex/com.android.conscrypt/cacerts` alias，讓 Java／Conscrypt 與仍讀取 system 目錄的 Flutter 共用 CA。兩個目錄分別分配可用的 hash suffix；同一憑證共用一份 managed PEM，因此 alias 數量可能多於憑證數量。CLI 指定 `--system-dir` 時只發布指定目錄。

「使用者 CA」顯示目前 Android 使用者已安裝的 CA、有效期限、是否已加入全局規則，以及已查詢的 UID 中有多少個含有此 CA（合併專屬與全局規則）。UID 數量只涵蓋已查詢的 UID。點選 CA 可查看 Subject、Issuer、SHA-256 與來源路徑。無法解析的檔案會保留在清單並標示錯誤；Android 的空白 CA slot 不會列為憑證。

開啟頁面時會讀取全局規則，但不會遍歷所有 App 的 UID 專屬規則。選取 App 或點選其規則狀態時，才查詢該 UID；共用 UID 的 App 共用查詢結果。尚未查詢的 App 會標示「尚未查詢」。重新整理會清除快取，並重新讀取全局規則、目前選取的 UID 與開啟的規則詳情。

點選 App 的規則狀態，可查看 UID 專屬規則與未被覆蓋的全局規則，包括核心回報的 virtual path、backing path 與 backing CA 的 SHA-256。同一 virtual path 以 UID 專屬規則優先，其餘全局規則仍會生效。已安裝清單與 managed PEM 副本使用憑證指紋比對，不依賴檔名或 hash suffix 相同。無法讀回核心時，介面顯示「規則狀態未知」並保留錯誤，可在規則詳情中重試。

「移除專屬規則」會清除選取 UID 的 alias 與 managed PEM 副本，保留 Android 已安裝的使用者 CA；既有全局規則仍會生效。批次操作以 UID 為單位；部分失敗時會保留選取、顯示各項錯誤，並只重新讀回本次操作 UID 的規則。

在「全局規則」頁籤可查看即時全局 alias，或按「同步全局 CA」，以目前 Android 使用者已安裝的 CA 取代全局規則。這是一次全局發布，套用所有 UID，包含系統 App 與其他 Android 使用者，不需要逐一選取 App。來源明確使用 `/data/misc/user/<目前使用者 ID>/cacerts-added`；managed PEM 使用 client 的全局目錄 `/data/misc/user/0/cacerts-added/.yggdrasil-pem-global`，與 UID 專屬副本分開。

全局同步不支援 `--repair-permissions`，確認視窗不提供權限修復選項。managed CA 目錄的完整路徑與憑證必須可由所有目標 UID 讀取，並通過其 SELinux 與 mount namespace 限制；核心不會繞過這些檢查。變更前先停止受影響的 App，完成後重新啟動。

「清除全局規則」只移除全局 alias 與全局 managed PEM 副本，保留各 UID 的專屬規則及 Android 已安裝的使用者 CA。即使使用者 CA 清單為空或讀取失敗，仍可清除已確認讀取成功的全局規則。全局讀取失敗會顯示未知並提供重試，不將失敗當成未套用；操作後也會重新讀回核心狀態。Manager 不會把批次勾選所有 App 當成全局規則。

新增或移除使用者 CA 後，需重新同步。核心規則在重新開機或重新載入模組後需重新套用；Manager 開啟頁面時只讀取現況，不自動重播設定。CA alias 不會繞過 certificate pinning；使用自訂 trust store 的 App 也可能不採用這些 CA。
