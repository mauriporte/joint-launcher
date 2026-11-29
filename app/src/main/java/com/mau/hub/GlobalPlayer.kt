package com.mau.hub

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews

/**
 * "Global Player" / "Reproductor global": what every device on the network is playing, with its controls, from Joint Remote's
 * local API (ContentProvider com.mau.remote.now, signature permission: both apps signed with the same key). One line per
 * device that's playing or paused: the real state (never a combined ⏯), and the button that does the real next step.
 * projectM's buttons show under a device where it runs. Rows go straight into the widget (no inner list): nothing scrolls,
 * every button shows, and the widget is sized to fit. Class names stay fixed: placed widgets point at them.
 */
class GlobalPlayerWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        GlobalPlayer.bg { GlobalPlayer.call(c, "watch") } // Joint Remote then says NOW_CHANGED while the screen is on
        GlobalPlayer.refreshAsync(c, goAsync())
    }

    override fun onDisabled(c: Context) = GlobalPlayer.bg { GlobalPlayer.call(c, "unwatch") }

    override fun onReceive(c: Context, i: Intent) {
        if (i.action == GlobalPlayer.SEND) {
            val dev = i.getStringExtra("device") ?: return; val act = i.getStringExtra("cmd") ?: return
            val done = goAsync()
            Thread {
                try { runCatching { GlobalPlayer.call(c, "send", dev, Bundle().apply { putString("action", act) }) }; Thread.sleep(600); GlobalPlayer.refresh(c) }
                finally { done.finish() }
            }.start()
            return
        }
        if (i.action == GlobalPlayer.REFRESH) { GlobalPlayer.bg { GlobalPlayer.call(c, "watch") }; GlobalPlayer.refreshAsync(c, goAsync()); return }
        super.onReceive(c, i)
    }

    /** Joint Remote's NOW_CHANGED (only apps signed like it may send it: manifest permission) re-reads the list. */
    class Changed : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = GlobalPlayer.refreshAsync(c, goAsync())
    }
}

internal object GlobalPlayer {
    const val SEND = "com.mau.hub.GP_SEND"
    const val REFRESH = "com.mau.hub.GP_REFRESH"
    private val URI get() = Uri.parse("content://com.mau.remote.now/devices") // a getter: unit tests have no Uri
    private const val AUTH = "com.mau.remote.now"

    /** One device; [id] is null for the "Joint Remote not available" line. */
    data class Row(val id: String?, val name: String, val app: String?, val title: String?, val artist: String?,
                   val playing: Boolean, val projectm: Boolean, val visLocked: Boolean,
                   val active: Boolean = true, val hasMusic: Boolean = false, val hasPm: Boolean = false)

    fun es(c: Context) = c.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("lang", "auto")
        .let { if (it == "en" || it == "es") it == "es" else java.util.Locale.getDefault().language == "es" }

    fun bg(fn: () -> Unit) = Thread { runCatching(fn) }.start()

    fun call(c: Context, method: String, arg: String? = null, extras: Bundle? = null): Bundle? =
        c.contentResolver.call(Uri.parse("content://$AUTH"), method, arg, extras)

    /** Re-reads Joint Remote and redraws every placed Global Player. Blocking (the query takes up to 3 s): not on the main thread. */
    fun refresh(c: Context) {
        Accent.load(c)
        val m = AppWidgetManager.getInstance(c)
        val ids = m.getAppWidgetIds(ComponentName(c, GlobalPlayerWidget::class.java)).takeIf { it.isNotEmpty() } ?: return
        val v = views(c, read(c))
        ids.forEach { m.updateAppWidget(it, v) }
    }

    fun refreshAsync(c: Context, done: android.content.BroadcastReceiver.PendingResult) =
        Thread { try { runCatching { refresh(c) } } finally { done.finish() } }.start()

    // every device's row added straight into the widget: no inner list, so nothing scrolls and every button shows (Mau, 29/11)
    private fun views(c: Context, rows: List<Row>) = RemoteViews(c.packageName, R.layout.gp_widget).apply {
        val es = es(c)
        setTextViewText(R.id.gp_title, if (es) "Reproductor global" else "Global Player")
        setTextViewText(R.id.gp_empty, if (es) "Nada en reproducción" else "Nothing playing")
        setViewVisibility(R.id.gp_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
        removeAllViews(R.id.gp_rows)
        rows.forEach { addView(R.id.gp_rows, row(c, it)) }
        setOnClickPendingIntent(R.id.gp_title, PendingIntent.getBroadcast(c, 2,
            Intent(c, GlobalPlayerWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    /** Devices playing or paused, plus idle ones with Flux Music or projectM to open, in Joint Remote's order; a single "not available" line when the query fails. */
    fun read(c: Context): List<Row> = try {
        c.contentResolver.query(URI, null, null, null, null)!!.use { cur ->
            fun s(col: String) = cur.getColumnIndex(col).takeIf { it >= 0 && !cur.isNull(it) }?.let(cur::getString)
            fun n(col: String) = cur.getColumnIndex(col).takeIf { it >= 0 && !cur.isNull(it) }?.let(cur::getInt) ?: 0
            buildList {
                while (cur.moveToNext()) {
                    val state = s("state") ?: continue
                    val music = n("has_flux_music") == 1; val pm = n("has_projectm") == 1 // contract v3
                    // playing or paused: the whole line; idle but answering: only its Open buttons (Mau: "for every device")
                    if (state !in SHOWN && (state == "offline" || !(music || pm || n("projectm") == 1))) continue
                    add(Row(s("id") ?: continue, s("name") ?: "?", s("app"), s("title"), s("artist"),
                        state != "paused", n("projectm") == 1, n("vis_locked") == 1, state in SHOWN, music, pm))
                }
            }
        }
    } catch (e: Exception) { listOf(Row(null, if (es(c)) "Joint Remote no disponible" else "Joint Remote not available", null, null, null, false, false, false)) }

    private val SHOWN = setOf("playing", "paused", "buffering")

    private val GENERIC = setOf("beta", "android", "app", "mobile", "tv", "client", "player", "release", "debug", "free", "pro", "lite", "tablet", "phone", "music", "mediaclient", "livingroom", "androidtv", "ninja")

    /** Joint Remote gives a package: its label when it's installed here, else its telling word (org.smarttube.beta → Smarttube). */
    fun appName(c: Context, app: String): String {
        if ('.' !in app) return app // already a name
        runCatching { c.packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)).toString() } }.getOrNull()?.let { return it }
        return nameOf(app)
    }

    fun nameOf(pkg: String): String = pkg.split('.').filter { it.isNotEmpty() }
        .lastOrNull { it.lowercase() !in GENERIC && it.lowercase() !in setOf("com", "org", "net", "io", "me") }
        ?.replaceFirstChar { it.uppercase() } ?: pkg

    fun row(c: Context, r: Row) = RemoteViews(c.packageName, R.layout.gp_row).apply {
        val es = es(c)
        setTextViewText(R.id.gp_device, listOfNotNull(r.name, r.app?.let { appName(c, it) }?.takeIf { r.id != null }).joinToString(" · "))
        val song = listOfNotNull(r.title, r.artist).filter { it.isNotBlank() }.joinToString(" — ")
        setTextViewText(R.id.gp_song, song)
        setViewVisibility(R.id.gp_song, if (song.isEmpty()) View.GONE else View.VISIBLE) // idle lines: no empty title line
        val controls = if (r.id == null || !r.active) View.GONE else View.VISIBLE
        listOf(R.id.gp_prev, R.id.gp_play, R.id.gp_next, R.id.gp_state).forEach { setViewVisibility(it, controls) }
        setViewVisibility(R.id.gp_vis, if (r.projectm) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_open, if (r.hasMusic || r.hasPm) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_open_music, if (r.hasMusic) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_open_pm, if (r.hasPm) View.VISIBLE else View.GONE)
        if (r.id == null) return@apply
        fun on(view: Int, cmd: String) = setOnClickPendingIntent(view, PendingIntent.getBroadcast(c, "${r.id}|$cmd".hashCode(),
            Intent(c, GlobalPlayerWidget::class.java).setAction(SEND).putExtra("device", r.id).putExtra("cmd", cmd),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        setTextViewText(R.id.gp_open_music, if (es) "Abrir Flux Music" else "Open Flux Music")
        setTextViewText(R.id.gp_open_pm, if (es) "Abrir projectM" else "Open projectM")
        on(R.id.gp_open_music, "launch_flux_music"); on(R.id.gp_open_pm, "launch_projectm")
        setTextViewText(R.id.gp_vis_prev, if (es) "Vis anterior" else "Previous vis")
        setTextViewText(R.id.gp_vis_next, if (es) "Vis siguiente" else "Next vis")
        setTextViewText(R.id.gp_vis_lock, when {
            r.visLocked -> if (es) "🔒 Vis bloqueada" else "🔒 Vis locked"
            else -> if (es) "🔓 Bloquear vis" else "🔓 Lock vis"
        })
        on(R.id.gp_vis_prev, "vis_prev"); on(R.id.gp_vis_next, "vis_next"); on(R.id.gp_vis_lock, "vis_lock")
        // projectM can run on an idle device: its buttons are set above, before the media controls
        if (!r.active) return@apply
        // the button does the real next step; the small icon at the end says what it's really doing now
        setImageViewResource(R.id.gp_play, if (r.playing) R.drawable.ic_pause else R.drawable.ic_play)
        setInt(R.id.gp_play, "setColorFilter", ACCENT)
        setImageViewResource(R.id.gp_state, if (r.playing) R.drawable.ic_play else R.drawable.ic_pause)
        setInt(R.id.gp_state, "setColorFilter", 0xFF8A8A8E.toInt())
        on(R.id.gp_prev, "previous"); on(R.id.gp_next, "next"); on(R.id.gp_play, if (r.playing) "pause" else "play")
    }
}
