package app.habitcheck.android

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.sin

class CheckFeedback(private val context: Context) {
    private val preferences = context.getSharedPreferences("check_feedback", Context.MODE_PRIVATE)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    ).build()
    private var sampleId = 0
    private var loaded = false
    private var playBefore = 0L

    var enabled: Boolean
        get() = preferences.getBoolean("sound_enabled", true)
        set(value) { preferences.edit().putBoolean("sound_enabled", value).apply() }

    init {
        pool.setOnLoadCompleteListener { _, id, status -> onLoaded(id, status == 0) }
    }

    @Synchronized
    fun preload() {
        if (sampleId == 0) sampleId = pool.load(context, R.raw.check_success, 1)
    }

    fun playSuccess() {
        playHaptic()
        playSound()
    }

    @Synchronized
    private fun playSound() {
        if (!soundAllowed()) return
        preload()
        if (loaded) playSample(sampleId) else playBefore = SystemClock.elapsedRealtime() + 450
    }

    @Synchronized
    private fun onLoaded(id: Int, success: Boolean) {
        if (id != sampleId) return
        loaded = success
        if (success && SystemClock.elapsedRealtime() < playBefore && soundAllowed()) playSample(id)
        playBefore = 0
    }

    private fun playSample(id: Int) {
        pool.play(id, 1f, 1f, 1, 0, 1f)
    }

    private fun soundAllowed(): Boolean {
        val filter = notifications.currentInterruptionFilter
        return enabled && audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
            (filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
                filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
    }

    @Suppress("DEPRECATION")
    private fun playHaptic() {
        if (Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
        if (!vibrator.hasVibrator()) return
        val effect = if (Build.VERSION.SDK_INT >= 29) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        } else {
            VibrationEffect.createOneShot(14, if (vibrator.hasAmplitudeControl()) 44 else VibrationEffect.DEFAULT_AMPLITUDE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
        }
    }
}

private val checkEasing = CubicBezierEasing(0.25f, 0.12f, 0.35f, 1f)
private val sparkDirections = listOf(
    Offset(-0.74f, -0.67f), Offset(0.79f, -0.61f),
    Offset(-0.82f, 0.57f), Offset(0.7f, 0.71f)
)

internal fun ColorScheme.checkFill(checked: Boolean, today: Boolean, enabled: Boolean): Color = when {
    checked -> primary
    today -> primaryContainer
    enabled -> surfaceContainer
    else -> surfaceContainer.copy(alpha = 0.35f)
}

internal fun ColorScheme.checkInk(checked: Boolean, enabled: Boolean): Color =
    if (checked) onPrimary else onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.45f)

@Composable
internal fun CheckCell(
    modifier: Modifier,
    description: String,
    checked: Boolean,
    isToday: Boolean,
    enabled: Boolean,
    celebration: Long?,
    onCheck: () -> Unit
) {
    val motion = remember { Animatable(1f) }
    val celebrating = checked && celebration != null
    LaunchedEffect(celebration, celebrating) {
        motion.snapTo(if (celebrating) 0f else 1f)
        if (celebrating) motion.animateTo(1f, tween(600, easing = checkEasing))
    }
    val palette = MaterialTheme.colorScheme
    Box(
        modifier.height(48.dp).clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                interactionSource = null,
                indication = null,
                enabled = enabled,
                role = Role.Checkbox
            ) { onCheck() }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(36.dp)
                .graphicsLayer {
                    val scale = if (celebrating) {
                        1f + 0.18f * sin(Math.PI * motion.value).toFloat()
                    } else 1f
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape).background(palette.checkFill(checked, isToday, enabled)),
            contentAlignment = Alignment.Center
        ) {
            if (checked) Icon(Icons.Default.Check, contentDescription = null, tint = palette.onPrimary)
            else Text(
                if (enabled) "·" else "–",
                color = palette.checkInk(checked, enabled)
            )
        }
        if (celebrating) {
            Canvas(Modifier.matchParentSize()) {
                val progress = motion.value
                val radius = size.minDimension / 2f
                val alpha = 1f - progress
                drawCircle(
                    palette.primary.copy(alpha = 0.78f * alpha),
                    radius = radius * (0.80f + 0.15f * progress),
                    style = Stroke(2.dp.toPx())
                )
                for (direction in sparkDirections) {
                    drawCircle(
                        palette.primary.copy(alpha = 0.95f * alpha),
                        radius = 2.5.dp.toPx() * alpha,
                        center = center + direction * (radius * (0.88f + 0.17f * progress))
                    )
                }
            }
        }
    }
}

@Composable
internal fun CheckSuccessBadge() {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Text("打卡成功", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}
