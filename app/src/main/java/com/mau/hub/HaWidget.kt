package com.mau.hub

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * One MauHome button: its name, icon, what it controls and how. entities: one, or a strip's outlets (any on = on).
 * PRESS: an input_button; with [open], the tap waits until [done] (a sensor HA updates when the job ends) changes, then
 * opens that page. FLUX: rest_command.flux_tile for Flux tile [flux] (the BOX's buttons), lit from sensor.flux_tiles.
 */
internal data class HaTile(val name: String, val icon: Int, val kind: Kind, val entities: List<String>, val guard: String? = null,
                           val open: String? = null, val done: String? = null, val flux: Int = -1) {
    enum class Kind { SWITCH, LIGHT, TEMP, IR, TV, SPEAKER, CAMERA, RUN, PRESS, FLUX }
}

/**
 * MauHome: a Google Home style widget, wired to Home Assistant. See-through tiles with a
 * coloured outline (blue on, amber lights, green temperature, violet remote, grey off). Talks to HA's REST API with the
 * long-lived token entered on the Connect page; states refresh when the launcher comes back, after a tap, every 30
 * minutes, and when you tap the title. Android 12+ (both the tablet and the phone are).
 */
class HaWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = refresh(c, done = goAsync())
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) = refresh(c, done = goAsync())
    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.action == REFRESH) refresh(c, done = goAsync())
    }

    internal class Look(val on: Boolean, val colour: Int, val status: String)

    companion object {
        private const val REFRESH = "com.mau.hub.HA_REFRESH"
        private const val BLUE = 0xFF29B6F6.toInt(); private const val AMBER = 0xFFFFC107.toInt()
        private const val GREEN = 0xFF66BB6A.toInt(); private const val VIOLET = 0xFFAB47BC.toInt(); private const val GREY = 0xFF8A8A8A.toInt()

        private fun s(name: String, icon: Int, vararg e: String, guard: String? = null) = HaTile(name, icon, HaTile.Kind.SWITCH, e.toList(), guard)
        private fun l(name: String, e: String) = HaTile(name, R.drawable.ic_ha_bulb, HaTile.Kind.LIGHT, listOf(e))
        private fun cam(name: String, e: String) = HaTile(name, R.drawable.ic_ha_camera, HaTile.Kind.CAMERA, listOf(e))

        /**
         * Example tiles, one of each kind, for a build without its own list. Your real tiles go in assets/ha_tiles.json
         * (kept out of git; same format as app/ha_tiles.example.json), or are made in the tile editor.
         */
        internal val TILES = listOf(
            s("Power Strip", R.drawable.ic_ha_plug, "switch.power_strip", guard = "This strip also powers the home server. Turn the whole strip off?"),
            s("Desk Plug", R.drawable.ic_ha_plug, "switch.desk_plug"),
            s("TV Plug", R.drawable.ic_ha_tv, "switch.tv_plug"),
            HaTile("Audio", R.drawable.ic_ha_music, HaTile.Kind.IR, listOf("button.audio_power")),
            HaTile("Thermostat", R.drawable.ic_ha_thermo, HaTile.Kind.TEMP, listOf("sensor.thermostat_temperature")),
            HaTile("Living Room Lights", R.drawable.ic_ha_bulb, HaTile.Kind.LIGHT, listOf("light.living_room")),
            l("Reading Lamp", "light.reading_lamp"),
            HaTile("Living Room TV", R.drawable.ic_ha_tv, HaTile.Kind.TV, listOf("media_player.living_room_tv")),
            HaTile("Kitchen Speaker", R.drawable.ic_ha_speaker, HaTile.Kind.SPEAKER, listOf("media_player.kitchen_speaker")),
            s("Night Mode", R.drawable.ic_ha_night, "switch.night_mode"),
            HaTile("Movie Scene", R.drawable.ic_ha_movie, HaTile.Kind.RUN, listOf("scene.movie")),
            cam("Front Door", "camera.front_door"),
        )

        /** The icons a tile can have, by the name tiles are saved with (a drawable's number changes between builds). */
        internal val ICONS = linkedMapOf("plug" to R.drawable.ic_ha_plug, "bulb" to R.drawable.ic_ha_bulb, "tv" to R.drawable.ic_ha_tv,
            "monitor" to R.drawable.ic_ha_monitor, "server" to R.drawable.ic_ha_server, "charger" to R.drawable.ic_ha_charger,
            "music" to R.drawable.ic_ha_music, "speaker" to R.drawable.ic_ha_speaker, "thermo" to R.drawable.ic_ha_thermo,
            "camera" to R.drawable.ic_ha_camera, "night" to R.drawable.ic_ha_night, "movie" to R.drawable.ic_ha_movie, "away" to R.drawable.ic_ha_away)
        private const val SAVED = "ha_tiles"

        /** Your tiles as edited in [HaTiles]; until you change them, [defaults]. */
        internal fun tiles(c: Context): List<HaTile> = c.getSharedPreferences("hub", Context.MODE_PRIVATE).getString(SAVED, null)
            ?.let { runCatching { fromJson(it) }.getOrNull() } ?: defaults(c)
        /** This build's own tiles (assets/ha_tiles.json, not in git), else the examples in [TILES]. */
        internal fun defaults(c: Context): List<HaTile> =
            runCatching { fromJson(c.assets.open("ha_tiles.json").bufferedReader().use { it.readText() }) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: TILES
        internal fun save(c: Context, list: List<HaTile>?) {
            c.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().apply { if (list == null) remove(SAVED) else putString(SAVED, toJson(list)) }.apply()
            refresh(c)
        }
        internal fun toJson(list: List<HaTile>): String = JSONArray(list.map { t ->
            JSONObject().put("name", t.name).put("icon", ICONS.entries.firstOrNull { it.value == t.icon }?.key ?: "plug")
                .put("kind", t.kind.name).put("entities", JSONArray(t.entities)).apply {
                    t.guard?.let { put("guard", it) }; t.open?.let { put("open", it) }; t.done?.let { put("done", it) }; if (t.flux >= 0) put("flux", t.flux)
                }
        }).toString()
        internal fun fromJson(s: String): List<HaTile> = JSONArray(s).let { a ->
            (0 until a.length()).map(a::getJSONObject).map { o ->
                val e = o.optJSONArray("entities") ?: JSONArray()
                HaTile(o.optString("name"), ICONS[o.optString("icon")] ?: R.drawable.ic_ha_plug,
                    runCatching { HaTile.Kind.valueOf(o.optString("kind")) }.getOrDefault(HaTile.Kind.SWITCH),
                    (0 until e.length()).map(e::getString), o.optString("guard").ifEmpty { null },
                    o.optString("open").ifEmpty { null }, o.optString("done").ifEmpty { null }, o.optInt("flux", -1))
            }
        }

        /** What a tile for this entity does, and its icon, going by its domain (switch.x, light.x...). */
        internal fun guess(entity: String, attrs: JSONObject? = null): Pair<HaTile.Kind, Int> = when (entity.substringBefore('.')) {
            "light" -> HaTile.Kind.LIGHT to R.drawable.ic_ha_bulb
            "sensor" -> HaTile.Kind.TEMP to R.drawable.ic_ha_thermo
            "button" -> HaTile.Kind.IR to R.drawable.ic_ha_music
            "media_player" -> if (attrs?.optString("device_class") == "tv" || "tv" in entity) HaTile.Kind.TV to R.drawable.ic_ha_tv
                else HaTile.Kind.SPEAKER to R.drawable.ic_ha_speaker
            "camera" -> HaTile.Kind.CAMERA to R.drawable.ic_ha_camera
            "scene", "script" -> HaTile.Kind.RUN to R.drawable.ic_ha_movie
            else -> HaTile.Kind.SWITCH to R.drawable.ic_ha_plug // switch, input_boolean, fan...: on and off
        }

        @Volatile private var states: Map<String, JSONObject> = emptyMap()
        @Volatile private var shots: Map<String, android.graphics.Bitmap> = emptyMap() // camera tiles: their latest still, small
        @Volatile private var problem: String? = null

        /** What a tile shows for these HA states. */
        internal fun look(t: HaTile, st: Map<String, JSONObject>): Look {
            if (t.entities.isEmpty()) return Look(false, GREY, "Sin asignar")
            val all = t.entities.mapNotNull { st[it] }
            val state = all.firstOrNull()?.optString("state")
            if (all.isEmpty() || all.all { it.optString("state") == "unavailable" }) return Look(false, GREY, if (st.isEmpty()) "—" else "No disponible")
            return when (t.kind) {
                HaTile.Kind.SWITCH -> all.any { it.optString("state") == "on" }.let { Look(it, if (it) BLUE else GREY, if (it) "Encendido" else "Apagado") }
                HaTile.Kind.LIGHT -> {
                    val members = all[0].optJSONObject("attributes")?.optJSONArray("entity_id")
                    val n = (0 until (members?.length() ?: 0)).count { st[members!!.getString(it)]?.optString("state") == "on" }
                    val group = members != null
                    if (state == "on") Look(true, AMBER, if (n > 0) "$n encendida${if (n > 1) "s" else ""}" else if (group) "Encendidas" else "Encendida")
                    else Look(false, GREY, if (group) "Apagadas" else "Apagada")
                }
                HaTile.Kind.TEMP -> {
                    val v = state?.toDoubleOrNull() ?: return Look(true, GREEN, "—")
                    val f = all[0].optJSONObject("attributes")?.optString("unit_of_measurement") == "°F"
                    Look(true, GREEN, String.format(Locale.ROOT, "%.1f °C", if (f) (v - 32) * 5 / 9 else v))
                }
                HaTile.Kind.IR -> Look(true, VIOLET, "Mando IR")
                HaTile.Kind.RUN -> Look(true, VIOLET, "Activar")
                HaTile.Kind.PRESS -> Look(true, VIOLET, ActionsWidget.pressed(state.orEmpty()) ?: "Sin pulsar")
                // one character per Flux tile, numbered from 0 like the BOX's grid: 1 on, 0 ready, x nothing to act on
                HaTile.Kind.FLUX -> when (state?.getOrNull(t.flux)) {
                    '1' -> Look(true, BLUE, "Encendido")
                    '0' -> Look(false, GREY, "Apagado")
                    else -> Look(false, GREY, "Sin conexión")
                }
                HaTile.Kind.TV -> (state !in setOf("off", "standby", "unknown")).let { Look(it, if (it) BLUE else GREY, if (it) "Encendido" else "Apagado") }
                // when the still was taken; or that HA gave none (camera off, or a stream HA can't take a still from)
                HaTile.Kind.CAMERA -> if (shots[t.entities[0]] == null) Look(false, GREY, "Sin imagen")
                    else Look(true, BLUE, java.text.SimpleDateFormat("HH:mm", Locale.ROOT).format(java.util.Date()))
                HaTile.Kind.SPEAKER -> when (state) {
                    "playing" -> Look(true, BLUE, "Reproduciendo")
                    "paused" -> Look(true, BLUE, "En pausa")
                    else -> Look(false, GREY, if (state == "off") "Apagado" else "Inactivo")
                }
            }
        }

        /** Reads every state from HA, then redraws every MauHome widget. delayMs: wait first (a device's cloud lags a tap). */
        fun refresh(c: Context, delayMs: Long = 0, done: android.content.BroadcastReceiver.PendingResult? = null) {
            val app = c.applicationContext
            val m = AppWidgetManager.getInstance(app)
            val ids = m.getAppWidgetIds(ComponentName(app, HaWidget::class.java))
            if (ids.isEmpty()) { done?.finish(); return }
            // the broadcast is let go at once: APPWIDGET_UPDATE is a foreground broadcast (10 s), and HA plus the camera
            // stills can take longer while the launcher starts, which showed "not responding" (tablet and F5, 29/11).
            // The launcher is Home, so its process stays alive for the redraw anyway.
            done?.finish()
            Thread {
                try {
                    if (delayMs > 0) Thread.sleep(delayMs)
                    runCatching {
                        val arr = JSONArray(Sources.get("${base(app)}/api/states", auth(app)))
                        (0 until arr.length()).map(arr::getJSONObject).associateBy { it.getString("entity_id") }
                    }.onSuccess { states = it; problem = null }.onFailure { problem = msg(app, it) }
                    // cameras: a small still each (a widget's pictures all travel in one bundle, which has a size limit)
                    if (problem == null) shots = tiles(app).filter { it.kind == HaTile.Kind.CAMERA }.mapNotNull { t ->
                        snapshot(app, t.entities[0], 240)?.let { t.entities[0] to it }
                    }.toMap()
                    ids.forEach { m.updateAppWidget(it, views(app, m.getAppWidgetOptions(it))) }
                } catch (_: Exception) {}
            }.start()
        }

        /** What a tap does; then the widget refreshes twice, as cloud devices report back a moment later. */
        internal fun tap(c: Context, t: HaTile) {
            val app = c.applicationContext
            val on = look(t, states).on
            val service = when (t.kind) {
                // homeassistant/turn_*: works for switches, input booleans, fans... (a strip: any on turns them all off)
                HaTile.Kind.SWITCH -> if (on) "homeassistant/turn_off" else "homeassistant/turn_on"
                HaTile.Kind.RUN -> "homeassistant/turn_on" // a scene or script
                HaTile.Kind.LIGHT -> "light/toggle"
                HaTile.Kind.TEMP -> null
                HaTile.Kind.IR -> "button/press"
                HaTile.Kind.TV -> "media_player/toggle"
                HaTile.Kind.SPEAKER -> "media_player/media_play_pause"
                HaTile.Kind.CAMERA -> null // HaTap shows it big instead
                HaTile.Kind.PRESS -> "input_button/press"
                HaTile.Kind.FLUX -> "rest_command/flux_tile"
            }
            if (service == null || t.entities.isEmpty()) return refresh(app)
            val body = if (t.kind == HaTile.Kind.FLUX) JSONObject().put("tile", t.flux) else JSONObject().put("entity_id", JSONArray(t.entities))
            Thread {
                runCatching { Sources.post("${base(app)}/api/services/$service", body.toString(), auth(app)) }
                    .onFailure { problem = msg(app, it) }
                refresh(app, 1500); refresh(app, 6000)
            }.start()
        }

        /** Whether this tap needs a yes first: turning off a plug that powers a server. */
        internal fun guardFor(t: HaTile) = t.guard?.takeIf { look(t, states).on }

        /** A camera's still from HA, scaled down to about [width] px wide; null if it can't be had. Off the UI thread. */
        internal fun snapshot(c: Context, entity: String, width: Int): android.graphics.Bitmap? = runCatching {
            val conn = java.net.URL("${base(c)}/api/camera_proxy/$entity").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 6000; conn.readTimeout = 12000
            (auth(c) + Hub.cfAccess(conn.url.toString())).forEach(conn::setRequestProperty)
            val bytes = try { if (conn.responseCode >= 400) null else conn.inputStream.readBytes() } finally { conn.disconnect() } ?: return null
            val size = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply {
                inSampleSize = Integer.highestOneBit(maxOf(1, size.outWidth / width)); inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            })
        }.getOrNull()

        private fun token(c: Context) = c.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("ha_token", null)?.takeIf { it.isNotBlank() }
        internal fun auth(c: Context) = mapOf("Authorization" to "Bearer ${token(c) ?: error("no token")}")
        internal fun base(c: Context) = (Hub.haUrl().also { Hub.app = c.applicationContext } ?: error("no address")).trimEnd('/')
        private fun msg(c: Context, e: Throwable) = when {
            token(c) == null -> "Add your Home Assistant token on the Connect page"
            e is Sources.FetchError && e.code == 401 -> "Home Assistant refused the token"
            else -> "Can't reach Home Assistant"
        }

        private fun views(c: Context, opts: Bundle): RemoteViews = RemoteViews(c.packageName, R.layout.ha_widget).apply {
            setOnClickPendingIntent(R.id.ha_title, PendingIntent.getBroadcast(c, 0,
                Intent(c, HaWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            setOnClickPendingIntent(R.id.ha_edit, PendingIntent.getActivity(c, 1,
                Intent(c, HaTiles::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            setTextViewText(R.id.ha_msg, problem.orEmpty())
            setViewVisibility(R.id.ha_msg, if (problem == null) View.GONE else View.VISIBLE)
            if (Build.VERSION.SDK_INT < 31) return@apply
            // columns follow the widget's width: resize it for more or fewer per row
            setInt(R.id.ha_grid, "setNumColumns", (opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 360) / 90).coerceIn(2, 8))
            setPendingIntentTemplate(R.id.ha_grid, PendingIntent.getActivity(c, 0, Intent(c, HaTap::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
            val st = states
            setRemoteAdapter(R.id.ha_grid, RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1).apply {
                tiles(c).forEachIndexed { i, t -> addItem(i.toLong(), tile(c, t, look(t, st), i)) }
            }.build())
        }

        private fun tile(c: Context, t: HaTile, l: Look, i: Int) = RemoteViews(c.packageName, R.layout.ha_tile).apply {
            setInt(R.id.ha_tile, "setBackgroundResource", when (l.colour) {
                BLUE -> R.drawable.ha_tile_blue; AMBER -> R.drawable.ha_tile_amber; GREEN -> R.drawable.ha_tile_green
                VIOLET -> R.drawable.ha_tile_violet; else -> R.drawable.ha_tile_off
            })
            val shot = if (t.kind == HaTile.Kind.CAMERA) t.entities.firstOrNull()?.let { shots[it] } else null
            if (shot != null) setImageViewBitmap(R.id.ha_shot, shot)
            setViewVisibility(R.id.ha_shot, if (shot != null) View.VISIBLE else View.GONE)
            setInt(R.id.ha_badge, "setColorFilter", l.colour)
            setImageViewResource(R.id.ha_icon, t.icon)
            setInt(R.id.ha_icon, "setColorFilter", l.colour)
            setViewVisibility(R.id.ha_lock, if (t.guard != null) View.VISIBLE else View.GONE)
            setTextViewText(R.id.ha_name, t.name)
            setTextColor(R.id.ha_name, if (l.colour == GREY) GREY else 0xFFF2F2F2.toInt())
            setTextViewText(R.id.ha_status, l.status)
            setTextColor(R.id.ha_status, l.colour)
            setOnClickFillInIntent(R.id.ha_tile, Intent().putExtra("tile", i))
        }
    }
}

/** A tap on a MauHome tile: runs it, after a yes for the server plugs. No screen of its own otherwise. */
class HaTap : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = HaWidget.tiles(this).getOrNull(intent.getIntExtra("tile", -1)) ?: return finish()
        if (t.kind == HaTile.Kind.CAMERA) return camera(t)
        if (t.kind == HaTile.Kind.PRESS && t.open != null) return runThenOpen(t)
        val guard = HaWidget.guardFor(t) ?: run { HaWidget.tap(this, t); return finish() }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Turn off ${t.name}?").setMessage(guard)
            .setPositiveButton("Turn off") { _, _ -> HaWidget.tap(this, t) }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { finish() }
            .show()
    }

    /**
     * Run, then open: presses the button, waits until [HaTile.done] is updated by HA (the job finished), then opens the
     * page. A small dialog shows meanwhile; Cancel stops waiting (the job keeps running). After 6 minutes it opens anyway.
     */
    private fun runThenOpen(t: HaTile) {
        var waiting = true
        val d = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(t.name)
            .setMessage("Running… the page opens when it's done.").setNegativeButton("Cancel", null)
            .setOnDismissListener { waiting = false; finish() }.show()
        Thread {
            fun stamp() = t.done?.let { e -> runCatching { JSONObject(Sources.get("${HaWidget.base(this)}/api/states/$e", HaWidget.auth(this))).optString("last_updated") }.getOrNull() }
            val before = stamp()
            val ok = runCatching { Sources.post("${HaWidget.base(this)}/api/services/input_button/press", JSONObject().put("entity_id", JSONArray(t.entities)).toString(), HaWidget.auth(this)) }.isSuccess
            var finished = t.done == null // no done sensor: open right after the press
            val end = System.currentTimeMillis() + 6 * 60_000
            while (ok && waiting && !finished && System.currentTimeMillis() < end) { Thread.sleep(3000); stamp()?.let { if (it != before) finished = true } }
            HaWidget.refresh(this)
            runOnUiThread {
                if (!waiting) return@runOnUiThread
                when {
                    !ok -> android.widget.Toast.makeText(this, "Couldn't reach Home Assistant", android.widget.Toast.LENGTH_LONG).show()
                    else -> {
                        if (!finished) android.widget.Toast.makeText(this, "Still running: opening the last version", android.widget.Toast.LENGTH_LONG).show()
                        runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(t.open))) }
                    }
                }
                d.dismiss()
            }
        }.start()
    }

    /** A camera tile: the camera big, a new still every 2 seconds while it's open; tap or Back closes it. */
    private fun camera(t: HaTile) {
        val img = android.widget.ImageView(this).apply { adjustViewBounds = true; setBackgroundColor(android.graphics.Color.BLACK) }
        var open = true
        val d = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(t.name).setView(img)
            .setOnDismissListener { open = false; finish() }.show()
        img.setOnClickListener { d.dismiss() }
        Thread {
            while (open) {
                HaWidget.snapshot(this, t.entities[0], resources.displayMetrics.widthPixels)?.let { b -> runOnUiThread { if (open) img.setImageBitmap(b) } }
                Thread.sleep(2000)
            }
        }.start()
    }
}
