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
        if (i.action == GlobalPlayer.DRAWER) {
            val dev = i.getStringExtra("device") ?: return
            GlobalPlayer.toggleDrawer(c, dev); val done = goAsync()
            Thread { try { runCatching { GlobalPlayer.redraw(c) } } finally { done.finish() } }.start()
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
    const val DRAWER = "com.mau.hub.GP_DRAWER"

    /** Devices whose Controls drawer is open (kept in the launcher, so it survives redraws). */
    fun openDrawers(c: Context): Set<String> = prefs(c).getStringSet("gp_drawers", null) ?: emptySet()
    fun toggleDrawer(c: Context, id: String) {
        val now = openDrawers(c).toMutableSet().apply { if (!add(id)) remove(id) }
        prefs(c).edit().putStringSet("gp_drawers", now).apply()
    }
    @Volatile private var last: List<Row>? = null // the last read, so opening a drawer redraws at once

    /** Redraws from the last read (no 3 s query); reads again if there is none. */
    fun redraw(c: Context) {
        val rows = last ?: return refresh(c)
        val m = AppWidgetManager.getInstance(c)
        val v = views(c, rows)
        m.getAppWidgetIds(ComponentName(c, GlobalPlayerWidget::class.java)).forEach { m.updateAppWidget(it, v) }
    }
    private val URI get() = Uri.parse("content://com.mau.remote.now/devices") // a getter: unit tests have no Uri
    private const val AUTH = "com.mau.remote.now"

    /** One device; [id] is null for the "Joint Remote not available" line. */
    data class Row(val id: String?, val name: String, val app: String?, val title: String?, val artist: String?,
                   val playing: Boolean, val projectm: Boolean, val visLocked: Boolean,
                   val active: Boolean = true, val hasMusic: Boolean = false, val hasPm: Boolean = false, val offline: Boolean = false,
                   val follow: Boolean? = null) // v5: projectM follows the last change made anywhere (null: Joint Remote doesn't say)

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
        val rows = read(c).also { last = it }
        ids.forEach { m.updateAppWidget(it, views(c, rows)) }
        // Joint Remote restarting (its own update) fails the read or answers empty, and its watch list dies with it: try again
        // a few times, signing up again, instead of showing "not available" until something else redraws (29/11, JR 0.49)
        if ((rows.isEmpty() || rows.first().id == null) && retrying.compareAndSet(false, true)) Thread {
            try {
                for (i in 1..4) {
                    Thread.sleep(5000)
                    runCatching { call(c, "watch") }
                    val again = read(c)
                    if (again.isNotEmpty() && again.first().id != null) { last = again; ids.forEach { m.updateAppWidget(it, views(c, again)) }; break }
                }
            } finally { retrying.set(false) }
        }.start()
    }
    private val retrying = java.util.concurrent.atomic.AtomicBoolean(false)

    // done is null when onUpdate is called directly (Jarvis.refreshWidgets after an update): goAsync() only works inside onReceive
    fun refreshAsync(c: Context, done: android.content.BroadcastReceiver.PendingResult?) =
        Thread { try { runCatching { refresh(c) } } finally { done?.finish() } }.start()

    // every device's row added straight into the widget: no inner list, so nothing scrolls and every button shows (Mau, 29/11)
    private fun views(c: Context, rows: List<Row>) = RemoteViews(c.packageName, R.layout.gp_widget).apply {
        val es = es(c)
        setTextViewText(R.id.gp_title, if (es) "Reproductor global" else "Global Player")
        setTextViewText(R.id.gp_empty, if (es) "Nada en reproducción" else "Nothing playing")
        setViewVisibility(R.id.gp_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
        removeAllViews(R.id.gp_rows)
        rows.forEach { addView(R.id.gp_rows, row(c, it)) }
        setTextViewText(R.id.gp_order, if (es) "≡ Ordenar" else "≡ Reorder")
        setOnClickPendingIntent(R.id.gp_order, PendingIntent.getActivity(c, 3, Intent(c, GlobalPlayerOrder::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        setOnClickPendingIntent(R.id.gp_title, PendingIntent.getBroadcast(c, 2,
            Intent(c, GlobalPlayerWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    /** Every device Joint Remote knows (offline ones greyed), in Joint Remote's order; a single "not available" line when the query fails. */
    fun read(c: Context): List<Row> = try {
        c.contentResolver.query(URI, null, null, null, null)!!.use { cur ->
            fun s(col: String) = cur.getColumnIndex(col).takeIf { it >= 0 && !cur.isNull(it) }?.let(cur::getString)
            fun n(col: String) = cur.getColumnIndex(col).takeIf { it >= 0 && !cur.isNull(it) }?.let(cur::getInt) ?: 0
            buildList {
                while (cur.moveToNext()) {
                    val state = s("state") ?: continue
                    val music = n("has_flux_music") == 1; val pm = n("has_projectm") == 1 // contract v3
                    // every device shows (Mau): playing or paused, the whole line; idle, its Open buttons; offline or
                    // erroring (no answer, e.g. its Joint Remote lost notification access), a greyed line saying so
                    val off = state == "offline"
                    add(Row(s("id") ?: continue, s("name") ?: "?", (s("app_label") ?: s("app")).takeUnless { off }, s("title").takeUnless { off }, s("artist").takeUnless { off },
                        state != "paused", !off && (n("projectm") == 1 || pm), n("vis_locked") == 1, // vis buttons wherever projectM is installed (Mau), not only when Joint Remote sees it running
                        state in SHOWN, music && !off, pm && !off, off,
                        cur.getColumnIndex("vis_follow").takeIf { it >= 0 && !cur.isNull(it) }?.let { cur.getInt(it) == 1 }))
                }
            }
        }.let { rows -> ordered(c, rows) { it.id } }
    } catch (e: Exception) { listOf(Row(null, if (es(c)) "Joint Remote no disponible" else "Joint Remote not available", null, null, null, false, false, false)) }

    private val SHOWN = setOf("playing", "paused", "buffering")

    private fun prefs(c: Context) = c.getSharedPreferences("hub", Context.MODE_PRIVATE)
    fun saveOrder(c: Context, ids: List<String>) = prefs(c).edit().putString("gp_order", ids.joinToString(",")).apply()

    /** Mau's own order (Reorder), by device id; ones not in it keep Joint Remote's order, after them. */
    fun <T> ordered(c: Context, items: List<T>, id: (T) -> String?): List<T> {
        val order = prefs(c).getString("gp_order", null)?.split(',') ?: return items
        return sortBy(order, items, id)
    }
    fun <T> sortBy(order: List<String>, items: List<T>, id: (T) -> String?): List<T> {
        val at = order.withIndex().associate { it.value to it.index }
        return items.sortedBy { at[id(it)] ?: Int.MAX_VALUE } // stable: unknown ones keep their place among themselves, at the end
    }
    fun ordered(c: Context, devices: List<Pair<String, String>>) = ordered(c, devices) { it.first }

    /** Every device Joint Remote knows (any state), as id → name, for Reorder. Throws when Joint Remote can't be read. */
    fun all(c: Context): List<Pair<String, String>> = c.contentResolver.query(URI, null, null, null, null)!!.use { cur ->
        val i = cur.getColumnIndex("id"); val n = cur.getColumnIndex("name")
        buildList { while (cur.moveToNext()) if (!cur.isNull(i)) add(cur.getString(i) to (cur.getString(n) ?: "?")) }
    }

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
        setTextViewText(R.id.gp_device, listOfNotNull(r.name, r.app?.let { appName(c, it) }?.takeIf { r.id != null },
            (if (es) "sin conexión" else "offline").takeIf { r.offline }).joinToString(" - ")) // app: Joint Remote's app_label first, else the package (named here)
        setFloat(R.id.gp_row, "setAlpha", if (r.offline) 0.45f else 1f)
        val song = listOfNotNull(r.title, r.artist).filter { it.isNotBlank() }.joinToString(" — ")
        setTextViewText(R.id.gp_song, song)
        setViewVisibility(R.id.gp_song, if (song.isEmpty()) View.GONE else View.VISIBLE) // idle lines: no empty title line
        val media = r.id != null && r.active && !r.offline
        setViewVisibility(R.id.gp_state, if (media) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_controls, if (media) View.VISIBLE else View.GONE)
        // the media buttons live in a drawer, opened per device by "Controls" (Mau's layout)
        setViewVisibility(R.id.gp_drawer, if (media && r.id in openDrawers(c)) View.VISIBLE else View.GONE)
        // one row of buttons: Follow, Open Flux Music, Open projectM, Vis −, Vis +, Lock, Controls
        setViewVisibility(R.id.gp_vis, if (media || r.projectm || r.hasMusic || r.hasPm) View.VISIBLE else View.GONE)
        listOf(R.id.gp_vis_prev, R.id.gp_vis_next, R.id.gp_vis_lock).forEach { setViewVisibility(it, if (r.projectm) View.VISIBLE else View.GONE) }
        setViewVisibility(R.id.gp_vis_follow, if (r.projectm) View.VISIBLE else View.GONE) // like the other vis buttons; unknown shows as off
        setViewVisibility(R.id.gp_open_music, if (r.hasMusic) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.gp_open_pm, if (r.hasPm) View.VISIBLE else View.GONE)
        if (r.id == null) return@apply
        fun on(view: Int, cmd: String) = setOnClickPendingIntent(view, PendingIntent.getBroadcast(c, "${r.id}|$cmd".hashCode(),
            Intent(c, GlobalPlayerWidget::class.java).setAction(SEND).putExtra("device", r.id).putExtra("cmd", cmd),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        // icon-only (Mau): Flux Music's own icon, projectM a thick M; the name stays for screen readers
        setContentDescription(R.id.gp_open_music, if (es) "Abrir Flux Music" else "Open Flux Music")
        setContentDescription(R.id.gp_open_pm, if (es) "Abrir projectM" else "Open projectM")
        on(R.id.gp_open_music, "launch_flux_music"); on(R.id.gp_open_pm, "launch_projectm")
        setTextViewText(R.id.gp_vis_prev, "Vis\n<<")
        setTextViewText(R.id.gp_vis_next, "Vis\n>>")
        val open = r.id in openDrawers(c)
        setTextViewText(R.id.gp_controls, if (open) "▴" else "▾") // only the arrow (Mau)
        setContentDescription(R.id.gp_controls, if (es) "Controles" else "Controls")
        setInt(R.id.gp_controls, "setBackgroundResource", if (open) R.drawable.gp_btn_on else R.drawable.gp_btn)
        setOnClickPendingIntent(R.id.gp_controls, PendingIntent.getBroadcast(c, "${r.id}|drawer".hashCode(),
            Intent(c, GlobalPlayerWidget::class.java).setAction(DRAWER).putExtra("device", r.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        setTextViewText(R.id.gp_vis_lock, when {
            // only the padlock, in its real state (Mau)
            r.visLocked -> "🔒"
            else -> "🔓"
        })
        setContentDescription(R.id.gp_vis_lock, if (r.visLocked) (if (es) "Vis bloqueada" else "Vis locked") else (if (es) "Bloquear vis" else "Lock vis"))
        // lock and follow send the state they want, not a toggle: a message arriving twice can't undo the press (contract v7, Joint Remote 0.48)
        on(R.id.gp_vis_prev, "vis_prev"); on(R.id.gp_vis_next, "vis_next"); on(R.id.gp_vis_lock, if (r.visLocked) "vis_lock_off" else "vis_lock_on")
        // its real state: following shows whatever projectM changed last (e.g. on the phone in use)
        setTextViewText(R.id.gp_vis_follow, if (r.follow == true) (if (es) "🔗 Siguiendo" else "🔗 Following") else (if (es) "🔗 Seguir" else "🔗 Follow"))
        setInt(R.id.gp_vis_follow, "setBackgroundResource", if (r.follow == true) R.drawable.gp_btn_on else R.drawable.gp_btn)
        setTextColor(R.id.gp_vis_follow, if (r.follow == true) ACCENT else 0xFFF2F2F2.toInt()) // on: the accent in text and outline, no fill
        on(R.id.gp_vis_follow, if (r.follow == true) "vis_follow_off" else "vis_follow_on")
        // projectM can run on an idle device: its buttons are set above, before the media controls
        if (!r.active) return@apply
        // the drawer's middle button does the real next step; the small icon by the name says what it's really doing now
        setImageViewResource(R.id.gp_play, if (r.playing) R.drawable.ic_pause else R.drawable.ic_play)
        setInt(R.id.gp_play, "setColorFilter", ACCENT)
        setImageViewResource(R.id.gp_state, if (r.playing) R.drawable.ic_play else R.drawable.ic_pause)
        setInt(R.id.gp_state, "setColorFilter", 0xFF8A8A8E.toInt())
        on(R.id.gp_prev, "previous"); on(R.id.gp_next, "next"); on(R.id.gp_play, if (r.playing) "pause" else "play")
    }
}

/**
 * Global Player's "Reorder" / "Ordenar": every device Joint Remote knows, dragged into the order the widget shows them
 * (by the handle on the left, or a long press). Saved in the launcher by device id; devices it hasn't seen go at the end.
 */
class GlobalPlayerOrder : android.app.Activity() {
    private val devices = mutableListOf<Pair<String, String>>() // id, name

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val es = GlobalPlayer.es(this)
        val status = android.widget.TextView(this).apply {
            setTextColor(TEXT_MUTED); textSize = 14f; text = if (es) "Cargando…" else "Loading…"; setPadding(0, dp(8), 0, dp(12))
        }
        val rv = androidx.recyclerview.widget.RecyclerView(this).apply { layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@GlobalPlayerOrder) }
        lateinit var drag: androidx.recyclerview.widget.ItemTouchHelper
        val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            override fun getItemCount() = devices.size
            override fun onCreateViewHolder(p: android.view.ViewGroup, t: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                val handle = android.widget.ImageView(this@GlobalPlayerOrder).apply { setImageResource(R.drawable.ic_rows); setColorFilter(TEXT_MUTED) }
                val name = android.widget.TextView(this@GlobalPlayerOrder).apply { setTextColor(android.graphics.Color.WHITE); textSize = 17f }
                val row = android.widget.LinearLayout(this@GlobalPlayerOrder).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(14), dp(12), dp(14))
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF1C1C1F.toInt()) }
                    // the handle on the LEFT: Mau is left-handed
                    addView(handle, android.widget.LinearLayout.LayoutParams(dp(28), dp(28)))
                    addView(name, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
                    layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
                }
                return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(row) {}.also { h ->
                    @Suppress("ClickableViewAccessibility")
                    handle.setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) drag.startDrag(h); false }
                }
            }
            override fun onBindViewHolder(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, pos: Int) {
                ((h.itemView as android.view.ViewGroup).getChildAt(1) as android.widget.TextView).text = devices[pos].second
            }
        }
        rv.adapter = adapter
        drag = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0) {
            override fun onMove(r: androidx.recyclerview.widget.RecyclerView, a: androidx.recyclerview.widget.RecyclerView.ViewHolder, t: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                val from = a.bindingAdapterPosition; val to = t.bindingAdapterPosition
                devices.add(to, devices.removeAt(from)); adapter.notifyItemMoved(from, to)
                GlobalPlayer.saveOrder(this@GlobalPlayerOrder, devices.map { it.first })
                return true
            }
            override fun onSwiped(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, d: Int) = Unit
        }).also { it.attachToRecyclerView(rv) }
        setContentView(android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(BG); setPadding(dp(24), dp(20), dp(24), dp(20))
            addView(android.widget.TextView(this@GlobalPlayerOrder).apply {
                setTextColor(android.graphics.Color.WHITE); textSize = 24f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                text = if (es) "Ordenar dispositivos" else "Reorder devices"
            })
            addView(status)
            addView(rv, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
        })
        Thread {
            val all = runCatching { GlobalPlayer.ordered(this, GlobalPlayer.all(this)) }.getOrNull()
            runOnUiThread {
                if (all == null) { status.text = if (es) "Joint Remote no disponible" else "Joint Remote not available"; return@runOnUiThread }
                devices.clear(); devices.addAll(all); adapter.notifyDataSetChanged()
                status.text = if (es) "Arrastra desde ≡ para cambiar el orden" else "Drag by ≡ to change the order"
            }
        }.start()
    }

    // the widget shows the new order as soon as you leave
    override fun onPause() { super.onPause(); Thread { runCatching { GlobalPlayer.refresh(this) } }.start() }
}
