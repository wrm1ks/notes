package com.wrm1ks.notes

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

private const val CHANNEL_ID = "notes_reminders"
private const val TAG = "NotesReminder"

private val accentPalette = listOf(
    Color(0xFF6750A4), Color(0xFF2563EB),
    Color(0xFF008577), Color(0xFF2E7D32),
    Color(0xFFE07820), Color(0xFFD9468F),
    Color(0xFFCF4141), Color(0xFF0086B3)
)

private val cardPalette = listOf(
    Color(0xFFFFF0C2), Color(0xFFDDF4E4),
    Color(0xFFDDEBFF), Color(0xFFF2DFFF),
    Color(0xFFFFDFE4)
)

private val tagPalette = listOf(
    Color(0xFF6750A4), Color(0xFF2563EB),
    Color(0xFF008577), Color(0xFF2E7D32),
    Color(0xFFE07820), Color(0xFFD9468F),
    Color(0xFFCF4141), Color(0xFF64748B)
)

data class Note(
    val id: String,
    val title: String,
    val body: String,
    val category: String,
    val color: Int,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val trashed: Boolean = false,
    val reminder: Long = 0L,
    val repeat: String = "Нет",
    val tagColor: Int = 0
)

object NotesStore {
    private const val FILE = "notes_data"

    fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(context: Context): List<Note> {
        return try {
            val raw = prefs(context).getString("items", "[]") ?: "[]"
            val array = JSONArray(raw)

            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)

                Note(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    body = o.optString("body"),
                    category = o.optString("category"),
                    color = o.optInt("color", 0),
                    pinned = o.optBoolean("pinned"),
                    archived = o.optBoolean("archived"),
                    trashed = o.optBoolean("trashed"),
                    reminder = o.optLong("reminder"),
                    repeat = o.optString("repeat", "Нет"),
                    tagColor = o.optInt("tagColor", 0)
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Не удалось загрузить заметки", e)
            emptyList()
        }
    }

    fun save(context: Context, notes: List<Note>) {
        val array = JSONArray()

        notes.forEach { n ->
            array.put(JSONObject().apply {
                put("id", n.id)
                put("title", n.title)
                put("body", n.body)
                put("category", n.category)
                put("color", n.color)
                put("pinned", n.pinned)
                put("archived", n.archived)
                put("trashed", n.trashed)
                put("reminder", n.reminder)
                put("repeat", n.repeat)
                put("tagColor", n.tagColor)
            })
        }

        prefs(context).edit().putString("items", array.toString()).apply()
    }
}

// ============================================================
// ДИАГНОСТИКА НАПОМИНАНИЙ
// ============================================================

data class DiagnosticEvent(
    val type: String,
    val id: String,
    val plannedAt: Long,
    val actualAt: Long,
    val delayMs: Long,
    val result: String,
    val details: String
)

object ReminderDiagnostics {
    private const val FILE = "reminder_diagnostics"
    private const val KEY = "events"
    private const val MAX_EVENTS = 100

    fun add(
        context: Context,
        type: String,
        id: String,
        plannedAt: Long,
        actualAt: Long,
        result: String,
        details: String = "",
        persistImmediately: Boolean = false
    ) {
        try {
            val prefs = context.getSharedPreferences(
                FILE,
                Context.MODE_PRIVATE
            )

            val events = load(context).toMutableList()

            events.add(
                DiagnosticEvent(
                    type = type,
                    id = id,
                    plannedAt = plannedAt,
                    actualAt = actualAt,
                    delayMs = if (plannedAt > 0L) {
                        actualAt - plannedAt
                    } else {
                        0L
                    },
                    result = result,
                    details = details
                )
            )

            val array = JSONArray()

            events.takeLast(MAX_EVENTS).forEach { event ->
                array.put(JSONObject().apply {
                    put("type", event.type)
                    put("id", event.id)
                    put("plannedAt", event.plannedAt)
                    put("actualAt", event.actualAt)
                    put("delayMs", event.delayMs)
                    put("result", event.result)
                    put("details", event.details)
                })
            }

            val editor = prefs.edit().putString(KEY, array.toString())
            if (persistImmediately) {
                val saved = editor.commit()
                Log.i(TAG, "Диагностика записана синхронно: type=$type, saved=$saved")
            } else {
                editor.apply()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка записи диагностики", e)
        }
    }

    fun load(context: Context): List<DiagnosticEvent> {
        return try {
            val raw = context.getSharedPreferences(
                FILE,
                Context.MODE_PRIVATE
            ).getString(KEY, "[]") ?: "[]"

            val array = JSONArray(raw)

            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)

                DiagnosticEvent(
                    type = o.optString("type"),
                    id = o.optString("id"),
                    plannedAt = o.optLong("plannedAt"),
                    actualAt = o.optLong("actualAt"),
                    delayMs = o.optLong("delayMs"),
                    result = o.optString("result"),
                    details = o.optString("details")
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка чтения диагностики", e)
            emptyList()
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(
            FILE,
            Context.MODE_PRIVATE
        ).edit().remove(KEY).apply()
    }

    fun format(context: Context): String {
        val dateFormat = SimpleDateFormat(
            "dd.MM.yyyy HH:mm:ss.SSS",
            Locale.getDefault()
        )

        val events = load(context)
        val exact = hasExactAlarmPermission(context)

        val notifications = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

        return buildString {
            appendLine("ДИАГНОСТИКА НАПОМИНАНИЙ")
            appendLine(
                "Точные будильники: ${
                    if (exact) "разрешены" else "запрещены"
                }"
            )
            appendLine(
                "Уведомления: ${
                    if (notifications) "разрешены" else "запрещены"
                }"
            )
            appendLine("Фоновые ограничения: достоверно не определяются")
            appendLine("Количество событий: ${events.size}")
            appendLine("--------------------------------")

            events.forEach { event ->
                appendLine("Тип: ${event.type}")
                appendLine("ID: ${event.id}")

                if (event.plannedAt > 0L) {
                    appendLine(
                        "Запланировано: ${
                            dateFormat.format(Date(event.plannedAt))
                        }"
                    )
                }

                appendLine(
                    "Фактически: ${
                        dateFormat.format(Date(event.actualAt))
                    }"
                )

                if (event.plannedAt > 0L) {
                    appendLine("Задержка: ${event.delayMs} мс")
                    appendLine("Задержка: ${event.delayMs / 1000.0} сек.")
                }

                appendLine("Результат: ${event.result}")

                if (event.details.isNotBlank()) {
                    appendLine("Дополнительно: ${event.details}")
                }

                appendLine("--------------------------------")
            }
        }
    }
}

// ============================================================
// НАПОМИНАНИЯ
// ============================================================

fun createChannel(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Напоминания",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Напоминания из приложения Заметки"
        }

        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }
}

fun reminderPendingIntent(context: Context, note: Note): PendingIntent {
    val intent = Intent(context, ReminderReceiver::class.java)
        .putExtra("id", note.id)
        .putExtra("scheduled_at", note.reminder)

    return PendingIntent.getBroadcast(
        context,
        note.id.hashCode(),
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

fun hasExactAlarmPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true

    val alarm = context.getSystemService(AlarmManager::class.java)
    return alarm.canScheduleExactAlarms()
}

fun scheduleReminder(context: Context, note: Note): Boolean {
    val now = System.currentTimeMillis()

    if (note.reminder <= now) {
        Log.w(
            TAG,
            "Не запланировано: время прошло. " +
                "id=${note.id}, target=${note.reminder}, now=$now"
        )

        ReminderDiagnostics.add(
            context,
            "Ошибка планирования",
            note.id,
            note.reminder,
            now,
            "Время напоминания уже прошло"
        )

        return false
    }

    if (note.trashed) {
        Log.w(TAG, "Не запланировано: заметка в корзине. id=${note.id}")

        ReminderDiagnostics.add(
            context,
            "Ошибка планирования",
            note.id,
            note.reminder,
            now,
            "Заметка находится в корзине"
        )

        return false
    }

    if (!hasExactAlarmPermission(context)) {
        Log.e(TAG, "Нет разрешения на точные будильники. id=${note.id}")

        ReminderDiagnostics.add(
            context,
            "Ошибка планирования",
            note.id,
            note.reminder,
            now,
            "Нет разрешения на точные будильники"
        )

        return false
    }

    val alarm = context.getSystemService(AlarmManager::class.java)
    val pendingIntent = reminderPendingIntent(context, note)

    val showIntent = PendingIntent.getActivity(
        context,
        note.id.hashCode() xor 0x5A5A5A5A,
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val scheduled = try {
        alarm.setAlarmClock(
            AlarmManager.AlarmClockInfo(note.reminder, showIntent),
            pendingIntent
        )

        Log.i(
            TAG,
            "Будильник запланирован через setAlarmClock. " +
                "id=${note.id}, target=${note.reminder}, now=$now"
        )

        true
    } catch (e: SecurityException) {
        Log.e(TAG, "SecurityException при установке будильника. id=${note.id}", e)
        false
    } catch (e: Exception) {
        Log.e(TAG, "Ошибка установки будильника. id=${note.id}", e)
        false
    }

    // Backup delivery path: WorkManager survives process death and OEM alarm quirks.
    val fallback = OneTimeWorkRequestBuilder<ReminderFallbackWorker>()
        .setInitialDelay((note.reminder - System.currentTimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        .setInputData(workDataOf("id" to note.id, "scheduled_at" to note.reminder))
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
        "reminder_fallback_${note.id}",
        androidx.work.ExistingWorkPolicy.REPLACE,
        fallback
    )

    ReminderDiagnostics.add(
        context = context,
        type = "Планирование",
        id = note.id,
        plannedAt = note.reminder,
        actualAt = now,
        result = if (scheduled) {
            "Успешно запланировано"
        } else {
            "Ошибка планирования"
        },
        details = "Тип: setAlarmClock; точные будильники: ${hasExactAlarmPermission(context)}"
    )

    return scheduled
}

fun cancelReminder(context: Context, note: Note) {
    WorkManager.getInstance(context).cancelUniqueWork("reminder_fallback_${note.id}")
    val alarm = context.getSystemService(AlarmManager::class.java)
    alarm.cancel(reminderPendingIntent(context, note))

    Log.i(TAG, "Напоминание отменено. id=${note.id}")

    ReminderDiagnostics.add(
        context,
        "Отмена напоминания",
        note.id,
        note.reminder,
        System.currentTimeMillis(),
        "Будильник отменён"
    )
}

// Вычисляет ближайший будущий повтор, сохраняя местное время и учитывая DST.
fun calculateNextReminder(note: Note, now: Long): Long {
    if (note.repeat != "Ежедневно" && note.repeat != "Еженедельно") {
        return 0L
    }

    if (note.reminder <= 0L) return 0L

    val calendar = Calendar.getInstance().apply {
        timeInMillis = note.reminder
    }

    val field: Int
    val interval: Long

    when (note.repeat) {
        "Ежедневно" -> {
            field = Calendar.DAY_OF_YEAR
            interval = 24L * 60L * 60L * 1000L
        }

        "Еженедельно" -> {
            field = Calendar.WEEK_OF_YEAR
            interval = 7L * 24L * 60L * 60L * 1000L
        }

        else -> return 0L
    }

    if (calendar.timeInMillis <= now) {
        val missed = ((now - calendar.timeInMillis) / interval)
            .coerceAtLeast(0L)

        val safeSteps = missed
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

        if (safeSteps > 0) calendar.add(field, safeSteps)
    }

    while (calendar.timeInMillis <= now) {
        calendar.add(field, 1)
    }

    return calendar.timeInMillis
}

fun restoreReminders(context: Context) {
    val now = System.currentTimeMillis()
    val original = NotesStore.load(context)

    val updated = original.map { note ->
        if (note.trashed || note.reminder <= 0L || note.reminder > now) {
            note
        } else {
            when (note.repeat) {
                "Ежедневно", "Еженедельно" -> {
                    val next = calculateNextReminder(note, now)

                    Log.i(
                        TAG,
                        "Пропущенный повтор перенесён. " +
                            "id=${note.id}, old=${note.reminder}, next=$next"
                    )

                    note.copy(reminder = next)
                }

                else -> {
                    Log.i(
                        TAG,
                        "Одноразовое просроченное напоминание очищено. id=${note.id}"
                    )

                    note.copy(reminder = 0L, repeat = "Нет")
                }
            }
        }
    }

    if (updated != original) {
        NotesStore.save(context, updated)
    }

    val active = updated.filter {
        !it.trashed && it.reminder > now
    }

    Log.i(TAG, "Восстановление напоминаний. Активных=${active.size}")

    active.forEach { note ->
        scheduleReminder(context, note)
    }
}
class MainActivity : ComponentActivity() {
    private var exactAlarmPermissionWasGranted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        createChannel(this)

        exactAlarmPermissionWasGranted =
            hasExactAlarmPermission(this)

        restoreReminders(this)

        setContent { NotesApp() }
    }

    override fun onResume() {
        super.onResume()

        val permissionNowGranted =
            hasExactAlarmPermission(this)

        if (
            permissionNowGranted &&
            !exactAlarmPermissionWasGranted
        ) {
            restoreReminders(this)
        }

        exactAlarmPermissionWasGranted = permissionNowGranted
    }

    fun openExactAlarmSettings() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !hasExactAlarmPermission(this)
        ) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось открыть настройки точных будильников", e)

                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (inner: Exception) {
                    Log.e(TAG, "Не удалось открыть настройки приложения", inner)
                }
            }
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val firedAt = System.currentTimeMillis()
        val id = intent.getStringExtra("id")
        val scheduledAt = intent.getLongExtra("scheduled_at", -1L)

        // Фиксируем сам вход в Receiver до любых проверок и ранних выходов.
        ReminderDiagnostics.add(
            context = context,
            type = "Вход в Receiver",
            id = id ?: "UNKNOWN",
            plannedAt = scheduledAt,
            actualAt = firedAt,
            result = "onReceive вызван",
            details = "action=${intent.action}; extras=${intent.extras?.keySet()?.joinToString() ?: "нет"}",
            persistImmediately = true
        )
        Log.i(TAG, "REMINDER RECEIVER ENTERED: id=${id ?: "UNKNOWN"}, scheduledAt=$scheduledAt")

        if (id == null || scheduledAt <= 0L) {
            Log.e(TAG, "Receiver вызван без корректных данных")
            return
        }

        val notes = NotesStore.load(context).toMutableList()
        val index = notes.indexOfFirst { it.id == id }

        if (index < 0) {
            Log.e(TAG, "Заметка не найдена. id=$id, firedAt=$firedAt")

            ReminderDiagnostics.add(
                context,
                "Ошибка Receiver",
                id,
                scheduledAt,
                firedAt,
                "Заметка не найдена"
            )

            return
        }

        val note = notes[index]

        if (note.trashed || note.reminder <= 0L) {
            Log.w(TAG, "Заметка в корзине или напоминание отключено. id=$id")

            ReminderDiagnostics.add(
                context,
                "Receiver",
                id,
                scheduledAt,
                firedAt,
                "Заметка в корзине или напоминание отключено"
            )

            return
        }

        // Не даём старому сигналу отправить лишнее уведомление.
        if (note.reminder != scheduledAt) {
            Log.w(
                TAG,
                "Устаревший сигнал пропущен: id=$id, " +
                    "signalAt=$scheduledAt, currentAt=${note.reminder}"
            )

            ReminderDiagnostics.add(
                context = context,
                type = "Устаревший сигнал",
                id = id,
                plannedAt = scheduledAt,
                actualAt = firedAt,
                result = "Пропущен",
                details = "В заметке уже установлено другое время"
            )

            return
        }

        val lateness = firedAt - scheduledAt

        Log.i(
            TAG,
            "RECEIVER FIRED. id=$id, target=$scheduledAt, " +
                "actual=$firedAt, latenessMs=$lateness, " +
                "latenessSeconds=${lateness / 1000}"
        )

        ReminderDiagnostics.add(
            context = context,
            type = "Запуск Receiver",
            id = id,
            plannedAt = scheduledAt,
            actualAt = firedAt,
            result = "Receiver запущен",
            details = "Задержка запуска относительно планового времени"
        )

        createChannel(context)

        val allowed = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

        Log.i(TAG, "Разрешение уведомлений. id=$id, allowed=$allowed")

        if (allowed) {
            val openIntent = Intent(
                context,
                MainActivity::class.java
            ).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

            val contentPendingIntent = PendingIntent.getActivity(
                context,
                note.id.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
            )

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context).apply {
                    setPriority(Notification.PRIORITY_HIGH)
                }
            }

            val notification = builder
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(note.title.ifBlank { "Напоминание" })
                .setContentText(note.body.ifBlank { "Пора открыть заметку" })
                .setContentIntent(contentPendingIntent)
                .setAutoCancel(true)
                .build()

            try {
                context.getSystemService(NotificationManager::class.java)
                    .notify(id.hashCode(), notification)

                val sentAt = System.currentTimeMillis()

                Log.i(
                    TAG,
                    "Уведомление передано системе. id=$id, firedAt=$firedAt"
                )

                ReminderDiagnostics.add(
                    context = context,
                    type = "Отправка уведомления",
                    id = id,
                    plannedAt = scheduledAt,
                    actualAt = sentAt,
                    result = "Передано системе Android"
                )
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка отправки уведомления. id=$id", e)

                ReminderDiagnostics.add(
                    context = context,
                    type = "Отправка уведомления",
                    id = id,
                    plannedAt = scheduledAt,
                    actualAt = System.currentTimeMillis(),
                    result = "Ошибка",
                    details = e.toString()
                )
            }
        } else {
            Log.e(TAG, "Нет разрешения на уведомления. id=$id")

            ReminderDiagnostics.add(
                context = context,
                type = "Отправка уведомления",
                id = id,
                plannedAt = scheduledAt,
                actualAt = System.currentTimeMillis(),
                result = "Нет разрешения на уведомления"
            )
        }

        val next = calculateNextReminder(note, firedAt)

        notes[index] = note.copy(reminder = next)
        NotesStore.save(context, notes)

        Log.i(TAG, "Повтор обработан. id=$id, next=$next")

        if (next > System.currentTimeMillis()) {
            scheduleReminder(context, notes[index])
        }
    }
}

class ReminderProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val firedAt = System.currentTimeMillis()
        val id = intent.getStringExtra("id") ?: "UNKNOWN"
        val scheduledAt = intent.getLongExtra("scheduled_at", -1L)

        Log.i(TAG, "REMINDER PROBE RECEIVER ENTERED: id=$id, scheduledAt=$scheduledAt")
        ReminderDiagnostics.add(
            context = context,
            type = "Пробный Receiver",
            id = id,
            plannedAt = scheduledAt,
            actualAt = firedAt,
            result = "onReceive вызван",
            details = "Независимый приёмник; action=${intent.action}",
            persistImmediately = true
        )
    }
}

class ReminderFallbackWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        val scheduledAt = inputData.getLong("scheduled_at", -1L)
        if (scheduledAt <= 0L) return Result.failure()

        val notes = NotesStore.load(applicationContext).toMutableList()
        val index = notes.indexOfFirst { it.id == id }
        if (index < 0) return Result.success()

        val note = notes[index]
        // AlarmManager may already have delivered the reminder. Ignore stale fallback work.
        if (note.trashed || note.reminder != scheduledAt) return Result.success()

        val now = System.currentTimeMillis()
        ReminderDiagnostics.add(
            applicationContext, "Резервный Worker", id, scheduledAt, now,
            "WorkManager запущен", "Резервная доставка напоминания"
        )

        createChannel(applicationContext)
        val allowed = Build.VERSION.SDK_INT < 33 ||
            applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

        if (allowed) {
            val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentIntent = PendingIntent.getActivity(
                applicationContext, note.id.hashCode(), openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(note.title.ifBlank { "Напоминание" })
                .setContentText(note.body.ifBlank { "Пора открыть заметку" })
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .build()
            applicationContext.getSystemService(NotificationManager::class.java)
                .notify(id.hashCode(), notification)
            ReminderDiagnostics.add(
                applicationContext, "Резервное уведомление", id, scheduledAt,
                System.currentTimeMillis(), "Передано системе Android"
            )
        } else {
            ReminderDiagnostics.add(
                applicationContext, "Резервное уведомление", id, scheduledAt,
                System.currentTimeMillis(), "Нет разрешения на уведомления"
            )
        }

        val next = calculateNextReminder(note, now)
        notes[index] = note.copy(reminder = next)
        NotesStore.save(applicationContext, notes)
        if (next > System.currentTimeMillis()) scheduleReminder(applicationContext, notes[index])
        return Result.success()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (
            intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            Log.i(TAG, "Событие восстановления: ${intent.action}")
            restoreReminders(context)
        }
    }
}

// ============================================================
// ОСНОВНОЕ ПРИЛОЖЕНИЕ
// ============================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesApp() {
    val context = LocalContext.current

    var notes by remember {
        mutableStateOf(NotesStore.load(context))
    }

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("Все") }
    var editing by remember { mutableStateOf<Note?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }

    var dark by remember {
        mutableStateOf(
            NotesStore.prefs(context).getBoolean("dark", false)
        )
    }

    var accent by remember {
        mutableIntStateOf(
            NotesStore.prefs(context).getInt("accent", 0)
        )
    }

    var showAlarmHelp by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !hasExactAlarmPermission(context)
        )
    }

    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) showAlarmHelp = true
    }

    fun update(list: List<Note>) {
        notes = list
        NotesStore.save(context, list)
    }

    val visible = notes
        .filter {
            when (filter) {
                "Архив" -> it.archived && !it.trashed
                "Корзина" -> it.trashed
                else -> !it.archived && !it.trashed
            }
        }
        .filter {
            it.title.contains(search, true) ||
                it.body.contains(search, true) ||
                it.category.contains(search, true)
        }
        .sortedWith(
            compareByDescending<Note> { it.pinned }
                .thenByDescending { it.id }
        )

    val primary = accentPalette[
        accent.coerceIn(0, accentPalette.lastIndex)
    ]

    val scheme = if (dark) {
        darkColorScheme(
            primary = primary,
            secondary = primary,
            tertiary = primary
        )
    } else {
        lightColorScheme(
            primary = primary,
            secondary = primary,
            tertiary = primary
        )
    }

    MaterialTheme(colorScheme = scheme) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                "Заметки",
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                when (filter) {
                                    "Архив" -> "Архив"
                                    "Корзина" -> "Корзина"
                                    else -> "Твои записи"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showSettings = true }
                        ) {
                            Icon(
                                Icons.Default.Palette,
                                "Настройки оформления"
                            )
                        }
                    }
                )
            },
            floatingActionButton = {
                if (filter != "Корзина") {
                    FloatingActionButton(
                        onClick = {
                            editing = null
                            showEditor = true
                        }
                    ) {
                        Icon(Icons.Default.Add, "Создать")
                    }
                }
            }
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp)
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Поиск заметок") },
                    leadingIcon = {
                        Icon(Icons.Default.Search, null)
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp)
                )

                Spacer(Modifier.height(12.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Все", "Архив", "Корзина").forEach {
                        FilterChip(
                            selected = filter == it,
                            onClick = { filter = it },
                            label = { Text(it) }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (visible.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                if (filter == "Корзина") {
                                    Icons.Default.DeleteOutline
                                } else {
                                    Icons.Default.StickyNote2
                                },
                                null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Spacer(Modifier.height(10.dp))

                            Text(
                                when (filter) {
                                    "Архив" -> "Архив пуст"
                                    "Корзина" -> "Корзина пуста"
                                    else -> "Пока нет заметок"
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(
                            bottom = 90.dp,
                            top = 2.dp
                        )
                    ) {
                        items(visible, key = { it.id }) { note ->
                            AnimatedVisibility(
                                visible = true,
                                enter = fadeIn() +
                                    slideInVertically { it / 5 },
                                exit = fadeOut() +
                                    slideOutVertically { it / 5 }
                            ) {
                                NoteCard(
                                    note = note,
                                    inTrash = filter == "Корзина",
                                    onOpen = {
                                        editing = note
                                        showEditor = true
                                    },
                                    onPin = {
                                        update(
                                            notes.map {
                                                if (it.id == note.id) {
                                                    it.copy(pinned = !it.pinned)
                                                } else {
                                                    it
                                                }
                                            }
                                        )
                                    },
                                    onArchive = {
                                        update(
                                            notes.map {
                                                if (it.id == note.id) {
                                                    it.copy(
                                                        archived = !it.archived
                                                    )
                                                } else {
                                                    it
                                                }
                                            }
                                        )
                                    },
                                    onDelete = {
                                        if (filter == "Корзина") {
                                            cancelReminder(context, note)
                                            update(
                                                notes.filterNot {
                                                    it.id == note.id
                                                }
                                            )
                                        } else {
                                            update(
                                                notes.map {
                                                    if (it.id == note.id) {
                                                        it.copy(
                                                            trashed = true,
                                                            archived = false
                                                        )
                                                    } else {
                                                        it
                                                    }
                                                }
                                            )

                                            cancelReminder(context, note)
                                        }
                                    },
                                    onRestore = {
                                        val restored = notes.map {
                                            if (it.id == note.id) {
                                                it.copy(trashed = false)
                                            } else {
                                                it
                                            }
                                        }

                                        update(restored)

                                        val restoredNote = restored.firstOrNull {
                                            it.id == note.id
                                        }

                                        if (
                                            restoredNote != null &&
                                            restoredNote.reminder >
                                            System.currentTimeMillis()
                                        ) {
                                            val scheduled = scheduleReminder(
                                                context,
                                                restoredNote
                                            )

                                            Toast.makeText(
                                                context,
                                                if (scheduled) {
                                                    "Напоминание восстановлено"
                                                } else {
                                                    "Не удалось восстановить напоминание"
                                                },
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else if (
                                            restoredNote != null &&
                                            restoredNote.reminder > 0L
                                        ) {
                                            restoreReminders(context)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showEditor) {
            NoteEditor(
                initial = editing,
                onDismiss = {
                    showEditor = false
                },
                onSave = { note ->
                    val old = editing

                    if (old != null) {
                        cancelReminder(context, old)
                    }

                    val updated = if (old == null) {
                        notes + note
                    } else {
                        notes.map {
                            if (it.id == note.id) note else it
                        }
                    }

                    update(updated)

                    if (note.reminder > System.currentTimeMillis()) {
                        val scheduled = scheduleReminder(context, note)

                        Toast.makeText(
                            context,
                            if (scheduled) {
                                "Напоминание запланировано"
                            } else {
                                "Не удалось запланировать напоминание"
                            },
                            if (scheduled) {
                                Toast.LENGTH_SHORT
                            } else {
                                Toast.LENGTH_LONG
                            }
                        ).show()

                        Log.i(
                            TAG,
                            "Сохранение заметки. id=${note.id}, " +
                                "scheduled=$scheduled, " +
                                "exactAlarmPermission=${hasExactAlarmPermission(context)}"
                        )

                        if (
                            Build.VERSION.SDK_INT >= 33 &&
                            context.checkSelfPermission(
                                Manifest.permission.POST_NOTIFICATIONS
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            permission.launch(
                                Manifest.permission.POST_NOTIFICATIONS
                            )
                        }

                        if (
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            !hasExactAlarmPermission(context)
                        ) {
                            showAlarmHelp = true
                        }
                    }

                    showEditor = false
                }
            )
        }

        if (showAlarmHelp) {
            AlertDialog(
                onDismissRequest = {
                    // Окно закрывается после проверки разрешения.
                },
                title = {
                    Text("Нужно разрешить точные будильники")
                },
                text = {
                    Text(
                        "Для работы напоминаний приложению нужен доступ " +
                            "«Будильники и напоминания». Нажми «Открыть настройки», " +
                            "включи разрешение для приложения «Заметки», вернись сюда " +
                            "и нажми «Проверить доступ». Пока разрешение не выдано, " +
                            "напоминания не будут запланированы. Также разреши " +
                            "уведомления приложению в системных настройках."
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (hasExactAlarmPermission(context)) {
                                showAlarmHelp = false
                                restoreReminders(context)
                            } else if (context is MainActivity) {
                                context.openExactAlarmSettings()
                            }
                        }
                    ) {
                        Text(
                            if (hasExactAlarmPermission(context)) {
                                "Проверить доступ"
                            } else {
                                "Открыть настройки"
                            }
                        )
                    }
                }
            )
        }

        if (showSettings) {
            AlertDialog(
                onDismissRequest = {
                    showSettings = false
                },
                title = {
                    Text("Настройки оформления")
                },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(
                            rememberScrollState()
                        ),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Режим", fontWeight = FontWeight.Bold)

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = !dark,
                                onClick = {
                                    dark = false

                                    NotesStore.prefs(context)
                                        .edit()
                                        .putBoolean("dark", false)
                                        .apply()
                                },
                                label = { Text("Светлый") },
                                leadingIcon = {
                                    Icon(Icons.Default.LightMode, null)
                                }
                            )

                            FilterChip(
                                selected = dark,
                                onClick = {
                                    dark = true

                                    NotesStore.prefs(context)
                                        .edit()
                                        .putBoolean("dark", true)
                                        .apply()
                                },
                                label = { Text("Тёмный") },
                                leadingIcon = {
                                    Icon(Icons.Default.DarkMode, null)
                                }
                            )
                        }

                        HorizontalDivider()

                        Text("Цвет темы", fontWeight = FontWeight.Bold)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            accentPalette.forEachIndexed { index, color ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .clip(CircleShape)
                                        .background(color)
                                        .border(
                                            width = if (accent == index) {
                                                3.dp
                                            } else {
                                                1.dp
                                            },
                                            color = if (accent == index) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                Color.Gray.copy(alpha = 0.4f)
                                            },
                                            shape = CircleShape
                                        )
                                        .clickable {
                                            accent = index

                                            NotesStore.prefs(context)
                                                .edit()
                                                .putInt("accent", index)
                                                .apply()
                                        }
                                )
                            }
                        }

                        Text(
                            "Цвет применяется к кнопкам, переключателям и элементам интерфейса.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider()

                        Text("Данные", fontWeight = FontWeight.Bold)

                        Text(
                            "Заметки хранятся на устройстве. Приложение работает без интернета.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider()

                        Text("Диагностика", fontWeight = FontWeight.Bold)

                        Text(
                            "Просмотр задержек и состояния напоминаний.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedButton(
                            onClick = {
                                showSettings = false
                                showDiagnostics = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.BugReport, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Открыть диагностику")
                        }

                        Text("Notes 2.1.2")
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showSettings = false
                        }
                    ) {
                        Text("Готово")
                    }
                }
            )
        }

        if (showDiagnostics) {
            ReminderDiagnosticsDialog(
                onDismiss = {
                    showDiagnostics = false
                }
            )
        }
    }
}

// ============================================================
// КАРТОЧКА ЗАМЕТКИ
// ============================================================

@Composable
fun NoteCard(
    note: Note,
    inTrash: Boolean,
    onOpen: () -> Unit,
    onPin: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit
) {
    val bg = cardPalette[
        note.color.coerceIn(0, cardPalette.lastIndex)
    ]

    val animatedBg by animateColorAsState(
        targetValue = bg,
        label = "note-card-color"
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { onOpen() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = animatedBg
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    note.title.ifBlank { "Без названия" },
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = Color(0xFF202124)
                )

                if (note.pinned && !inTrash) {
                    Icon(
                        Icons.Default.PushPin,
                        "Закреплено",
                        tint = Color(0xFF444444)
                    )
                }
            }

            if (note.body.isNotBlank()) {
                Spacer(Modifier.height(6.dp))

                Text(
                    note.body,
                    maxLines = 4,
                    color = Color(0xFF343434)
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (note.category.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                tagPalette[
                                    note.tagColor.coerceIn(
                                        0,
                                        tagPalette.lastIndex
                                    )
                                ]
                            )
                            .padding(
                                horizontal = 10.dp,
                                vertical = 5.dp
                            )
                    ) {
                        Text(
                            note.category,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    Text(
                        "Без категории",
                        fontSize = 12.sp,
                        color = Color.DarkGray
                    )
                }

                Spacer(Modifier.weight(1f))

                if (note.reminder > 0) {
                    Icon(
                        Icons.Default.Notifications,
                        "Напоминание",
                        tint = Color.DarkGray,
                        modifier = Modifier.size(18.dp)
                    )

                    Spacer(Modifier.width(4.dp))

                    Text(
                        SimpleDateFormat(
                            "dd.MM HH:mm",
                            Locale.getDefault()
                        ).format(Date(note.reminder)),
                        fontSize = 11.sp,
                        color = Color.DarkGray
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (inTrash) {
                    IconButton(onClick = onRestore) {
                        Icon(Icons.Default.Restore, "Восстановить")
                    }
                } else {
                    IconButton(onClick = onPin) {
                        Icon(Icons.Default.PushPin, "Закрепить")
                    }

                    IconButton(onClick = onArchive) {
                        Icon(Icons.Default.Archive, "Архив")
                    }
                }

                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        if (inTrash) "Удалить навсегда" else "В корзину"
                    )
                }
            }
        }
    }
}

// ============================================================
// ОКНО ДИАГНОСТИКИ
// ============================================================

@Composable
fun ReminderDiagnosticsDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    var events by remember {
        mutableStateOf(ReminderDiagnostics.load(context))
    }

    val dateFormat = remember {
        SimpleDateFormat(
            "dd.MM.yyyy HH:mm:ss",
            Locale.getDefault()
        )
    }

    val exactPermission = hasExactAlarmPermission(context)

    val notificationPermission =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Диагностика напоминаний")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Точные будильники: ${
                        if (exactPermission) "Разрешены" else "Запрещены"
                    }"
                )

                Text(
                    "Уведомления: ${
                        if (notificationPermission) "Разрешены" else "Запрещены"
                    }"
                )

                Text(
                    "Фоновые ограничения: невозможно достоверно определить",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                Text(
                    "Последние события (${events.size}/100)",
                    fontWeight = FontWeight.Bold
                )

                if (events.isEmpty()) {
                    Text(
                        "Событий пока нет. Создай напоминание и дождись его срабатывания."
                    )
                }

                events.asReversed().forEach { event ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                event.type,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                "ID: ${event.id}",
                                fontSize = 11.sp
                            )

                            if (event.plannedAt > 0L) {
                                Text(
                                    "План: ${
                                        dateFormat.format(Date(event.plannedAt))
                                    }",
                                    fontSize = 12.sp
                                )
                            }

                            Text(
                                "Факт: ${
                                    dateFormat.format(Date(event.actualAt))
                                }",
                                fontSize = 12.sp
                            )

                            if (event.plannedAt > 0L) {
                                Text(
                                    "Задержка: ${event.delayMs / 1000.0} сек.",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Text(
                                "Результат: ${event.result}",
                                fontSize = 12.sp
                            )

                            if (event.details.isNotBlank()) {
                                Text(
                                    event.details,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Column {
                TextButton(
                    onClick = {
                        events = ReminderDiagnostics.load(context)
                    }
                ) {
                    Text("Обновить")
                }

                TextButton(
                    onClick = {
                        val clipboard = context.getSystemService(
                            Context.CLIPBOARD_SERVICE
                        ) as ClipboardManager

                        clipboard.setPrimaryClip(
                            ClipData.newPlainText(
                                "Диагностика напоминаний",
                                ReminderDiagnostics.format(context)
                            )
                        )

                        Toast.makeText(
                            context,
                            "Журнал скопирован",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                ) {
                    Text("Скопировать журнал")
                }

                TextButton(
                    onClick = {
                        ReminderDiagnostics.clear(context)
                        events = emptyList()
                    }
                ) {
                    Text(
                        "Очистить журнал",
                        color = MaterialTheme.colorScheme.error
                    )
                }

                TextButton(onClick = onDismiss) {
                    Text("Закрыть")
                }
            }
        }
    )
}
// ============================================================
// РЕДАКТОР ЗАМЕТКИ
// ============================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditor(
    initial: Note?,
    onDismiss: () -> Unit,
    onSave: (Note) -> Unit
) {
    var title by remember {
        mutableStateOf(initial?.title ?: "")
    }

    var body by remember {
        mutableStateOf(initial?.body ?: "")
    }

    var category by remember {
        mutableStateOf(initial?.category ?: "Личное")
    }

    var color by remember {
        mutableIntStateOf(initial?.color ?: 0)
    }

    var tagColor by remember {
        mutableIntStateOf(initial?.tagColor ?: 0)
    }

    var reminder by remember {
        mutableLongStateOf(initial?.reminder ?: 0L)
    }

    var repeat by remember {
        mutableStateOf(initial?.repeat ?: "Нет")
    }

    var expanded by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val dateFormat = remember {
        SimpleDateFormat(
            "EEEE, d MMMM yyyy",
            Locale("ru")
        )
    }

    val timeFormat = remember {
        SimpleDateFormat(
            "HH:mm",
            Locale.getDefault()
        )
    }

    fun localDateToUtcMillis(calendar: Calendar): Long {
        val utc = Calendar.getInstance(
            TimeZone.getTimeZone("UTC")
        )

        utc.clear()

        utc.set(
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH),
            calendar.get(Calendar.DAY_OF_MONTH),
            0, 0, 0
        )

        return utc.timeInMillis
    }

    fun selectedUtcToLocalCalendar(millis: Long): Calendar {
        val utc = Calendar.getInstance(
            TimeZone.getTimeZone("UTC")
        ).apply {
            timeInMillis = millis
        }

        return Calendar.getInstance().apply {
            set(
                utc.get(Calendar.YEAR),
                utc.get(Calendar.MONTH),
                utc.get(Calendar.DAY_OF_MONTH),
                0, 0, 0
            )

            set(Calendar.MILLISECOND, 0)
        }
    }

    val initialCalendar = remember(reminder) {
        Calendar.getInstance().apply {
            if (reminder > 0L) {
                timeInMillis = reminder
            }
        }
    }

    val datePickerState = rememberDatePickerState(
        initialSelectedDateMillis = localDateToUtcMillis(
            initialCalendar
        )
    )

    val timePickerState = rememberTimePickerState(
        initialHour = initialCalendar.get(Calendar.HOUR_OF_DAY),
        initialMinute = initialCalendar.get(Calendar.MINUTE),
        is24Hour = true
    )

    fun openDatePicker() {
        datePickerState.selectedDateMillis = localDateToUtcMillis(
            Calendar.getInstance().apply {
                if (reminder > 0L) {
                    timeInMillis = reminder
                }
            }
        )

        showDatePicker = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial == null) {
                    "Новая заметка"
                } else {
                    "Редактирование"
                }
            )
        },
        text = {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Заголовок") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("Текст заметки") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text("Категория") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    "Цвет карточки",
                    fontWeight = FontWeight.Bold
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    cardPalette.forEachIndexed { index, c ->
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(c)
                                .border(
                                    if (color == index) 3.dp else 1.dp,
                                    if (color == index) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        Color.Gray
                                    },
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    color = index
                                }
                        )
                    }
                }

                Text(
                    "Цвет метки категории",
                    fontWeight = FontWeight.Bold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    tagPalette.forEachIndexed { index, c ->
                        Box(
                            Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    if (tagColor == index) 3.dp else 1.dp,
                                    if (tagColor == index) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        Color.Gray.copy(alpha = 0.5f)
                                    },
                                    CircleShape
                                )
                                .clickable {
                                    tagColor = index
                                }
                        )
                    }
                }

                HorizontalDivider()

                Text(
                    "Напоминание",
                    fontWeight = FontWeight.Bold
                )

                OutlinedButton(
                    onClick = { openDatePicker() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CalendarMonth, null)
                    Spacer(Modifier.width(8.dp))

                    Text(
                        if (reminder == 0L) {
                            "Выбрать дату и время"
                        } else {
                            "Изменить дату и время"
                        }
                    )
                }

                AnimatedVisibility(
                    visible = reminder > 0L,
                    enter = fadeIn() + slideInVertically(),
                    exit = fadeOut() + slideOutVertically()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Event,
                                null,
                                tint = MaterialTheme.colorScheme.primary
                            )

                            Spacer(Modifier.width(8.dp))

                            Text(
                                dateFormat.format(Date(reminder)),
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Schedule,
                                null,
                                tint = MaterialTheme.colorScheme.primary
                            )

                            Spacer(Modifier.width(8.dp))

                            Text(
                                timeFormat.format(Date(reminder)),
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Повтор:")

                            Spacer(Modifier.width(8.dp))

                            Box {
                                TextButton(
                                    onClick = { expanded = true }
                                ) {
                                    Text(repeat)
                                    Icon(Icons.Default.ArrowDropDown, null)
                                }

                                DropdownMenu(
                                    expanded = expanded,
                                    onDismissRequest = {
                                        expanded = false
                                    }
                                ) {
                                    listOf(
                                        "Нет",
                                        "Ежедневно",
                                        "Еженедельно"
                                    ).forEach {
                                        DropdownMenuItem(
                                            text = { Text(it) },
                                            onClick = {
                                                repeat = it
                                                expanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        TextButton(
                            onClick = {
                                reminder = 0L
                                repeat = "Нет"
                            }
                        ) {
                            Icon(Icons.Default.Close, null)
                            Spacer(Modifier.width(5.dp))
                            Text("Убрать напоминание")
                        }
                    }
                }

                if (
                    reminder > 0L &&
                    reminder <= System.currentTimeMillis()
                ) {
                    Text(
                        "Выбранное время уже прошло. Выбери будущее время.",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = reminder == 0L ||
                    reminder > System.currentTimeMillis(),
                onClick = {
                    val id = initial?.id
                        ?: UUID.randomUUID().toString()

                    onSave(
                        Note(
                            id = id,
                            title = title.trim(),
                            body = body,
                            category = category.trim(),
                            color = color,
                            pinned = initial?.pinned ?: false,
                            archived = initial?.archived ?: false,
                            trashed = initial?.trashed ?: false,
                            reminder = reminder,
                            repeat = repeat,
                            tagColor = tagColor
                        )
                    )
                }
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )

    if (showDatePicker) {
        DatePickerDialog(
            onDismissRequest = {
                showDatePicker = false
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDatePicker = false
                        showTimePicker = true
                    }
                ) {
                    Text("Далее")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDatePicker = false
                    }
                ) {
                    Text("Отмена")
                }
            }
        ) {
            DatePicker(
                state = datePickerState,
                showModeToggle = true
            )
        }
    }

    if (showTimePicker) {
        AlertDialog(
            onDismissRequest = {
                showTimePicker = false
            },
            title = {
                Text("Выбери время")
            },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "Укажи часы и минуты",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    TimePicker(state = timePickerState)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val selectedMillis =
                            datePickerState.selectedDateMillis

                        if (selectedMillis != null) {
                            val selected =
                                selectedUtcToLocalCalendar(selectedMillis)

                            selected.set(
                                Calendar.HOUR_OF_DAY,
                                timePickerState.hour
                            )

                            selected.set(
                                Calendar.MINUTE,
                                timePickerState.minute
                            )

                            selected.set(Calendar.SECOND, 0)
                            selected.set(Calendar.MILLISECOND, 0)

                            reminder = selected.timeInMillis
                        }

                        showTimePicker = false
                    }
                ) {
                    Text("Готово")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showTimePicker = false
                    }
                ) {
                    Text("Отмена")
                }
            }
        )
    }
}