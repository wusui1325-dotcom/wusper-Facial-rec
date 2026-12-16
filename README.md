# Wusper Facial Rec (`com.wusper.facial.rec`)

輕量級 Android 螢幕即時人形／人臉框選測試工具。

## 功能特色
- **每 0.05 秒（50 ms）掃描畫面**：透過 `MediaProjection` + `VirtualDisplay` + `ImageReader` 搭配前景服務（`foregroundServiceType="mediaProjection"`）進行低延遲擷取。
- **離線端側偵測**：內建 ML Kit **Face Detection**（多人臉）與 **Pose Detection**（人形輪廓），免下載模型、即時框選畫面中像人的目標。
- **無障礙覆蓋層（觸控穿透且不淡色）**：使用 `AccessibilityService` 建立 `TYPE_ACCESSIBILITY_OVERLAY` 全螢幕透明層，設定 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`、`dimAmount = 0f`、`alpha = 1.0f`，完全不阻擋觸控、不使底層畫面淡色。
- **通知列快速控制**：前景常駐通知即時顯示偵測目標數，支援直接暫停／繼續與停止掃描。

## 自動建置與發布
推送 `v*` 標籤（例如 `v1.0.0`）或在 GitHub Actions 手動觸發 `Build and Release APK & AAB`，即會自動執行單元測試、正式簽名打包 APK 與 AAB 並發布至 GitHub Releases。
