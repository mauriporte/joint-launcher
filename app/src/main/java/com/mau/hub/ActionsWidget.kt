package com.mau.hub

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * One MauHome Acciones button. PRESS: an input_button (status = when it was last pressed); AUTO: an automation run
 * with skip_condition (status = the friendly name after "→"; a ×2 is a tile of its own); FLUX: rest_command.flux_tile
 * for tile [flux], on/off from that tile's character in [entity] (sensor.flux_tiles). [open]: a page for the browser.
 */
internal data class ActionTile(val name: String, val icon: Int, val kind: Kind, val entity: String?,
                               val open: String? = null, val flux: Int = 0) {
    enum class Kind { PRESS, AUTO, FLUX }
}

/**
 * MauHome Acciones: MauHome's see-through tiles for things to run rather than switch (the scans, the house pages, the
 * Botones, Flux), plus the Luna lamp's mode at the bottom. Same HA token and address as [HaWidget]. The tiles come from
 * assets/actions_tiles.json (not in git; format in app/actions_tiles.example.json).
 */
class ActionsWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = refresh(c, done = goAsync())
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) = refresh(c, done = goAsync())
    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.action == REFRESH) refresh(c, done = goAsync())
    }

    internal class Setup(val tiles: List<ActionTile>, val mode: String?)

    companion object {
        private const val REFRESH = "com.mau.hub.ACTIONS_REFRESH"
        private const val BLUE = 0xFF29B6F6.toInt(); private const val VIOLET = 0xFFAB47BC.toInt(); private const val GREY = 0xFF8A8A8A.toInt()

        internal fun es(c: Context) = c.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("lang", "auto")
            .let { it == "es" || (it != "en" && Locale.getDefault().language == "es") }
        private fun t(c: Context, en: String, sp: String) = if (es(c)) sp else en

        internal fun setup(c: Context): Setup = runCatching { parse(c.assets.open("actions_tiles.json").bufferedReader().use { it.readText() }) }
            .getOrDefault(Setup(emptyList(), null))
        internal fun parse(s: String): Setup {
            val o = JSONObject(s); val a = o.optJSONArray("tiles") ?: JSONArray()
            return Setup((0 until a.length()).map(a::getJSONObject).map { j ->
                val kind = runCatching { ActionTile.Kind.valueOf(j.optString("kind")) }.getOrDefault(ActionTile.Kind.PRESS)
                ActionTile(j.optString("name"), HaWidget.ICONS[j.optString("icon")] ?: R.drawable.ic_ha_movie, kind,
                    j.optString("entity").ifEmpty { null }, j.optString("open").ifEmpty { null }, j.optInt("tile"))
            }, o.optString("mode").ifEmpty { null })
        }

        @Volatile private var states: Map<String, JSONObject> = emptyMap()
        @Volatile private var problem: String? = null

        /** On/colour and the status line for a tile. */
        internal fun look(c: Context, t: ActionTile, st: Map<String, JSONObject>): HaWidget.Look {
            val o = t.entity?.let { st[it] } ?: return HaWidget.Look(false, GREY, if (t.entity != null && st.isEmpty()) "—" else t(c, "Not assigned", "Sin asignar"))
            val state = o.optString("state")
            if (state == "unavailable") return HaWidget.Look(false, GREY, t(c, "Unavailable", "No disponible"))
            return when (t.kind) {
                ActionTile.Kind.PRESS -> HaWidget.Look(true, VIOLET, when(state) { "unknown", "" -> t(c, "Never pressed", "Sin pulsar"); else -> pressed(state) ?: state })
                ActionTile.Kind.AUTO -> HaWidget.Look(true, VIOLET, o.optJSONObject("attributes")?.optString("friendly_name").orEmpty()
                    .substringAfter("→", "").trim().ifEmpty { t(c, "Run", "Activar") })
                // the sensor holds one character per Flux tile, counted from 0 like the BOX's grid (tile 7 = 8th): 1 on, 0 off, x unreachable
                ActionTile.Kind.FLUX -> when (state.getOrNull(t.flux)) {
                    '1' -> HaWidget.Look(true, BLUE, t(c, "On", "Encendido"))
                    '0' -> HaWidget.Look(false, GREY, t(c, "Off", "Apagado"))
                    else -> HaWidget.Look(false, GREY, t(c, "Unreachable", "Sin conexión"))
                }
            }
        }

        /** An input_button's state (when it was last pressed, ISO with offset) as local "dd/MM HH:mm". */
        internal fun pressed(iso: String): String? = runCatching {
            val d = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).parse(iso.replace(Regex("\\.\\d+"), ""))!!
            SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(d)
        }.getOrNull()

        fun refresh(c: Context, delayMs: Long = 0, done: android.content.BroadcastReceiver.PendingResult? = null) {
            val app = c.applicationContext
            val m = AppWidgetManager.getInstance(app)
            val ids = m.getAppWidgetIds(ComponentName(app, ActionsWidget::class.java))
            done?.finish() // as in MauHome: HA can take longer than a broadcast may
            if (ids.isEmpty()) return
            Thread {
                try {
                    if (delayMs > 0) Thread.sleep(delayMs)
                    runCatching {
                        val arr = JSONArray(Sources.get("${HaWidget.base(app)}/api/states", HaWidget.auth(app)))
                        (0 until arr.length()).map(arr::getJSONObject).associateBy { it.getString("entity_id") }
                    }.onSuccess { states = it; problem = null }.onFailure { problem = msg(app, it) }
                    ids.forEach { m.updateAppWidget(it, views(app, m.getAppWidgetOptions(it))) }
                } catch (_: Exception) {}
            }.start()
        }

        private fun msg(c: Context, e: Throwable) = when {
            c.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("ha_token", null).isNullOrBlank() ->
                t(c, "Add your Home Assistant token on the Connect page", "Añade tu token de Home Assistant en la página Conectar")
            e is Sources.FetchError && e.code == 401 -> t(c, "Home Assistant refused the token", "Home Assistant rechazó el token")
            else -> t(c, "Can't reach Home Assistant", "No se puede conectar con Home Assistant")
        }

        /** Runs a tile, then reads the states again. */
        internal fun run(c: Context, t: ActionTile) {
            val app = c.applicationContext
            val entity = t.entity ?: return
            if (t.entity?.let { states[it] } == null) return refresh(app) // nothing assigned yet (or HA not read yet)
            val (service, body) = when (t.kind) {
                ActionTile.Kind.PRESS -> "input_button/press" to JSONObject().put("entity_id", entity)
                ActionTile.Kind.AUTO -> "automation/trigger" to JSONObject().put("entity_id", entity).put("skip_condition", true)
                ActionTile.Kind.FLUX -> "rest_command/flux_tile" to JSONObject().put("tile", t.flux)
            }
            Thread {
                runCatching { Sources.post("${HaWidget.base(app)}/api/services/$service", body.toString(), HaWidget.auth(app)) }
                    .onFailure { problem = msg(app, it) }
                refresh(app, 1500); refresh(app, 6000)
            }.start()
        }

        internal fun mode(c: Context): Pair<String?, List<String>> {
            val o = setup(c).mode?.let { states[it] } ?: return null to emptyList()
            val opts = o.optJSONObject("attributes")?.optJSONArray("options")
            return o.optString("state") to (0 until (opts?.length() ?: 0)).map { opts!!.getString(it) }
        }

        internal fun setMode(c: Context, option: String) {
            val app = c.applicationContext
            val entity = setup(app).mode ?: return
            Thread {
                runCatching { Sources.post("${HaWidget.base(app)}/api/services/select/select_option",
                    JSONObject().put("entity_id", entity).put("option", option).toString(), HaWidget.auth(app)) }.onFailure { problem = msg(app, it) }
                refresh(app, 1000)
            }.start()
        }

        private fun tap(c: Context, code: Int, extras: Intent.() -> Unit) = PendingIntent.getActivity(c, code,
            Intent(c, ActionsTap::class.java).apply(extras), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun views(c: Context, opts: Bundle): RemoteViews = RemoteViews(c.packageName, R.layout.acc_widget).apply {
            setTextViewText(R.id.acc_title, t(c, "MauHome Actions", "MauHome Acciones"))
            setOnClickPendingIntent(R.id.acc_title, PendingIntent.getBroadcast(c, 0,
                Intent(c, ActionsWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            setTextViewText(R.id.acc_msg, problem.orEmpty())
            setViewVisibility(R.id.acc_msg, if (problem == null) View.GONE else View.VISIBLE)
            val s = setup(c)
            val (current, _) = mode(c)
            setViewVisibility(R.id.acc_mode, if (s.mode == null) View.GONE else View.VISIBLE)
            setTextViewText(R.id.acc_mode, t(c, "Mode", "Modo") + ":  " + (current ?: "—") + "  ▾")
            setOnClickPendingIntent(R.id.acc_mode, tap(c, 1) { putExtra("mode", true) })
            if (android.os.Build.VERSION.SDK_INT < 31) return@apply
            // three per row, in the file's order (the owner, 01/12)
            setPendingIntentTemplate(R.id.acc_grid, PendingIntent.getActivity(c, 0, Intent(c, ActionsTap::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
            val st = states
            setRemoteAdapter(R.id.acc_grid, RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1).apply {
                s.tiles.forEachIndexed { i, t -> addItem(i.toLong(), tile(c, t, look(c, t, st), i)) }
            }.build())
        }

        private fun tile(c: Context, t: ActionTile, l: HaWidget.Look, i: Int) = RemoteViews(c.packageName, R.layout.acc_tile).apply {
            setInt(R.id.ha_tile, "setBackgroundResource", when (l.colour) { BLUE -> R.drawable.ha_tile_blue; VIOLET -> R.drawable.ha_tile_violet; else -> R.drawable.ha_tile_off })
            setInt(R.id.ha_badge, "setColorFilter", l.colour)
            setImageViewResource(R.id.ha_icon, t.icon)
            setInt(R.id.ha_icon, "setColorFilter", l.colour)
            setTextViewText(R.id.ha_name, t.name)
            setTextColor(R.id.ha_name, if (l.colour == GREY) GREY else 0xFFF2F2F2.toInt())
            setTextViewText(R.id.ha_status, l.status)
            setTextColor(R.id.ha_status, l.colour)
            setOnClickFillInIntent(R.id.ha_tile, Intent().putExtra("tile", i))
            // the small pill at the top right: Open, for a tile with a page
            val extra = t.open?.let { t(c, "Open", "Abrir") }
            setViewVisibility(R.id.acc_extra, if (extra == null) View.GONE else View.VISIBLE)
            setTextViewText(R.id.acc_extra, extra.orEmpty())
            setOnClickFillInIntent(R.id.acc_extra, Intent().putExtra("tile", i).putExtra("extra", true))
        }
    }
}

/** A tap on a MauHome Acciones tile, its Open pill, or the Mode row. No screen of its own except the mode list. */
class ActionsTap : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (intent.getBooleanExtra("mode", false)) return modes()
        val t = ActionsWidget.setup(this).tiles.getOrNull(intent.getIntExtra("tile", -1)) ?: return finish()
        if (intent.getBooleanExtra("extra", false) && t.open != null) {
            // the browser, where Nextcloud's sign-in lives (no password in the app; its page scripts are blocked there)
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(t.open)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else ActionsWidget.run(this, t)
        finish()
    }

    private fun modes() {
        val (current, options) = ActionsWidget.mode(this)
        if (options.isEmpty()) { ActionsWidget.refresh(this); return finish() }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (ActionsWidget.es(this)) "Modo" else "Mode")
            .setSingleChoiceItems(options.toTypedArray(), options.indexOf(current)) { d, i -> ActionsWidget.setMode(this, options[i]); d.dismiss() }
            .setOnDismissListener { finish() }
            .show()
    }
}
