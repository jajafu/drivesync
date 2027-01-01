# AGENTS.md

## 提交與發佈前必做事項

1. **更新版本號**
   - 提交前請務必更新 `app/build.gradle.kts` 中的預設 `appVersionName`（例如 `"1.0.3"` → `"1.0.4"`）。
   - `appVersionCode` 會自動依 `major * 10000 + minor * 100 + patch` 計算，若無特殊需求不需手動覆寫。
   - 若要發佈並觸發私人 Release 編譯，請同步建立並推送對應的語意化版本標籤 `vX.Y.Z`（例如 `v1.0.4`），以觸發 `.github/workflows/release.yml`。

2. **本地驗證**
   - 提交前請先執行單元測試與 Debug 建置確認無誤：
     ```powershell
     $env:JAVA_HOME = "C:\Program Files\Android\Android Studio1\jbr"
     .\gradlew.bat testDebugUnitTest assembleDebug
     ```

## 雙倉發佈架構注意事項

- 本公開倉庫不得提交任何金鑰庫（`.jks`）、密碼、Fine-Grained Token 或已簽章 Release APK。
- 簽章 APK 僅由 `.github/workflows/release.yml` 發佈至私人 Releases 倉庫。
