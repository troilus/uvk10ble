package com.troilus.uvk10rail

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * System notifications for fully decoded train reports.
 *
 * Only records that pass [RailRecord.isFullyDecoded] are posted.  Two modes:
 * "new train" alerts once per train per day (persisted, so a restart does not
 * repeat it) and "all" alerts on every complete report, with a one-minute
 * per-train guard so a retransmitted frame does not buzz twice.
 */
class RailNotifier(private val context: Context) {

    private val manager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val prefs =
        context.getSharedPreferences("lbj_companion", Context.MODE_PRIVATE)
    /** train -> last alert time, ALL mode only (memory is enough there). */
    private val lastAllAt = HashMap<String, Long>()

    init {
        createChannel()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID, "列车解码", NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "解码完全正确的车次报告"
        }
        manager.createNotificationChannel(channel)
    }

    /** Feed one freshly merged card; ignored unless notifications are on. */
    fun onRecord(rec: RailRecord, newOnly: Boolean) {
        if (!rec.isFullyDecoded) return
        val train = rec.displayTrain
        if (train.isEmpty() || train == "--") return

        if (newOnly) {
            if (!markNewTrain(train)) return
        } else {
            val now = System.currentTimeMillis()
            val last = lastAllAt[train] ?: 0L
            if (now - last < ALL_WINDOW_MS) return
            lastAllAt[train] = now
        }
        post(rec, train)
    }

    /** True the first time this train is seen today. */
    private fun markNewTrain(train: String): Boolean {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val prefix = "$day|"
        val old = prefs.getStringSet(KEY_NOTIFIED, emptySet()) ?: emptySet()
        val id = prefix + train
        if (id in old) return false
        /* Keep only today's keys: yesterday's trains should alert again. */
        val fresh = old.filterTo(HashSet()) { it.startsWith(prefix) }
        fresh.add(id)
        prefs.edit().putStringSet(KEY_NOTIFIED, fresh).apply()
        return true
    }

    private fun post(rec: RailRecord, train: String) {
        if (!permissionGranted()) return
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 0)
        }
        val pending = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (rec.direction == "--" || rec.direction.isEmpty()) {
            train
        } else {
            "$train ${rec.direction}"
        }
        val text = bodyText(rec)
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setWhen(rec.timeMs)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        manager.notify(train.hashCode(), notification)
    }

    private fun bodyText(rec: RailRecord): String = when (rec.kind) {
        RailRecord.Kind.TDCS -> listOfNotNull(
            rec.speed.takeIf { it != "-" }?.let { "$it km/h" },
            rec.kmPost.takeIf { it != "----" },
            "站 ${rec.station}${if (rec.stationExt > 0) "/${rec.stationExt}" else ""}",
            rec.locoType.takeIf { it.isNotEmpty() }
        ).joinToString(" · ")
        RailRecord.Kind.LBJ -> listOfNotNull(
            rec.shownSpeed.takeIf { it != "-" }?.let { "$it km/h" },
            rec.shownKm.takeIf { it != "-" }?.let { "公里 $it" },
            rec.routeName.takeIf { it.isNotEmpty() },
            rec.registration.takeIf { it.isNotEmpty() }
        ).joinToString(" · ")
    }

    private fun permissionGranted(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val CHANNEL_ID = "train_decode"
        const val KEY_NOTIFIED = "notified_trains"
        const val ALL_WINDOW_MS = 60_000L
        const val EXTRA_OPEN_TAB = "open_tab"
    }
}
