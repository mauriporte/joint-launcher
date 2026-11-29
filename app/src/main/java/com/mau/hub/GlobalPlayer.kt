package com.mau.hub

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/**
 * "Global Player" / "Reproductor global": what every device on the network is playing, with its controls, from Joint Remote's
 * local API (ContentProvider com.mau.remote.now, signature permission: both apps signed with the same key). One line per
 * device that's playing or paused: the real state (never a combined ⏯), and the button that does the real next step.
 * projectM's buttons show under a device where it runs. Class names stay fixed: placed widgets point at them.
 */
class GlobalPlayerWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        Accent.load(c)
        ids.forEach { id -> m.updateAppWidget(id, views(c, id)) }
        m.notifyAppWidgetViewDataChanged(ids, R.id.gp_list)
        GlobalPlayer.bg { GlobalPlayer.call(c, "watch") } // Joint Remote then says NOW_CHANGED while the screen is on
    }

    override fun onDisabled(c: Context) = GlobalPlayer.bg { GlobalPlayer.call(c, "unwatch") }

    override fun onReceive(c: Context, i: Intent) {
        if (i.action == GlobalPlayer.SEND) {
            val dev = i.getStringExtra("device") ?: return; val act = i.getStringExtra("cmd") ?: return
            val done = goAsync()
            Thread {
                try { GlobalPlayer.call(c, "send", dev, Bundle().apply { putString("action", act) }); Thread.sleep(600); GlobalPlayer.refresh(c) }
                finally { done.finish() }
            }.start()
            return
        }
        if (i.action == GlobalPlayer.REFRESH) { GlobalPlayer.refresh(c); GlobalPlayer.bg { GlobalPlayer.call(c, "watch") }; return }
        super.onReceive(c, i)
    }

    /** Joint Remote's NOW_CHANGED (only apps signed like it may send it: manifest permission) re-reads the list. */
    class Changed : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = GlobalPlayer.refresh(c)
    }

    private fun views(c: Context, id: Int) = RemoteViews(c.packageName, R.layout.gp_widget).apply {
        val es = GlobalPlayer.es(c)
        setTextViewText(R.id.gp_title, if (es) "Reproductor global" else "Global Player")
        setTextViewText(R.id.gp_empty, if (es) "Nada en reproducción" else "Nothing playing")
        setRemoteAdapter(R.id.gp_list, Intent(c, GlobalPlayerService::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).setData(Uri.parse("gp://widget/$id")))
        setEmptyView(R.id.gp_list, R.id.gp_empty)
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0 // the template takes each row's extras
        setPendingIntentTemplate(R.id.gp_list, PendingIntent.getBroadcast(c, 1,
            Intent(c, GlobalPlayerWidget::class.java).setAction(GlobalPlayer.SEND), PendingIntent.FLAG_UPDATE_CURRENT or mutable))
        setOnClickPendingIntent(R.id.gp_title, PendingIntent.getBroadcast(c, 2,
            Intent(c, GlobalPlayerWidget::class.java).setAction(GlobalPlayer.REFRESH), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }
}

class GlobalPlayerService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val c: Context) : RemoteViewsFactory {
        private var rows: List<GlobalPlayer.Row> = emptyList()

        // runs on a binder thread, so the blocking query (≤ 3 s) is fine here
        override fun onDataSetChanged() { rows = GlobalPlayer.read(c) }
        override fun getCount() = rows.size
        override fun getViewAt(pos: Int): RemoteViews = rows.getOrNull(pos)?.let { GlobalPlayer.row(c, it) }
            ?: RemoteViews(c.packageName, R.layout.gp_row)
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(pos: Int) = rows.getOrNull(pos)?.id?.hashCode()?.toLong() ?: pos.toLong()
        override fun hasStableIds() = true
        override fun onCreate() = Unit
        override fun onDestroy() = Unit
    }
}

internal object GlobalPlayer {
    const val SEND = "com.mau.hub.GP_SEND"
    const val REFRESH = "com.mau.hub.GP_REFRESH"
    private val URI = Uri.parse("content://com.mau.remote.now/devices")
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

    fun refresh(c: Context) {
        val m = AppWidgetManager.getInstance(c)
        m.notifyAppWidgetViewDataChanged(m.getAppWidgetIds(ComponentName(c, GlobalPlayerWidget::class.java)), R.id.gp_list)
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
                    if (state !in SHOWN && (state == "offline" || !(music || pm))) continue
                    add(Row(s("id") ?: continue, s("name") ?: "?", s("app"), s("title"), s("artist"),
                        state != "paused", n("projectm") == 1, n("vis_locked") == 1, state in SHOWN, music, pm))
                }
            }
        }
    } catch (e: Exception) { listOf(Row(null, if (es(c)) "Joint Remote no disponible" else "Joint Remote not available", null, null, null, false, false, false)) }

    private val SHOWN = setOf("playing", "paused", "buffering")

    fun row(c: Context, r: Row) = RemoteViews(c.packageName, R.layout.gp_row).apply {
        val es = es(c)
        setTextViewText(R.id.gp_device, listOfNotNull(r.name, r.app?.substringAfterLast('.')?.takeIf { r.id != null }).joinToString(" · "))
        setTextViewText(R.id.gp_song, listOfNotNull(r.title, r.artist).joinToString(" — "))
        val controls = if (r.id == null || !r.active) View.GONE else View.VISIBLE
        listOf(R.id.gp_prev, R.id.gp_play, R.id.gp_next, R.id.gp_state).forEach { setViewVisibility(it, controls) }
        setViewVisibility(R.id.gp_vis, if (r.projectm) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_open, if (r.hasMusic || r.hasPm) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_open_music, if (r.hasMusic) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_open_pm, if (r.hasPm) View.VISIBLE else View.GONE)
        if (r.id == null) return@apply
        fun on(view: Int, cmd: String) = setOnClickFillInIntent(view, Intent().putExtra("device", r.id).putExtra("cmd", cmd))
        setTextViewText(R.id.gp_open_music, if (es) "Abrir Flux Music" else "Open Flux Music")
        setTextViewText(R.id.gp_open_pm, if (es) "Abrir projectM" else "Open projectM")
        on(R.id.gp_open_music, "launch_flux_music"); on(R.id.gp_open_pm, "launch_projectm")
        if (!r.active) return@apply
        // the button does the real next step; the small icon at the end says what it's really doing now
        setImageViewResource(R.id.gp_play, if (r.playing) R.drawable.ic_pause else R.drawable.ic_play)
        setInt(R.id.gp_play, "setColorFilter", ACCENT)
        setImageViewResource(R.id.gp_state, if (r.playing) R.drawable.ic_play else R.drawable.ic_pause)
        setInt(R.id.gp_state, "setColorFilter", 0xFF8A8A8E.toInt())
        on(R.id.gp_prev, "previous"); on(R.id.gp_next, "next"); on(R.id.gp_play, if (r.playing) "pause" else "play")
        setTextViewText(R.id.gp_vis_prev, if (es) "Vis anterior" else "Previous vis")
        setTextViewText(R.id.gp_vis_next, if (es) "Vis siguiente" else "Next vis")
        setTextViewText(R.id.gp_vis_lock, when {
            r.visLocked -> if (es) "🔒 Vis bloqueada" else "🔒 Vis locked"
            else -> if (es) "🔓 Bloquear vis" else "🔓 Lock vis"
        })
        on(R.id.gp_vis_prev, "vis_prev"); on(R.id.gp_vis_next, "vis_next"); on(R.id.gp_vis_lock, "vis_lock")
    }
}
