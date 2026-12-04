package com.mau.hub

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Calendar

/**
 * Luna push-to-talk (Mau's plan, 03/12: SecondMemory "Luna PTT plan (final)", sections 2–3). The tablet asks through a
 * Luna pipeline that speaks (by language, assets/assistants.json "ptt"), carrying this device's HA device_id so the router
 * knows who asked. HA's reply (extra_data.ptt) says what happens: the answer plays here (handed to Joint Remote), plays
 * elsewhere, is a greeting (play the stored clip, listen again), or is refused (the learning window).
 */
internal object Ptt {
    /** What one question got back: HA's ptt fields, the answer's audio (absolute), the conversation, or no speech at all. */
    class Answer(val ptt: JSONObject?, val url: String?, val conversation: String?, val noSpeech: Boolean)

    /** 02:45–03:30: Luna and Jarvis are learning; nothing is sent, so Whisper never runs (the house rule). */
    fun learning(now: Calendar = Calendar.getInstance()): Boolean =
        (now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)).let { it >= 2 * 60 + 45 && it < 3 * 60 + 30 }

    private fun conf(c: Context) = Jarvis.config(c).optJSONObject("ptt") ?: JSONObject()

    /** This device's HA device_id: one build serves both phones, so "device_ids" maps a model or maker to its own id. */
    internal fun deviceId(ptt: JSONObject, model: String = android.os.Build.MODEL, maker: String = android.os.Build.MANUFACTURER): String =
        ptt.optJSONObject("device_ids")?.let { ids -> ids.optString(model).ifEmpty { ids.optString(maker.lowercase()) } }
            ?.takeIf { it.isNotEmpty() } ?: ptt.optString("device_id")

    /**
     * One question through HA's assist pipeline, speech to speech: the microphone's 16 kHz PCM goes up as it's recorded
     * ([audio] gives chunks, null at the end). [opened] gets the socket, so a cancel can close it. Off the UI thread.
     */
    fun ask(c: Context, es: Boolean, conversation: String?, opened: (MiniSocket) -> Unit, audio: () -> ByteArray?, heard: (String) -> Unit): Answer {
        val base = HaWidget.base(c)
        val token = HaWidget.auth(c).getValue("Authorization").removePrefix("Bearer ")
        MiniSocket(base.replaceFirst("http", "ws") + "/api/websocket").use { ws ->
            opened(ws)
            require(JSONObject(ws.readText()).optString("type") == "auth_required") { "Home Assistant didn't ask to sign in" }
            ws.sendText(JSONObject().put("type", "auth").put("access_token", token).toString())
            require(JSONObject(ws.readText()).optString("type") == "auth_ok") { "Home Assistant refused the token" }
            val run = JSONObject().put("id", 1).put("type", "assist_pipeline/run").put("start_stage", "stt").put("end_stage", "tts")
                .put("input", JSONObject().put("sample_rate", 16000))
            conf(c).optString(if (es) "pipeline_es" else "pipeline_en").takeIf { it.isNotEmpty() }?.let { run.put("pipeline", it) }
            deviceId(conf(c)).takeIf { it.isNotEmpty() }?.let { run.put("device_id", it) } // what makes it PTT for the router
            conversation?.let { run.put("conversation_id", it) }
            ws.sendText(run.toString())
            var handler = -1
            while (handler < 0) {
                val m = JSONObject(ws.readText())
                if (m.optString("type") == "result" && !m.optBoolean("success", true)) error(m.optJSONObject("error")?.optString("message") ?: "Luna's voice pipeline failed")
                m.optJSONObject("event")?.takeIf { it.optString("type") == "run-start" }?.let {
                    handler = it.getJSONObject("data").getJSONObject("runner_data").getInt("stt_binary_handler_id")
                }
            }
            while (true) { val chunk = audio() ?: break; ws.sendBinary(byteArrayOf(handler.toByte()) + chunk) }
            ws.sendBinary(byteArrayOf(handler.toByte())) // the end of the audio
            var ptt: JSONObject? = null; var url: String? = null; var conv: String? = conversation; var intent = false
            while (true) {
                val e = JSONObject(ws.readText()).optJSONObject("event") ?: continue
                val d = e.optJSONObject("data")
                when (e.optString("type")) {
                    "stt-end" -> d?.optJSONObject("stt_output")?.optString("text")?.takeIf { it.isNotBlank() }?.let(heard)
                    "intent-end" -> d?.optJSONObject("intent_output")?.let { o ->
                        intent = true
                        conv = o.optString("conversation_id").ifEmpty { conv }
                        ptt = o.optJSONObject("response")?.optJSONObject("speech")?.optJSONObject("plain")?.optJSONObject("extra_data")?.optJSONObject("ptt")
                    }
                    "tts-end" -> url = d?.optJSONObject("tts_output")?.optString("url")?.takeIf { it.isNotEmpty() }?.let { if (it.startsWith("http")) it else base + it }
                    // empty audio is "hey Luna" (HA Admin); after the answer, a speech error (nothing to say) is not a failure
                    "error" -> if (d?.optString("code") == "stt-no-text-recognized") return Answer(null, null, conv, true)
                        else if (!intent) error(d?.optString("message") ?: "Luna's voice pipeline failed")
                    "run-end" -> return Answer(ptt, url, conv, false)
                }
            }
        }
    }

    /** Joint Remote on this device (contract 0.54: content://com.mau.remote.now); null when it's missing or too old. */
    fun jr(c: Context, method: String, arg: String? = null, extras: Bundle? = null): Bundle? =
        runCatching { GlobalPlayer.call(c, method, arg, extras) }.getOrNull()

    /** The open panel's ear for Joint Remote's SPEAKING (speaking, kind). */
    @Volatile var speaking: ((Boolean, String?) -> Unit)? = null

    /** com.mau.remote.SPEAKING, only from apps signed like Joint Remote (manifest permission). */
    class Speaking : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { speaking?.invoke(i.getBooleanExtra("speaking", false), i.getStringExtra("kind")) }
    }
}

/** «PTT con Luna»: a tap opens [PttPanel]. */
class JarvisPttWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) =
        ids.forEach { m.updateAppWidget(it, Jarvis.views(c, if (ActionsWidget.es(c)) "PTT con Luna" else "PTT with Luna", R.drawable.ic_robot, PttPanel::class.java)) }
}

/**
 * The push-to-talk panel over Home (the widget's tap on other launchers): [PttPad] in a card. It stays open until HA
 * answers, as Android only lends the microphone to a screen on show.
 */
class PttPanel : Activity() {
    private lateinit var pad: PttPad

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        pad = PttPad(this) { finish() }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(20), dp(24), dp(20))
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0xF0141418.toInt()) }
            isClickable = true // taps on the card don't close it
            addView(text(20f, Color.WHITE).apply { text = "Luna" })
            addView(FrameLayout(this@PttPanel).apply {
                addView(pad.ring, FrameLayout.LayoutParams(dp(120), dp(120), Gravity.CENTER))
                addView(pad.button, FrameLayout.LayoutParams(dp(120), dp(120), Gravity.CENTER))
                addView(pad.spinner, FrameLayout.LayoutParams(dp(120), dp(120), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(170), dp(170)).apply { topMargin = dp(8) })
            addView(pad.count, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
            addView(pad.status, LinearLayout.LayoutParams(dp(300), -2).apply { topMargin = dp(8) })
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { if (pad.idle) finish() } // outside the card
            addView(card, if (BuildConfig.FLAVOR == "phone") // phone: low on the left, where the left thumb reaches
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(12), 0, dp(12), dp(96)) }
                else FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        })
        pad.askMic()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (results.firstOrNull() != PackageManager.PERMISSION_GRANTED) { toast(pad.t("Luna needs the microphone", "Luna necesita el micrófono")); finish() }
    }

    override fun onDestroy() { pad.destroy(); super.onDestroy() }

    companion object {
        const val ACCENT_KEY = "ptt_accent"; const val SLIDE_KEY = "ptt_slide"; const val LISTEN_KEY = "ptt_listen"
    }
}

/**
 * The push-to-talk button and its state, wherever it's drawn: [PttPanel]'s card, or Joint Launcher's own widget page,
 * where the «PTT con Luna» widget is this button itself (press it and talk, no panel first). A round button with HA's
 * robot: a quick tap starts and another tap sends; holding (over 0.3 s) records until you let go; sliding sideways while
 * recording cancels (Settings). A buzz on start and send, a 30 s countdown (HA cuts a question there). [done] runs when
 * the answer is handed off (the panel closes; on the widget page the button goes back to idle).
 */
@android.annotation.SuppressLint("ClickableViewAccessibility") // a press-and-hold button; talkback users get tap mode
class PttPad(private val act: Activity, private val done: () -> Unit) {
    private enum class State { IDLE, ARMED, TAP, SENDING, GREETING, DONE }
    private var state = State.IDLE
    val idle get() = state == State.IDLE || state == State.DONE
    @Volatile private var recording = false
    @Volatile private var take = 0 // a cancelled question's late answer is ignored
    @Volatile private var socket: MiniSocket? = null
    private var started = 0L
    private var downAt = 0L
    private var downX = 0f
    private var sendOnUp = false
    private var conversation: String? = null
    private var reaction = true // Joint Remote's per-device setting (default on)
    private var pulse: ValueAnimator? = null
    private val es = ActionsWidget.es(act)
    fun t(en: String, sp: String) = if (es) sp else en
    private val prefs get() = act.getSharedPreferences("hub", Context.MODE_PRIVATE)
    private val colour get() = if (prefs.getBoolean(PttPanel.ACCENT_KEY, false)) ACCENT else ORANGE
    private val ear: (Boolean, String?) -> Unit = { on, kind -> act.runOnUiThread { heardJr(on, kind) } }
    private var onPage = false // drawn on the widget page ([inline]): no hint text
    private val hint get() = if (onPage) "" else t("Tap or hold to talk to Luna", "Toca o mantén para hablar con Luna")

    val status: TextView
    val count: TextView
    val ring: View
    val spinner: android.widget.ProgressBar
    val button: ImageView

    private val ticker = object : Runnable {
        override fun run() {
            if (!recording) return
            val left = 30 - ((SystemClock.uptimeMillis() - started) / 1000).toInt()
            count.text = "0:%02d".format(maxOf(0, left))
            count.postDelayed(this, 250)
        }
    }

    init {
        Accent.load(act)
        status = act.text(17f, Color.WHITE).apply { gravity = Gravity.CENTER; text = hint }
        count = act.text(14f, TEXT_MUTED).apply { gravity = Gravity.CENTER }
        // the SW3 watch's look (the owner liked it best): a soft glow of the button's colour breathes behind it while
        // listening, the watch's robot (white) on the button, and a spinner in its place while Luna thinks
        ring = View(act).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((colour and 0x00FFFFFF) or 0x4D000000) }
            alpha = 0f
        }
        spinner = android.widget.ProgressBar(act).apply {
            isIndeterminate = true; indeterminateTintList = android.content.res.ColorStateList.valueOf(colour); visibility = View.GONE
        }
        button = ImageView(act).apply {
            setImageResource(R.drawable.ic_smart_toy); setColorFilter(Color.WHITE); setPadding(act.dp(28), act.dp(28), act.dp(28), act.dp(28))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour) }
            contentDescription = t("Talk to Luna", "Hablar con Luna")
            setOnTouchListener { v, e -> touch(v, e); true }
        }
        // Joint Remote's reaction setting; its overlay plays the reaction videos from the copies it keeps on this device
        Thread { reaction = Ptt.jr(act, "is_speaking")?.getBoolean("reaction", true) ?: true }.start()
    }

    /**
     * The button as Joint Launcher's own widget: robot button and pulsing ring sized to the cell, the countdown and what's
     * happening underneath. Recording stops if Home is left (Android takes the microphone back) and when it's removed.
     */
    private var page: View? = null

    /**
     * Where Joint Remote draws the reaction for the widget page's button: the free space beside the tile, as tall as the
     * tile, up to the next widget in those rows or the page's edge; to the right first, else to the left. The owner keeps
     * that space empty. Also the button's centre (from_x, from_y), where the reaction comes out of. Screen px, measured at
     * each call (the page may have scrolled); null off the page (the panel) or with no room either side, where Joint
     * Remote keeps its bottom-centre spot.
     */
    private fun beside(): Bundle? {
        val tile = page?.parent as? View ?: return null
        val grid = tile.parent as? android.view.ViewGroup ?: return null
        fun loc(v: View) = IntArray(2).also(v::getLocationOnScreen)
        val t = loc(tile); val g = loc(grid)
        val top = t[1]; val bottom = t[1] + tile.height; val tl = t[0]; val tr = t[0] + tile.width
        var right = g[0] + grid.width; var left = g[0]
        for (i in 0 until grid.childCount) {
            val o = grid.getChildAt(i).takeIf { it !== tile && it.visibility == View.VISIBLE } ?: continue
            val l = loc(o); if (l[1] >= bottom || l[1] + o.height <= top) continue // not in the tile's rows
            if (l[0] >= tr) right = minOf(right, l[0]) else if (l[0] + o.width <= tl) left = maxOf(left, l[0] + o.width)
        }
        val (x, w) = when {
            right - tr >= act.dp(48) -> tr to right - tr
            tl - left >= act.dp(48) -> left to tl - left
            else -> return null
        }
        val b = loc(button)
        return Bundle().apply {
            putInt("x", x); putInt("y", top); putInt("w", w); putInt("h", tile.height)
            putInt("from_x", b[0] + button.width / 2); putInt("from_y", b[1] + button.height / 2)
        }
    }

    fun inline(): View = object : FrameLayout(act) {
        init {
            onPage = true; status.text = ""; page = this
            addView(ring); addView(button); addView(spinner)
            addView(LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                status.textSize = 12f; status.maxLines = 2; status.setShadowLayer(4f, 0f, 1f, 0xCC000000.toInt())
                count.textSize = 11f
                addView(count); addView(status)
            }, LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            super.onSizeChanged(w, h, ow, oh)
            val room = minOf(w, h) // the status line sits over the button's lower edge: one cell holds it all
            val b = (room * 0.72f).toInt(); val top = (room - b) / 2 // room for the glow to breathe to 1.25x
            val pad = (b * 0.235f).toInt(); button.setPadding(pad, pad, pad, pad) // the robot about half the button, as on the watch
            post {
                listOf(ring, button, spinner).forEach { it.layoutParams = LayoutParams(b, b, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = top } }
            }
        }
        override fun onWindowVisibilityChanged(v: Int) {
            super.onWindowVisibilityChanged(v)
            if (v != View.VISIBLE && (state == State.ARMED || state == State.TAP)) cancel(hint)
        }
        override fun onDetachedFromWindow() { destroy(); super.onDetachedFromWindow() }
    }

    /** Asks for the microphone up front (the panel does this as it opens). */
    fun askMic() {
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
    }

    private fun touch(v: View, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.parent?.requestDisallowInterceptTouchEvent(true) // the widget page mustn't scroll away mid-question
                downAt = SystemClock.uptimeMillis(); downX = e.rawX; sendOnUp = false
                when (state) {
                    State.IDLE, State.DONE -> if (start()) state = State.ARMED
                    State.TAP -> sendOnUp = true
                    State.GREETING -> { Ptt.jr(act, "stop"); if (start()) state = State.ARMED } // skip the rest of the greeting
                    else -> {}
                }
            }
            MotionEvent.ACTION_MOVE -> if ((state == State.ARMED || state == State.TAP) && prefs.getBoolean(PttPanel.SLIDE_KEY, true) &&
                Math.abs(e.rawX - downX) > act.dp(120)) cancel(t("Cancelled", "Cancelado"))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> when {
                state == State.ARMED && SystemClock.uptimeMillis() - downAt > 300 -> send() // held: letting go sends
                state == State.ARMED -> { state = State.TAP; status.text = t("Listening… tap to send", "Escuchando… toca para enviar") }
                state == State.TAP && sendOnUp -> send()
            }
        }
    }

    /** Starts recording and the question with it; false when it can't (learning window, no microphone). */
    @Suppress("MissingPermission") // checked here
    private fun start(): Boolean {
        if (Ptt.learning()) { status.text = t("Luna is learning", "Luna está aprendiendo"); return false }
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return false
        }
        val rate = 16000; val chunk = rate * 2 / 20 // 50 ms of 16-bit mono
        val rec = runCatching {
            // VOICE_RECOGNITION (never a call mode: it would take over the audio); MIC where a device lacks it
            val min = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), chunk * 4)
            runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min) }
                .getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                ?: AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min)
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            ?: run { status.text = t("Couldn't start the microphone", "No se pudo abrir el micrófono"); return false }
        rec.startRecording()
        val mine = ++take
        Ptt.speaking = ear // this button is the one asking now
        recording = true; started = SystemClock.uptimeMillis()
        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        status.text = t("Listening…", "Escuchando…")
        listening(true); ticker.run()
        Thread {
            val r = runCatching {
                Ptt.ask(act, es, conversation, opened = { socket = it }, audio = {
                    if (recording && SystemClock.uptimeMillis() - started < 30_000) ByteArray(chunk).let { b -> b.copyOf(maxOf(0, rec.read(b, 0, chunk))) }
                    else { if (recording) act.runOnUiThread { if (take == mine) send() }; null } // 30 s: sent as it is
                }, heard = { said -> act.runOnUiThread { if (take == mine) status.text = "“$said”" } })
            }
            recording = false
            runCatching { rec.stop() }; rec.release(); socket = null
            act.runOnUiThread { if (take == mine) answered(r) }
        }.start()
        return true
    }

    private fun listening(on: Boolean) {
        pulse?.cancel(); pulse = null; ring.alpha = 0f; ring.scaleX = 1f; ring.scaleY = 1f
        if (on) { ring.alpha = 1f; pulse = ObjectAnimator.ofPropertyValuesHolder(ring, PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.25f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.25f)).apply {
            duration = 700; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
        } }
    }

    /** The question is complete: stop recording, show «pensando» until HA answers. */
    private fun send() {
        if (!recording) return
        recording = false; state = State.SENDING
        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listening(false); count.text = ""
        status.text = t("Luna is thinking…", "Luna está pensando…")
        thinkingSpinner(true)
        if (reaction) Ptt.jr(act, "reaction", "thinking", beside()) // Joint Remote's overlay, from the video stored on this device
    }

    /** While Luna thinks the button gives way to a spinner of its colour (the watch's look). */
    private fun thinkingSpinner(on: Boolean) { spinner.visibility = if (on) View.VISIBLE else View.GONE; button.visibility = if (on) View.INVISIBLE else View.VISIBLE }

    private fun overlayOff() { if (reaction) Thread { Ptt.jr(act, "reaction", "off") }.start() }

    private fun cancel(why: String) {
        overlayOff(); take++; recording = false; runCatching { socket?.close() }
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        listening(false); thinkingSpinner(false); count.text = ""; state = State.IDLE; status.text = why
    }

    /** Joint Remote started speaking (an answer or a clip, not music): the microphone would hear it, so the take ends. */
    private fun heardJr(on: Boolean, kind: String?) {
        if (kind == "music") return
        if (on && (state == State.ARMED || state == State.TAP)) cancel(t("Stopped: something is playing", "Parado: algo está sonando"))
        if (!on && state == State.GREETING && kind != "answer") afterGreeting()
    }

    /** Back to waiting (the widget page's button), after a short look at what happened. */
    private fun finish(after: Long = 0) {
        state = State.DONE
        status.postDelayed({ if (state == State.DONE) { status.text = hint; done() } }, after)
    }

    private fun answered(r: Result<Ptt.Answer>) {
        listening(false); thinkingSpinner(false); count.text = ""
        val a = r.getOrElse { overlayOff(); state = State.IDLE; status.text = it.message ?: t("Didn't work", "No funcionó"); return }
        conversation = a.conversation
        val p = a.ptt
        fun field(k: String) = if (p == null || p.isNull(k)) "" else p.optString(k) // JSON null reads as "null" otherwise
        val lang = field("lang").takeIf { it == "es" || it == "en" } ?: if (es) "es" else "en"
        when {
            a.noSpeech || field("greeting").isNotEmpty() -> overlayOff().also { greet(field("greeting").ifEmpty { "greet_luna" }, lang) }
            field("refused") == "learning" -> { overlayOff(); status.text = t("Luna is learning", "Luna está aprendiendo"); finish(3000) }
            field("plays_on") == "self" && a.url != null -> {
                // the answer plays here, through Joint Remote in the background (its overlay shows "answering" if the reaction is on)
                val ok = Ptt.jr(act, "audio_url", null, Bundle().apply { putString("url", a.url); putString("kind", "answer"); putString("origin", act.packageName)
                    // the public address needs Cloudflare Access's headers (Joint Remote 0.55 uses them for this request only)
                    Hub.cfAccess(a.url).takeIf { it.isNotEmpty() }?.let { h -> putBundle("headers", Bundle().apply { h.forEach { (k, v) -> putString(k, v) } }) }
                })
                if (ok?.getBoolean("ok") != true) { overlayOff(); state = State.DONE; status.text = t("Joint Remote couldn't play the answer", "Joint Remote no pudo reproducir la respuesta"); return }
                if (ok.getBoolean("reaction", reaction)) Ptt.jr(act, "reaction", "answering", beside())
                finish()
            }
            else -> { overlayOff(); finish() } // played elsewhere («Responde por»), or nothing to say
        }
    }

    /** "Hey Luna" alone: the stored «¿Cómo te ayudo?», then listening again here (Settings: or wait for a tap). */
    private fun greet(clip: String, lang: String) {
        state = State.GREETING
        status.text = if (lang == "es") "¿Cómo te ayudo?" else "How can I help?"
        val ok = Ptt.jr(act, "audio_clip", null, Bundle().apply { putString("id", clip); putString("lang", lang); putString("origin", act.packageName) })
        if (ok?.getBoolean("ok") != true) afterGreeting()
        else status.postDelayed({ if (state == State.GREETING) afterGreeting() }, 8000) // in case SPEAKING never says it ended
    }

    private fun afterGreeting() {
        if (state != State.GREETING) return
        state = State.IDLE
        if (prefs.getBoolean(PttPanel.LISTEN_KEY, true) && start()) { state = State.TAP; status.text = t("Listening… tap to send", "Escuchando… toca para enviar") }
        else status.text = hint
    }

    fun destroy() {
        take++; recording = false; runCatching { socket?.close() }; pulse?.cancel()
        if (Ptt.speaking === ear) Ptt.speaking = null
    }
}
