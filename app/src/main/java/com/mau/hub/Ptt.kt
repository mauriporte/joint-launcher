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
import android.net.Uri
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
import android.widget.VideoView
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
 * The push-to-talk panel over Home: a round button with HA's robot. A quick tap starts and another tap sends; holding
 * (over 0.3 s) records until you let go; sliding sideways while recording cancels (Settings). A buzz on start and send,
 * a 30 s countdown (HA cuts a question there). It stays open until HA answers, as Android only lends the microphone to
 * a screen on show.
 */
class PttPanel : Activity() {
    private enum class State { IDLE, ARMED, TAP, SENDING, GREETING, DONE }
    private var state = State.IDLE
    private lateinit var button: ImageView
    private lateinit var ring: View
    private lateinit var status: TextView
    private lateinit var count: TextView
    private lateinit var video: VideoView
    private var pulse: ValueAnimator? = null
    @Volatile private var recording = false
    @Volatile private var take = 0 // a cancelled question's late answer is ignored
    @Volatile private var socket: MiniSocket? = null
    private var started = 0L
    private var downAt = 0L
    private var downX = 0f
    private var sendOnUp = false
    private var conversation: String? = null
    private var reaction = true // Joint Remote's per-device setting (default on)
    private var thinking: Uri? = null
    private var es = false
    private fun t(en: String, sp: String) = if (es) sp else en
    private val prefs get() = getSharedPreferences("hub", MODE_PRIVATE)
    private val colour get() = if (prefs.getBoolean(ACCENT_KEY, false)) ACCENT else ORANGE

    private val ticker = object : Runnable {
        override fun run() {
            if (!recording) return
            val left = 30 - ((SystemClock.uptimeMillis() - started) / 1000).toInt()
            count.text = "0:%02d".format(maxOf(0, left))
            count.postDelayed(this, 250)
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // a press-and-hold button; talkback users get tap mode
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        es = ActionsWidget.es(this)
        Accent.load(this)
        status = text(17f, Color.WHITE).apply { gravity = Gravity.CENTER; text = t("Tap or hold to talk to Luna", "Toca o mantén para hablar con Luna") }
        count = text(14f, TEXT_MUTED).apply { gravity = Gravity.CENTER }
        video = VideoView(this).apply { visibility = View.GONE; setOnPreparedListener { it.isLooping = true; it.setVolume(0f, 0f) } }
        ring = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(4), colour) }
            alpha = 0f
        }
        button = ImageView(this).apply {
            setImageResource(R.drawable.ic_robot); setColorFilter(Color.WHITE); setPadding(dp(34), dp(34), dp(34), dp(34))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour) }
            contentDescription = t("Talk to Luna", "Hablar con Luna")
            setOnTouchListener { v, e -> touch(v, e); true }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(20), dp(24), dp(20))
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0xF0141418.toInt()) }
            isClickable = true // taps on the card don't close it
            addView(text(20f, Color.WHITE).apply { text = "Luna" })
            addView(video, LinearLayout.LayoutParams(dp(256), dp(144)).apply { topMargin = dp(12) })
            addView(FrameLayout(this@PttPanel).apply {
                addView(ring, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER))
                addView(button, FrameLayout.LayoutParams(dp(120), dp(120), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(170), dp(170)).apply { topMargin = dp(8) })
            addView(count, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
            addView(status, LinearLayout.LayoutParams(dp(300), -2).apply { topMargin = dp(8) })
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { if (state == State.IDLE || state == State.DONE) finish() } // outside the card
            addView(card, if (BuildConfig.FLAVOR == "phone") // phone: low on the left, where Mau's left thumb reaches
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(12), 0, dp(12), dp(96)) }
                else FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        })
        Ptt.speaking = { on, kind -> runOnUiThread { heardJr(on, kind) } }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        Thread { // Joint Remote's reaction setting, and the «pensando» video from the clip manifest
            reaction = Ptt.jr(this, "is_speaking")?.getBoolean("reaction", true) ?: true
            thinking = runCatching {
                val base = HaWidget.base(this)
                val m = JSONObject(Sources.get("$base/local/jarvis/clips/manifest.json", HaWidget.auth(this)))
                m.getJSONObject("reactions").getJSONObject("luna").getString("pensando").let { Uri.parse(if (it.startsWith("http")) it else "$base/" + it.trimStart('/')) }
            }.getOrNull()
        }.start()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (results.firstOrNull() != PackageManager.PERMISSION_GRANTED) { toast(t("Luna needs the microphone", "Luna necesita el micrófono")); finish() }
    }

    private fun touch(v: View, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAt = SystemClock.uptimeMillis(); downX = e.rawX; sendOnUp = false
                when (state) {
                    State.IDLE, State.DONE -> if (start()) state = State.ARMED
                    State.TAP -> sendOnUp = true
                    State.GREETING -> { Ptt.jr(this, "stop"); if (start()) state = State.ARMED } // skip the rest of the greeting
                    else -> {}
                }
            }
            MotionEvent.ACTION_MOVE -> if ((state == State.ARMED || state == State.TAP) && prefs.getBoolean(SLIDE_KEY, true) &&
                Math.abs(e.rawX - downX) > dp(120)) cancel(t("Cancelled", "Cancelado"))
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
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return false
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
        recording = true; started = SystemClock.uptimeMillis()
        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        status.text = t("Listening…", "Escuchando…")
        video.visibility = View.GONE
        listening(true); ticker.run()
        Thread {
            val r = runCatching {
                Ptt.ask(this, es, conversation, opened = { socket = it }, audio = {
                    if (recording && SystemClock.uptimeMillis() - started < 30_000) ByteArray(chunk).let { b -> b.copyOf(maxOf(0, rec.read(b, 0, chunk))) }
                    else { if (recording) runOnUiThread { if (take == mine) send() }; null } // 30 s: sent as it is
                }, heard = { said -> runOnUiThread { if (take == mine) status.text = "“$said”" } })
            }
            recording = false
            runCatching { rec.stop() }; rec.release(); socket = null
            runOnUiThread { if (take == mine) answered(r) }
        }.start()
        return true
    }

    private fun listening(on: Boolean) {
        pulse?.cancel(); pulse = null; ring.alpha = 0f
        if (on) pulse = ObjectAnimator.ofPropertyValuesHolder(ring, PropertyValuesHolder.ofFloat(View.SCALE_X, 0.85f, 1.15f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.85f, 1.15f), PropertyValuesHolder.ofFloat(View.ALPHA, 0.9f, 0f)).apply {
            duration = 900; repeatCount = ValueAnimator.INFINITE; start()
        }
    }

    /** The question is complete: stop recording, show «pensando» until HA answers. */
    private fun send() {
        if (!recording) return
        recording = false; state = State.SENDING
        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listening(false); count.text = ""
        status.text = t("Luna is thinking…", "Luna está pensando…")
        if (reaction) thinking?.let { video.setVideoURI(it, Hub.cfAccess(it.toString())); video.visibility = View.VISIBLE; video.start() }
    }

    private fun cancel(why: String) {
        take++; recording = false; runCatching { socket?.close() }
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        listening(false); count.text = ""; state = State.IDLE; status.text = why
    }

    /** Joint Remote started speaking (an answer or a clip, not music): the microphone would hear it, so the take ends. */
    private fun heardJr(on: Boolean, kind: String?) {
        if (kind == "music") return
        if (on && (state == State.ARMED || state == State.TAP)) cancel(t("Stopped: something is playing", "Parado: algo está sonando"))
        if (!on && state == State.GREETING && kind != "answer") afterGreeting()
    }

    private fun answered(r: Result<Ptt.Answer>) {
        video.stopPlayback(); video.visibility = View.GONE
        listening(false); count.text = ""
        val a = r.getOrElse { state = State.IDLE; status.text = it.message ?: t("Didn't work", "No funcionó"); return }
        conversation = a.conversation
        val p = a.ptt
        fun field(k: String) = if (p == null || p.isNull(k)) "" else p.optString(k) // JSON null reads as "null" otherwise
        val lang = field("lang").takeIf { it == "es" || it == "en" } ?: if (es) "es" else "en"
        when {
            a.noSpeech || field("greeting").isNotEmpty() -> greet(field("greeting").ifEmpty { "greet_luna" }, lang)
            field("refused") == "learning" -> { state = State.DONE; status.text = t("Luna is learning", "Luna está aprendiendo"); status.postDelayed({ finish() }, 3000) }
            field("plays_on") == "self" && a.url != null -> {
                // the answer plays here, through Joint Remote in the background (its overlay shows "answering" if the reaction is on)
                val ok = Ptt.jr(this, "audio_url", null, Bundle().apply { putString("url", a.url); putString("kind", "answer"); putString("origin", packageName)
                    // the public address needs Cloudflare Access's headers (Joint Remote 0.55 uses them for this request only)
                    Hub.cfAccess(a.url).takeIf { it.isNotEmpty() }?.let { h -> putBundle("headers", Bundle().apply { h.forEach { (k, v) -> putString(k, v) } }) }
                })
                if (ok?.getBoolean("ok") != true) { state = State.DONE; status.text = t("Joint Remote couldn't play the answer", "Joint Remote no pudo reproducir la respuesta"); return }
                if (ok.getBoolean("reaction", reaction)) Ptt.jr(this, "reaction", "answering")
                finish()
            }
            else -> finish() // played elsewhere («Responde por»), or nothing to say
        }
    }

    /** "Hey Luna" alone: the stored «¿Cómo te ayudo?», then listening again here (Settings: or wait for a tap). */
    private fun greet(clip: String, lang: String) {
        state = State.GREETING
        status.text = if (lang == "es") "¿Cómo te ayudo?" else "How can I help?"
        val ok = Ptt.jr(this, "audio_clip", null, Bundle().apply { putString("id", clip); putString("lang", lang); putString("origin", packageName) })
        if (ok?.getBoolean("ok") != true) afterGreeting()
        else status.postDelayed({ if (state == State.GREETING) afterGreeting() }, 8000) // in case SPEAKING never says it ended
    }

    private fun afterGreeting() {
        if (state != State.GREETING) return
        state = State.IDLE
        if (prefs.getBoolean(LISTEN_KEY, true) && start()) { state = State.TAP; status.text = t("Listening… tap to send", "Escuchando… toca para enviar") }
        else status.text = t("Tap or hold to talk to Luna", "Toca o mantén para hablar con Luna")
    }

    override fun onDestroy() {
        take++; recording = false; runCatching { socket?.close() }; pulse?.cancel()
        if (Ptt.speaking != null) Ptt.speaking = null
        super.onDestroy()
    }

    companion object {
        const val ACCENT_KEY = "ptt_accent"; const val SLIDE_KEY = "ptt_slide"; const val LISTEN_KEY = "ptt_listen"
    }
}
