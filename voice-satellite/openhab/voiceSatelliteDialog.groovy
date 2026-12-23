// Script action of the UI rule "voiceSatelliteDialog" (type application/x-groovy,
// needs the Groovy Scripting add-on). See README.md for the triggers and Items.
//
// Keeps one "listen and answer" session waiting on the satellite's microphone.
// - Question received: short chime on the speaker and a flicker of one Hue light.
// - Music on the speaker is paused for chime and answer, then faded back in.
// - A speaker that was silent before stays silent, with its old volume.
// Written for a Sonos speaker; other speakers need their own Items in the Speaker class.
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.openhab.core.audio.AudioFormat
import org.openhab.core.audio.AudioManager
import org.openhab.core.audio.AudioSink
import org.openhab.core.audio.AudioStream
import org.openhab.core.audio.FileAudioStream
import org.openhab.core.common.ThreadPoolManager
import org.openhab.core.events.EventPublisher
import org.openhab.core.items.ItemRegistry
import org.openhab.core.items.events.ItemCommandEvent
import org.openhab.core.items.events.ItemEventFactory
import org.openhab.core.library.types.OnOffType
import org.openhab.core.library.types.PercentType
import org.openhab.core.library.types.PlayPauseType
import org.openhab.core.library.types.StringType
import org.openhab.core.voice.VoiceManager
import org.osgi.framework.FrameworkUtil
import org.slf4j.LoggerFactory

SOURCE = 'esphome:device:voice-satellite:source:voice_assistant'
SINK = 'SINK_ID' // see GET /rest/audio/sinks
ANSWER_VOLUME = 60
CHIME_VOLUME = 35
CHIME_FILE = '/etc/openhab/sounds/voice-ack.wav'
ACK_LIGHT_ITEM = 'Light_Alert'
STATE_ITEM = 'VoiceSatellite_State'
SPEAKER_ITEMS = [state: 'Speaker_State', control: 'Speaker_Control', volume: 'Speaker_Volume',
                 trackUri: 'Speaker_Track_URI', transportUri: 'Speaker_Transport_URI']
// Music Assistant (optional): only it can resume its own stream. Empty stream = not used.
// Example: stream 'MA_HOST:8097/', api 'http://MA_HOST:8095/api', tokenFile = file with a Music Assistant token
MA = [stream: '', api: '', tokenFile: '']
MAX_TRIES = 90 // one per second: the previous answer may still be playing

/** Remembers what the speaker did before the first sound and puts it back after the last one. */
class Speaker {
    Closure readState, readVolume, writeVolume, control, maActive, maCommand, grouped, pause, run
    def log
    int fadeMs = 10000
    static final int STEPS = 20

    private Map saved                 // state before the first sound; null = nothing to restore
    private boolean fading
    private String expected           // our own PLAY/PAUSE, to tell it from other people's commands
    private final AtomicInteger turn = new AtomicInteger() // a new sound cancels a running restore

    boolean isPlaying() { readState.call() == 'PLAYING' }

    private void send(String cmd) { synchronized (this) { expected = cmd }; control.call(cmd) }

    /** Before each sound. Keeps the state from before the first sound. */
    void begin() {
        turn.incrementAndGet()
        boolean playing = isPlaying()
        synchronized (this) {
            if (saved == null) saved = [volume: readVolume.call(), playing: playing, ma: false]
            else if (playing && !fading) saved.playing = true // started by a command in the meantime
            fading = false
        }
        if (playing) {
            if (maActive.call()) saved.ma = maCommand.call('players/cmd/pause')
            if (!saved.ma) send('PAUSE')
            pause.call(700)
        }
    }

    /** After each sound: wait until the speaker reports for one second that it has stopped. */
    void settle() {
        int quiet = 0
        for (int i = 0; i < 15 && quiet < 5; i++) { pause.call(200); quiet = isPlaying() ? 0 : quiet + 1 }
        if (isPlaying()) { // the Sonos binding "resumed" something: its idea of the previous state lags behind
            log.info('voice speaker: music came back too early, paused it')
            send('PAUSE'); pause.call(700)
        }
    }

    void restoreVolume() { def s = saved; if (s?.volume != null) writeVolume.call(s.volume) }

    /** After the last sound. */
    void end() {
        int mine = turn.get()
        run.call {
            def s = saved
            if (s == null || turn.get() != mine) return
            if (!s.playing) {
                restoreVolume()
                for (int i = 0; i < 20 && turn.get() == mine; i++) {
                    if (saved == null) return
                    if (isPlaying()) { log.info('voice speaker: music started by itself, paused it'); send('PAUSE'); break }
                    pause.call(200)
                }
                if (turn.get() == mine) saved = null
                return
            }
            synchronized (this) { fading = true }
            writeVolume.call(0); pause.call(500)
            if (turn.get() != mine) return
            if (!(s.ma && maCommand.call('players/cmd/play'))) send('PLAY')
            int target = (s.volume ?: 0) as int
            for (int i = 1; i <= STEPS; i++) {
                pause.call((int) (fadeMs / STEPS))
                if (turn.get() != mine || saved == null) return
                writeVolume.call(Math.round(target * i / STEPS) as int)
            }
            synchronized (this) { if (turn.get() == mine) { saved = null; fading = false } }
            log.info('voice speaker: music faded back in to {}', target)
        }
    }

    /** No answer came: put everything back anyway. */
    void giveUpAfter(int ms) {
        int mine = turn.get()
        run.call { pause.call(ms); if (turn.get() == mine && saved != null) end() }
    }

    /** Someone else (voice command, app via openHAB, rule) controls the speaker: their wish wins. */
    void onControl(String cmd) {
        synchronized (this) {
            if (cmd == expected) { expected = null; return }
            if (saved == null || !(cmd in ['PLAY', 'PAUSE'])) return
            saved.playing = cmd == 'PLAY'
            if (!fading || cmd == 'PLAY') return
            turn.incrementAndGet(); fading = false
        }
        restoreVolume(); saved = null
    }

    void onVolume(Integer volume) {
        synchronized (this) {
            if (saved == null || volume == null) return
            if (fading) { turn.incrementAndGet(); fading = false; saved = null } else saved.volume = volume
        }
    }
}

/** The answer speaker: waits for the chime, pauses music, plays at its own volume, restores. */
class AnswerSink implements AudioSink {
    AudioSink sink
    Speaker speaker
    int answerVolume // not named 'volume': Groovy would call setVolume() and change the real speaker
    AtomicReference<CompletableFuture> chime
    Closure onAnswer

    String getId() { sink.getId() }
    String getLabel(Locale locale) { sink.getLabel(locale) }
    Set<AudioFormat> getSupportedFormats() { sink.getSupportedFormats() }
    Set<Class<? extends AudioStream>> getSupportedStreams() { sink.getSupportedStreams() }
    PercentType getVolume() { sink.getVolume() }
    void setVolume(PercentType v) { sink.setVolume(v) }
    void process(AudioStream stream) { processAndComplete(stream) }

    CompletableFuture<Void> processAndComplete(AudioStream stream) {
        chime.get().handle { result, error -> null }.thenCompose { ignored -> play(stream) }
    }

    CompletableFuture<Void> play(AudioStream stream) {
        onAnswer.call()
        if (speaker.grouped.call()) return sink.processAndComplete(stream) // the binding refuses sounds here
        speaker.begin()
        try {
            speaker.writeVolume.call(answerVolume)
            speaker.pause.call(300)
            return sink.processAndComplete(stream).whenComplete { result, error -> speaker.settle(); speaker.end() }
        } catch (Exception e) {
            speaker.end()
            throw e
        }
    }
}

log = LoggerFactory.getLogger('org.openhab.automation.script.voiceSatelliteDialog')
def bundle = FrameworkUtil.getBundle(VoiceManager)
service = { Class c ->
    def ref = bundle.bundleContext.getServiceReference(c.name)
    ref == null ? null : bundle.bundleContext.getService(ref)
}
scheduler = ThreadPoolManager.getScheduledPool('voiceSatellite')
command = { String item, cmd -> service(EventPublisher).post(ItemEventFactory.createCommandEvent(item, cmd)) }
itemState = { String item -> def i = service(ItemRegistry).get(item); i == null ? '' : i.state.toString() }

maCommand = { String cmd ->
    try {
        def token = new String(Files.readAllBytes(Paths.get(MA.tokenFile)), 'UTF-8').trim()
        def c = (HttpURLConnection) new URL(MA.api).openConnection()
        c.requestMethod = 'POST'; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 10000
        c.setRequestProperty('Content-Type', 'application/json'); c.setRequestProperty('Authorization', 'Bearer ' + token)
        c.outputStream.withWriter('UTF-8') {
            it << '{"message_id":"voice","command":"' + cmd + '","args":{"player_id":"' + SINK.split(':')[-1] + '"}}'
        }
        def ok = c.responseCode == 200 && !(c.inputStream.getText('UTF-8') =~ /(?i)"error/)
        if (!ok) log.warn('voice speaker: Music Assistant refused {}', cmd)
        return ok
    } catch (Exception e) {
        log.warn('voice speaker: Music Assistant {} failed: {}', cmd, e.message)
        return false
    }
}

// Shared by all runs of this rule
if (!binding.hasVariable('chime')) chime = new AtomicReference<CompletableFuture>(CompletableFuture.completedFuture(null))
if (!binding.hasVariable('speaker')) speaker = new Speaker(log: log,
    readState: { itemState(SPEAKER_ITEMS.state) },
    readVolume: { def v = itemState(SPEAKER_ITEMS.volume); v.isNumber() ? (v as BigDecimal).intValue() : null },
    writeVolume: { int v -> service(AudioManager).getSink(SINK)?.setVolume(new PercentType(v)) },
    control: { String c -> command(SPEAKER_ITEMS.control, PlayPauseType.valueOf(c)) },
    maActive: { MA.stream && itemState(SPEAKER_ITEMS.trackUri).contains(MA.stream) },
    maCommand: { String c -> maCommand(c) },
    grouped: { itemState(SPEAKER_ITEMS.transportUri).startsWith('x-rincon:') },
    pause: { int ms -> Thread.sleep(ms) },
    run: { Closure task ->
        scheduler.execute({ try { task.call() } catch (Exception e) { log.warn('voice speaker: restore failed', e) } } as Runnable)
    })

acknowledge = {
    // the switches count as ON when they have no value
    if (itemState('VoiceSatellite_AckLight') != 'OFF') command(ACK_LIGHT_ITEM, new StringType('BREATHE'))
    if (itemState('VoiceSatellite_AckSound') == 'OFF' || speaker.grouped.call()) return
    def done = new CompletableFuture<Void>()
    chime.set(done.orTimeout(15, TimeUnit.SECONDS))
    scheduler.execute({
        try {
            def am = service(AudioManager)
            def sink = am.getSink(SINK)
            if (sink != null) {
                speaker.begin()
                speaker.writeVolume.call(CHIME_VOLUME)
                sink.processAndComplete(new FileAudioStream(new File(CHIME_FILE))).get(10, TimeUnit.SECONDS)
                speaker.settle()
                speaker.restoreVolume()
                speaker.giveUpAfter(60000)
            }
        } catch (Exception e) {
            log.warn('chime failed: {}', e.toString())
            speaker.end()
        } finally {
            done.complete(null)
        }
    } as Runnable)
}

arm = { int attempt ->
    try {
        def vm = service(VoiceManager)
        def am = service(AudioManager)
        def source = am.getSource(SOURCE)
        def out = am.getSink(SINK)
        if (source == null || out == null) return // offline; the next trigger tries again
        def sink = new AnswerSink(sink: out, speaker: speaker, answerVolume: ANSWER_VOLUME, chime: chime,
            onAnswer: { command('VoiceSatellite_Thinking', OnOffType.OFF) })
        // no dialog group, so the waiting session does not block other voice dialogs
        vm.listenAndAnswer(vm.dialogContextBuilder.withSource(source).withSink(sink).withDialogGroup('').build())
        log.info('waiting for the next command, answers on {} at {} %', out.getLabel(null), ANSWER_VOLUME)
    } catch (IllegalStateException e) {
        if (e.message?.contains('already started')) {
            if (attempt < MAX_TRIES) scheduler.schedule({ arm(attempt + 1) } as Runnable, 1, TimeUnit.SECONDS)
        } else {
            log.warn('cannot start the voice session: {}', e.message)
        }
    } catch (Exception e) {
        log.warn('cannot start the voice session', e)
    }
}

def ev = binding.hasVariable('event') ? binding.getVariable('event') : null
def item = ev != null && ev.metaClass.respondsTo(ev, 'getItemName') ? ev.itemName : null
if (ev instanceof ItemCommandEvent && item == SPEAKER_ITEMS.control) {
    speaker.onControl(ev.itemCommand.toString())
} else if (ev instanceof ItemCommandEvent && item == SPEAKER_ITEMS.volume) {
    speaker.onVolume(ev.itemCommand instanceof PercentType ? ev.itemCommand.intValue() : null)
} else if (item == STATE_ITEM && ev.metaClass.respondsTo(ev, 'getOldItemState')) {
    acknowledge() // LISTENING -> IDLE: the satellite has sent a complete question
} else {
    arm(item == STATE_ITEM ? 0 : MAX_TRIES) // the minute check only repairs a lost session, one try is enough
}
