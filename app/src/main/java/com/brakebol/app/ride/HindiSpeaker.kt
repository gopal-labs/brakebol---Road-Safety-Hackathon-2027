package com.brakebol.app.ride

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.brakebol.app.di.ApplicationScope
import com.brakebol.engine.AlertLevel
import com.brakebol.engine.voice.Utterance
import com.brakebol.engine.voice.VoiceAction
import com.brakebol.engine.voice.VoicePriority
import com.brakebol.engine.voice.VoiceQueue
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.sin

enum class VoiceStatus(val text: String) {
    CHECKING("Checking Hindi voice…"),
    READY("Hindi voice ready"),
    READY_ONLINE("Hindi voice ready (this phone's Hindi voice needs internet)"),
    MISSING_DATA("Hindi voice not installed – tap Install"),
    NOT_SUPPORTED("This phone's speech engine has no Hindi – alerts beep and are shown on screen"),
    NO_ENGINE("No text-to-speech engine on this phone – alerts beep and are shown on screen"),
}

/**
 * BrakeBol's single voice manager (all speech goes through here, so nothing ever overlaps):
 * - utterance queue with priorities ([VoiceQueue], unit tested): hazard warnings pre-empt everything, stale
 *   confirmations/cautions are dropped, duplicates ignored;
 * - transient audio focus with ducking (music / navigation apps get quieter, not paused) on the
 *   navigation-guidance usage, so it follows the phone's route to a Bluetooth helmet set; a short silent lead-in
 *   when a Bluetooth headset is connected so the first syllable is not clipped while the link wakes up;
 * - short synthesized beep earcon on the same audio route (double beep for strong warnings);
 * - TextToSpeech in Hindi (hi-IN): init with retry, prefers an installed offline Hindi voice, falls back to the
 *   Google engine when the default engine has no Hindi, and reports a clear [status] when Hindi is missing
 *   (then hazards still beep and show on screen).
 * The class keeps its v2.0 name so the rest of the app needs no changes.
 */
@Singleton
class HindiSpeaker @Inject constructor(
    @ApplicationContext private val ctx: Context,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val voiceThread = Executors.newSingleThreadExecutor { r -> Thread(r, "brakebol-voice") }.asCoroutineDispatcher()

    private var tts: TextToSpeech? = null
    private var ready = CompletableDeferred<Boolean>()
    private var attempts = 0
    private var triedGoogle = false
    private val _status = MutableStateFlow(VoiceStatus.CHECKING)
    val status: StateFlow<VoiceStatus> = _status.asStateFlow()

    /** Text being spoken now (for the on-screen caption), null when silent. */
    private val _speaking = MutableStateFlow<String?>(null)
    val speaking: StateFlow<String?> = _speaking.asStateFlow()

    var rate: Float = 0.95f
        set(v) { field = v; tts?.setSpeechRate(v) }
    /** Master switch from Profile. Off = hazards still beep, nothing is spoken. */
    @Volatile var enabled: Boolean = true

    private val queue = VoiceQueue()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val finished = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private var focusRequest: AudioFocusRequest? = null
    private var hasFocus = false

    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    init {
        scope.launch(voiceThread) { for (w in wake) drain() }
    }

    // ------------------------------------------------------------------ TextToSpeech setup
    @Synchronized fun init() {
        if (tts != null) return
        ready = CompletableDeferred()
        create(null)
    }

    private fun create(engine: String?) {
        var created: TextToSpeech? = null
        val listener = TextToSpeech.OnInitListener { st ->
            val t = created
            if (st != TextToSpeech.SUCCESS || t == null) {
                Timber.w("TTS init failed (%d), attempt %d", st, attempts + 1)
                synchronized(this) { tts?.shutdown(); tts = null }
                if (++attempts < 3) scope.launch { delay(2_000L * attempts); synchronized(this@HindiSpeaker) { if (tts == null) create(engine) } }
                else { _status.value = VoiceStatus.NO_ENGINE; ready.complete(false) }
                return@OnInitListener
            }
            configure(t)
        }
        created = if (engine == null) TextToSpeech(ctx.applicationContext, listener) else TextToSpeech(ctx.applicationContext, listener, engine)
        tts = created
    }

    private fun configure(t: TextToSpeech) {
        val hindi = Locale("hi", "IN")
        val res = runCatching { t.setLanguage(hindi) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        var st = when (res) {
            TextToSpeech.LANG_MISSING_DATA -> VoiceStatus.MISSING_DATA
            TextToSpeech.LANG_NOT_SUPPORTED -> VoiceStatus.NOT_SUPPORTED
            else -> VoiceStatus.READY
        }
        if (st == VoiceStatus.READY) {
            // prefer an installed (offline) Hindi voice; otherwise say that Hindi needs internet on this phone
            val voices = runCatching { t.voices?.filter { it.locale.language == "hi" } }.getOrNull().orEmpty()
            val installed = voices.filter { "notInstalled" !in it.features.orEmpty() }
            val offline = installed.filter { !it.isNetworkConnectionRequired }.maxByOrNull { it.quality }
            when {
                offline != null -> runCatching { t.voice = offline }
                installed.isNotEmpty() -> st = VoiceStatus.READY_ONLINE
                voices.isNotEmpty() -> st = VoiceStatus.MISSING_DATA
            }
        }
        val google = "com.google.android.tts"
        if (st != VoiceStatus.READY && st != VoiceStatus.READY_ONLINE && !triedGoogle && t.defaultEngine != google &&
            t.engines.any { it.name == google }) {
            // the default engine (e.g. a vendor engine) has no Hindi: try Google's engine before giving up
            triedGoogle = true
            Timber.i("default TTS engine %s has no Hindi; trying %s", t.defaultEngine, google)
            synchronized(this) { t.shutdown(); tts = null; create(google) }
            return
        }
        _status.value = st
        t.setSpeechRate(rate)
        t.setAudioAttributes(attrs)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { finished.remove(id)?.complete(Unit) }
            @Deprecated("Deprecated in Java") override fun onError(id: String) { finished.remove(id)?.complete(Unit) }
            override fun onError(id: String, errorCode: Int) { finished.remove(id)?.complete(Unit) }
            override fun onStop(id: String, interrupted: Boolean) { finished.remove(id)?.complete(Unit) }
        })
        ready.complete(true)
    }

    private val canSpeakHindi get() = _status.value == VoiceStatus.READY || _status.value == VoiceStatus.READY_ONLINE

    suspend fun awaitReady(timeoutMs: Long = 5000): Boolean { init(); return withTimeoutOrNull(timeoutMs) { ready.await() } ?: false }

    /** Intent that opens the speech engine's "install voice data" screen. */
    fun installVoiceIntent(): Intent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun recheck() {
        synchronized(this) { tts?.shutdown(); tts = null; attempts = 0; triedGoogle = false }
        _status.value = VoiceStatus.CHECKING; init()
    }

    // ------------------------------------------------------------------ public speaking API
    /** Queue [text]. Hazard warnings pre-empt anything lower that is speaking. */
    fun say(text: String, priority: VoicePriority, earcon: Boolean = false, strong: Boolean = false, key: String = text) {
        init()
        scope.launch(voiceThread) { offer(Utterance(text, priority, key, earcon || strong), strong) }
    }

    /** Queue [text] and wait until it has been spoken (or dropped). Returns false when it could not be spoken. */
    suspend fun sayAndWait(text: String, priority: VoicePriority = VoicePriority.INFO, timeoutMs: Long = 20_000): Boolean {
        init()
        val key = "w-" + System.nanoTime()
        val d = CompletableDeferred<Boolean>()
        waiters[key] = d
        withContext(voiceThread) { offer(Utterance(text, priority, key), false) }
        return withTimeoutOrNull(timeoutMs) { d.await() } ?: false.also { waiters.remove(key) }
    }

    /** v2.0 entry point, kept for callers: maps an alert level to a priority. */
    fun speak(text: String, level: AlertLevel? = AlertLevel.WARN, flush: Boolean = false) {
        if (flush) scope.launch(voiceThread) { queue.clear(); tts?.stop() }
        when (level) {
            AlertLevel.STRONG -> say(text, VoicePriority.HAZARD, strong = true)
            AlertLevel.WARN -> say(text, VoicePriority.HAZARD, earcon = true)
            AlertLevel.GENTLE -> say(text, VoicePriority.CAUTION)
            null -> say(text, VoicePriority.NOTICE)
        }
    }

    /** Short "speak now" beep (before the microphone opens). */
    suspend fun cue() = withContext(voiceThread) { beep(double = false, high = true) }

    fun stop() { scope.launch(voiceThread) { queue.clear(); tts?.stop(); finished.values.forEach { it.complete(Unit) }; finished.clear() } }

    // ------------------------------------------------------------------ queue worker (single voice thread)
    private val strongKeys = HashSet<String>()

    private fun offer(u: Utterance, strong: Boolean) {
        if (strong) strongKeys += u.key
        when (val a = queue.offer(u, System.currentTimeMillis())) {
            is VoiceAction.Interrupt -> { runCatching { tts?.stop() }; wake.trySend(Unit) }
            VoiceAction.Start -> wake.trySend(Unit)
            VoiceAction.None -> if (queue.current == null) wake.trySend(Unit)
        }
    }

    private suspend fun drain() {
        while (true) {
            val u = queue.next(System.currentTimeMillis()) ?: break
            val ok = runCatching { play(u) }.onFailure { Timber.w(it, "voice play failed") }.getOrDefault(false)
            queue.done(u.id)
            // INFO lines re-queued after a hazard keep their waiter until they are finally spoken
            if (queue.pending().none { it.key == u.key }) waiters.remove(u.key)?.complete(ok)
            strongKeys.remove(u.key)
        }
        _speaking.value = null
        delay(350) // keep focus across back-to-back items instead of pumping the music volume
        if (queue.current == null && queue.size == 0) abandonFocus()
    }

    private suspend fun play(u: Utterance): Boolean {
        if (!requestFocus()) {
            // focus refused (e.g. a phone call): never talk over a call; the ride screen still shows the alert
            Timber.i("audio focus refused; not speaking: %s", u.text)
            return false
        }
        val bt = bluetoothOutput()
        if (u.earcon) beep(double = u.key in strongKeys, high = false, leadInMs = if (bt) 250 else 0)
        if (queue.current?.id != u.id) return false // pre-empted by a hazard while the beep played
        val t = tts
        if (!enabled || t == null || !canSpeakHindi) return u.earcon
        _speaking.value = u.text
        val id = "bb-${u.id}-${System.nanoTime()}"
        val done = CompletableDeferred<Unit>()
        finished[id] = done
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
        if (bt && !u.earcon) t.playSilentUtterance(250, TextToSpeech.QUEUE_FLUSH, "$id-lead")
        val r = t.speak(u.text, if (bt && !u.earcon) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH, params, id)
        if (r != TextToSpeech.SUCCESS) { finished.remove(id); Timber.w("TTS speak failed (%d)", r); return false }
        // safety net if the engine never reports completion
        val estimateMs = 2_500L + (u.text.length * 110 / rate.coerceAtLeast(0.5f)).toLong()
        withTimeoutOrNull(estimateMs) { done.await() }
        finished.remove(id)
        return true
    }

    private fun bluetoothOutput(): Boolean = runCatching {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }.getOrDefault(false)

    private fun requestFocus(): Boolean {
        if (hasFocus) return true
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    hasFocus = false
                    runCatching { tts?.stop() } // e.g. an incoming call
                }
            }.build().also { focusRequest = it }
        hasFocus = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    private fun abandonFocus() {
        focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        hasFocus = false
    }

    // ------------------------------------------------------------------ earcon
    private val sampleRate = 22_050

    private fun tone(freq: Double, ms: Int, gapMs: Int): ShortArray {
        val n = sampleRate * ms / 1000; val gap = sampleRate * gapMs / 1000
        val out = ShortArray(n + gap)
        for (i in 0 until n) {
            val env = minOf(1.0, i / (sampleRate * 0.01), (n - i) / (sampleRate * 0.02)) // 10 ms attack, 20 ms release
            out[i] = (sin(2 * PI * freq * i / sampleRate) * env * 0.6 * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private suspend fun beep(double: Boolean, high: Boolean, leadInMs: Int = 0) {
        val lead = ShortArray(sampleRate * leadInMs / 1000)
        val one = tone(if (high) 1320.0 else 988.0, 140, 60)
        val pcm = if (double) lead + one + tone(1318.5, 160, 40) else lead + one
        runCatching {
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            track.write(pcm, 0, pcm.size)
            track.play()
            delay(pcm.size * 1000L / sampleRate + 30)
            track.stop(); track.release()
        }.onFailure { Timber.w(it, "earcon failed") }
    }
}
