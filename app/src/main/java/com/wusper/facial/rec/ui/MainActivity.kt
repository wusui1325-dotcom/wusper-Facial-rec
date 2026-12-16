package com.wusper.facial.rec.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.wusper.facial.rec.BuildConfig
import com.wusper.facial.rec.capture.ScreenScanService
import com.wusper.facial.rec.state.ScannerState

class MainActivity : ComponentActivity() {

    private var hasNotificationPermission by mutableStateOf(true)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotificationPermission = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenScanService.start(this, result.resultCode, result.data!!)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshNotificationPermission()

        setContent {
            val colors = darkColorScheme(
                primary = Color(0xFF00E5FF),
                onPrimary = Color(0xFF081018),
                background = Color(0xFF0B0F17),
                surface = Color(0xFF131926),
                onBackground = Color(0xFFF1F5F9),
                onSurface = Color(0xFFF1F5F9),
            )
            MaterialTheme(colorScheme = colors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    MainScreen(
                        hasNotificationPermission = hasNotificationPermission,
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onRequestNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onStartScan = {
                            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
                        },
                        onStopScan = {
                            ScreenScanService.stop(this)
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshNotificationPermission()
    }

    private fun refreshNotificationPermission() {
        hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}

@Composable
private fun MainScreen(
    hasNotificationPermission: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
) {
    val isAccessibilityEnabled by ScannerState.isAccessibilityEnabled.collectAsState()
    val isScanning by ScannerState.isScanning.collectAsState()
    val isPaused by ScannerState.isPaused.collectAsState()
    val detectFaces by ScannerState.detectFaces.collectAsState()
    val detectBodies by ScannerState.detectBodies.collectAsState()
    val showHud by ScannerState.showHud.collectAsState()
    val targetCount by ScannerState.targetCount.collectAsState()
    val lastLatencyMs by ScannerState.lastLatencyMs.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Wusper Facial Rec",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = "v${BuildConfig.VERSION_NAME} · 0.05s 即時人臉／人形框選",
                    fontSize = 13.sp,
                    color = Color(0xFF94A3B8),
                )
            }
            StatusPill(
                label = when {
                    isScanning && isPaused -> "已暫停"
                    isScanning -> "掃描中"
                    else -> "待機"
                },
                active = isScanning && !isPaused,
            )
        }

        // Live stats when running
        if (isScanning) {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    MetricItem("偵測目標", "$targetCount")
                    MetricItem("單幀耗時", "${lastLatencyMs} ms")
                    MetricItem("掃描頻率", "0.05 s")
                }
            }
        }

        // Step 1: Accessibility overlay
        SectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "1. 無障礙覆蓋層",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "使用 TYPE_ACCESSIBILITY_OVERLAY，確保觸控完全穿透且畫面不淡色。",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8),
                    )
                }
                Spacer(Modifier.width(12.dp))
                StatusPill(
                    label = if (isAccessibilityEnabled) "已啟用" else "未啟用",
                    active = isAccessibilityEnabled,
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = onOpenAccessibilitySettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = if (isAccessibilityEnabled) "查看無障礙設定" else "前往開啟無障礙服務",
                    color = Color(0xFF00E5FF),
                )
            }
        }

        // Step 2: Notification permission
        SectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "2. 通知列控制",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "保持前景掃描存活，並可直接從通知列暫停／停止。",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8),
                    )
                }
                Spacer(Modifier.width(12.dp))
                StatusPill(
                    label = if (hasNotificationPermission) "已授權" else "未授權",
                    active = hasNotificationPermission,
                )
            }
            if (!hasNotificationPermission) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onRequestNotificationPermission,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("授權通知權限", color = Color(0xFF00E5FF))
                }
            }
        }

        // Step 3: Main Scan Action
        SectionCard {
            Text(
                text = "3. 畫面掃描（每 0.05 秒）",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isAccessibilityEnabled) {
                    "點擊開始後授權螢幕擷取，切換到你的網頁即可即時框出像人的目標。"
                } else {
                    "請先完成步驟 1 開啟無障礙服務，再開始掃描。"
                },
                fontSize = 12.sp,
                color = Color(0xFF94A3B8),
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { if (isScanning) onStopScan() else onStartScan() },
                enabled = isScanning || isAccessibilityEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isScanning) Color(0xFFEF4444) else Color(0xFF00E5FF),
                    contentColor = if (isScanning) Color.White else Color(0xFF081018),
                ),
            ) {
                Text(
                    text = if (isScanning) "停止掃描" else "開始 0.05s 掃描",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Detection toggles
        SectionCard {
            Text(
                text = "偵測選項",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
            Spacer(Modifier.height(8.dp))
            ToggleRow(
                title = "人臉偵測（青色框）",
                subtitle = "支援同時框選畫面中多個臉部",
                checked = detectFaces,
                onCheckedChange = { ScannerState.setDetectFaces(it) },
            )
            ToggleRow(
                title = "人形偵測（亮綠框）",
                subtitle = "偵測全身或半身人形輪廓",
                checked = detectBodies,
                onCheckedChange = { ScannerState.setDetectBodies(it) },
            )
            ToggleRow(
                title = "顯示右上角延遲 HUD",
                subtitle = "關閉時畫面僅保留純淨偵測框",
                checked = showHud,
                onCheckedChange = { ScannerState.setShowHud(it) },
            )
        }
    }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF131926))
            .border(1.dp, Color(0xFF232D42), RoundedCornerShape(14.dp))
            .padding(16.dp),
    ) {
        content()
    }
}

@Composable
private fun StatusPill(label: String, active: Boolean) {
    val dotColor = if (active) Color(0xFF22C55E) else Color(0xFF64748B)
    val bg = if (active) Color(0xFF0D2A1D) else Color(0xFF1E293B)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
        )
    }
}

@Composable
private fun MetricItem(label: String, value: String) {
    Column {
        Text(
            text = label,
            fontSize = 11.sp,
            color = Color(0xFF94A3B8),
        )
        Text(
            text = value,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = Color(0xFF00E5FF),
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Medium)
            Text(text = subtitle, fontSize = 12.sp, color = Color(0xFF94A3B8))
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF081018),
                checkedTrackColor = Color(0xFF00E5FF),
            ),
        )
    }
}
