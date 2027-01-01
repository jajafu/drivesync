# DriveSync — Android Google Drive 定時自動同步 App

這是一個原生 Android（Kotlin + Jetpack Compose）開源應用程式，可以讓您的手機**每隔 1～60 分鐘**自動與 Google Drive 上的指定**資料夾**或**單一檔案**進行同步，並支援**程式碼公開 + 私人 Repo 發佈 APK 自動更新**的雙倉安全架構。

## 主要功能

- **多組同步任務**：可建立多個手機與 Google Drive 的配對，分別選擇「資料夾」或「單一檔案」。
- **彈性同步方向**（每個任務獨立設定）：
  - **雙向同步**（手機 ↔ Google Drive）
  - **僅上傳**（手機 → Google Drive 自動備份）
  - **僅下載**（Google Drive → 手機自動同步）
- **智慧雙軌背景排程（1～60 分鐘）**：
  - **小於 15 分鐘（1～14 分鐘）**：自動啟用 Android `dataSync` 前景服務（常駐低打擾通知 + WorkManager 守護 + 開機自動恢復），避免被 Android Doze 休眠殺掉。
  - **15 分鐘以上（15～60 分鐘）**：自動切換至 Android `WorkManager` 省電背景排程，無需常駐通知。
- **衝突處理策略**（預設：較新檔案覆蓋較舊檔案）：
  - 較新檔案覆蓋較舊檔案（依修改時間判斷，含 2 秒誤差容許與 MD5 內容比對）
  - 保留兩份（自動加上 `_conflict_時間戳記` 後綴）
  - 以手機端為主 / 以雲端為主
- **安全性與便利性**：
  - 串流式續傳上傳（Google Drive Resumable Upload）與暫存檔原子下載，不爆記憶體。
  - 支援「僅在 Wi-Fi 下同步」與「同步刪除操作（雲端移至垃圾桶，預設關閉）」。
  - 內建手機資料夾／檔案瀏覽器與 Google Drive 雲端資料夾瀏覽器（可直接新建資料夾）。
  - 完整同步歷史紀錄與單檔明細。
- **私人 Repo 自動更新**：
  - App 支援透過唯讀 Fine-Grained Token 連線至您的私人 GitHub Releases 檢查並下載更新 APK，公開原始碼中**零機密、零私鑰、零已簽章 APK**。

---

## 雙倉安全架構（開源程式碼 + 私人 Release 自動更新）

```
[公開 Repo: jajafu/drivesync]                 [私人 Repo: jajafu/drivesync-releases]
  ├─ 純開源程式碼（無任何機密）                     └─ GitHub Releases（僅您自己可下載）
  └─ GitHub Actions (release.yml) ──推送簽章APK──▶      └─ DriveSync-v1.0.1.apk
       (從 Repository Secrets 讀取)                            ▲
                                                               │ (唯讀 Fine-Grained Token)
                                                        您的 Android 手機
                                                        App 自動檢查並一鍵更新
```

### 為什麼這樣設計？
- Google OAuth 設定為 **「外部 + 實際運作中 (In Production)」** 可永久保留登入狀態、**不會每 7 天過期**。
- 因為已簽章的 APK **只放在私人 Repo**，外部人員即使看到公開原始碼，也無法下載您的簽章 APK 或消耗您的 Google Cloud OAuth 額度／100 位使用者上限。

---

## Google Cloud OAuth 設定（長效免重登）

1. 前往 [Google Cloud Console](https://console.cloud.google.com/) 建立或選擇專案。
2. 至 **API 和服務 → 程式庫**，啟用 **Google Drive API**。
3. 至 **Google Auth Platform → 資料存取權 → 新增或移除範圍**，勾選 `https://www.googleapis.com/auth/drive`。
4. 至 **Google Auth Platform → 目標對象**：保持 **「外部」** 與 **「實際運作中」**（即可長效登入，不需每 7 天重登）。
5. 至 **Google Auth Platform → 用戶端 → 建立用戶端**（類型選擇 **Android**）：
   - **套件名稱**：`com.drivesync.app`
   - **SHA-1 憑證指紋**：填入您 Release `.jks` 金鑰庫的 SHA-1。

---

## GitHub Actions 私人發佈設定步驟

### 步驟 1：建立一個私人 Repo 存放 Release APK
在 GitHub 建立一個 **Private** 儲存庫，例如：`jajafu/drivesync-releases`（建好時勾選建立一個空白 README 即可）。

### 步驟 2：產生專屬 Release 簽章金鑰（請妥善備份，切勿放入 Git）

```powershell
# 產生 Release 金鑰
& "C:\Program Files\Android\Android Studio1\jbr\bin\keytool.exe" "-J-Duser.language=en" -genkeypair -v -keystore "$env:USERPROFILE\drivesync-release.jks" -alias drivesync -keyalg RSA -keysize 2048 -validity 10000

# 取得 SHA-1，新增至 Google Cloud Console 的 Android OAuth 用戶端
& "C:\Program Files\Android\Android Studio1\jbr\bin\keytool.exe" "-J-Duser.language=en" -list -v -keystore "$env:USERPROFILE\drivesync-release.jks" -alias drivesync | Select-String "SHA1:"

# 轉成 Base64 複製到剪貼簿
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\drivesync-release.jks")) | Set-Clipboard
```

### 步驟 3：建立 2 把最小權限的 Fine-Grained Personal Access Token
至 GitHub → **Settings → Developer settings → Personal access tokens → Fine-grained tokens → Generate new token**：
1. **CI 發佈專用 Token（`GMS_RELEASE_TOKEN`）**：
   - Repository access：**Only select repositories** → 加入 `jajafu/drivesync-releases`
   - Permissions → **Contents: Read and write**
2. **App 唯讀更新 Token（`GMS_UPDATER_TOKEN`）**：
   - Repository access：**Only select repositories** → 加入 `jajafu/drivesync-releases`
   - Permissions → **Contents: Read-only**（僅能檢查／下載 Release，完全無法修改任何程式）

### 步驟 4：在公開 Repo 設定 7 個 GitHub Actions Secrets
前往 `https://github.com/jajafu/drivesync/settings/secrets/actions` 新增：
- `KEYSTORE_BASE64`：步驟 2 複製的 Base64 字串
- `KEYSTORE_PASSWORD`：金鑰庫密碼
- `KEY_ALIAS`：`drivesync`
- `KEY_PASSWORD`：金鑰密碼
- `RELEASE_REPO`：`jajafu/drivesync-releases`（您的私人 Repo）
- `GMS_RELEASE_TOKEN`：步驟 3 的「Read and write」Token
- `GMS_UPDATER_TOKEN`：步驟 3 的「Read-only」Token

### 步驟 5：推送版本標籤自動發佈至私人 Repo

```powershell
git tag v1.0.1
git push origin v1.0.1
```

完成後，請至 `https://github.com/jajafu/drivesync-releases/releases` 下載第一次的 `DriveSync-v1.0.1.apk` 安裝到手機（移除舊的 Debug 版）。以後每次推出新版 tag（`v1.0.2`、`v1.0.3`…），手機上的 DriveSync 會自動透過私人通道下載並一鍵更新！

> 若未來 Fine-Grained Token 到期更換，不需要重新編譯，可直接在 App 的「設定 → 應用程式更新 → 更新通道設定」貼上新 Token 即可。

---

## 本地建置指令

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio1\jbr"
.\gradlew.bat testDebugUnitTest assembleDebug
```
