package dev.pibot.android.voice

import kotlin.math.abs

internal data class ScreenTarget(val x: Float, val y: Float, val label: String) {
    fun valid() = x in 0f..1f && y in 0f..1f && label.isNotBlank() && label.length <= 40
}

internal object ScreenPolicy {
    private val sensitive = Regex(
        "付款|支付|转账|删除|清空|卸载|发送|发布|提交|购买|下单|密码|验证码|授权|允许|同意|确认|登录|退出|安装|重置|订阅|保存|分享|拨打|呼叫|确定|继续|解锁|批准|" +
            "pay|transfer|delete|remove|send|submit|purchase|buy|password|allow|agree|confirm|sign in|install|reset|subscribe|save|share|call|approve|continue|^ok$",
        RegexOption.IGNORE_CASE,
    )

    fun permitsClick(label: String, actual: String) =
        label.isNotBlank() && label.trim() == actual.trim() && !sensitive.containsMatchIn(actual)

    fun fresh(before: IntArray, after: IntArray, ageMs: Long): Boolean {
        if (ageMs !in 0..20000 || before.isEmpty() || before.size != after.size) return false
        var changed = 0
        for (i in before.indices) if (abs(before[i] - after[i]) > 24) changed++
        return changed * 100 <= before.size * 2
    }
}
