package dev.pibot.android.ui

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pibot.android.voice.PhoneActionService
import dev.pibot.android.voice.PhoneScreenService
import dev.pibot.android.voice.ScreenLink

@Composable
internal fun PhoneScreenControls(callId: String) {
    val context = LocalContext.current
    val state by ScreenLink.state.collectAsStateWithLifecycle()
    if (state.call != callId) return
    var dialog by rememberSaveable(callId) { mutableStateOf(false) }
    var mode by rememberSaveable(callId) { mutableStateOf("observe") }
    var follow by rememberSaveable(callId) { mutableStateOf(false) }
    var overlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val assist by PhoneActionService.available.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(Unit) {
        overlay = Settings.canDrawOverlays(context)
        onPauseOrDispose {}
    }
    val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null && ScreenLink.state.value.call == callId) {
            val intent = Intent(context, PhoneScreenService::class.java)
                .putExtra("call", callId).putExtra("mode", mode).putExtra("follow", follow && mode == "guide")
                .putExtra("consent", result.data)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { error = "无法启动共享，请回到通话界面重试" }
        } else error = "未共享屏幕，通话继续"
    }
    Spacer(Modifier.height(12.dp))
    if (state.mode != null) {
        Text(state.message ?: "已共享 · 可以问我屏幕上的内容", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { ScreenLink.service?.end() }) { Text("停止共享") }
    } else {
        OutlinedButton(onClick = { error = null; dialog = true }) { Text("手机看屏") }
        (error ?: state.message)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    if (!dialog) return
    val needsOverlay = mode != "observe" && !overlay
    val needsAccess = mode == "assist" && !assist
    AlertDialog(
        onDismissRequest = { dialog = false },
        title = { Text("手机看屏") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("提问时，截图会经 PiBot 服务器交给 ${state.model} 分析。回答可能写入通话记录。请避开密码、验证码和私人通知。")
                listOf("observe" to "看屏问答 · 可选单个应用",
                    "guide" to "教学 · 全屏圈出目标",
                    "assist" to "协助操作 · 全屏，逐次确认").forEach { (key, label) ->
                    Row(Modifier.fillMaxWidth().clickable { mode = key }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(mode == key, { mode = key })
                        Text(label)
                    }
                }
                if (mode == "guide") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(follow, { follow = it })
                        Text("跟随画面变化")
                    }
                    if (follow) Text("首次提问后，画面变化时会自动发送截图并更新提示，最多每 6 秒一次，会增加模型用量。")
                }
                if (mode == "assist") Text("无障碍服务可读取当前窗口并操作控件。仅在本次共享中，经你逐次确认后点击或翻页。支付、发送、删除等请手动完成。可随时在系统中关闭服务。")
                if (needsOverlay) Text("需要允许 Pi Bot 在其他应用上层显示标注和停止按钮。")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching {
                    when {
                        needsOverlay -> context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                        needsAccess -> context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        else -> {
                            val manager = context.getSystemService(MediaProjectionManager::class.java)
                            val intent = if (Build.VERSION.SDK_INT >= 34 && mode != "observe")
                                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                            else manager.createScreenCaptureIntent()
                            projection.launch(intent)
                            dialog = false
                        }
                    }
                }.onFailure { error = "无法打开系统授权页面" }
            }) { Text(when { needsOverlay -> "允许悬浮窗"; needsAccess -> "打开无障碍设置"; else -> "选择共享画面" }) }
        },
        dismissButton = { TextButton(onClick = { dialog = false }) { Text("取消") } },
    )
}
