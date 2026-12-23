// Script action of the UI rule "voiceSatelliteDialog" (type application/x-groovy,
// needs the Groovy Scripting add-on). See README.md for the triggers.
//
// Keeps one "listen and answer" session waiting on the satellite's microphone,
// using the default voice services. Answers play on SINK at VOLUME percent;
// the speaker's previous volume is restored afterwards.
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.openhab.core.audio.AudioFormat
import org.openhab.core.audio.AudioManager
import org.openhab.core.audio.AudioSink
import org.openhab.core.audio.AudioStream
import org.openhab.core.common.ThreadPoolManager
import org.openhab.core.library.types.PercentType
import org.openhab.core.voice.VoiceManager
import org.osgi.framework.FrameworkUtil
import org.slf4j.LoggerFactory

SOURCE = 'esphome:device:voice-satellite:source:voice_assistant'
SINK = 'SINK_ID' // see GET /rest/audio/sinks
VOLUME = 60
MAX_TRIES = 90 // one per second: the previous answer may still be playing

class VolumeSink implements AudioSink {
    AudioSink sink
    AudioManager audioManager
    // not named 'volume': Groovy would call setVolume() and change the real speaker
    PercentType answerVolume

    String getId() { sink.getId() }
    String getLabel(Locale locale) { sink.getLabel(locale) }
    Set<AudioFormat> getSupportedFormats() { sink.getSupportedFormats() }
    Set<Class<? extends AudioStream>> getSupportedStreams() { sink.getSupportedStreams() }
    PercentType getVolume() { sink.getVolume() }
    void setVolume(PercentType v) { sink.setVolume(v) }
    void process(AudioStream stream) { processAndComplete(stream) }

    CompletableFuture<Void> processAndComplete(AudioStream stream) {
        // same as openHAB does for a sound with a volume: set, play, restore
        Runnable restore = audioManager.handleVolumeCommand(answerVolume, sink)
        try {
            return sink.processAndComplete(stream).whenComplete { result, error -> restore.run() }
        } catch (Exception e) {
            restore.run()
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

arm = { int attempt ->
    try {
        def vm = service(VoiceManager)
        def am = service(AudioManager)
        def source = am.getSource(SOURCE)
        def speaker = am.getSink(SINK)
        if (source == null || speaker == null) return // offline; the next trigger tries again
        def sink = new VolumeSink(sink: speaker, audioManager: am, answerVolume: new PercentType(VOLUME))
        // no dialog group, so the waiting session does not block other voice dialogs
        vm.listenAndAnswer(vm.dialogContextBuilder.withSource(source).withSink(sink).withDialogGroup('').build())
        log.info('waiting for the next command, answers on {} at {} %', speaker.getLabel(null), VOLUME)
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
// The minute check only repairs a lost session, one try is enough
arm(ev != null && ev.metaClass.respondsTo(ev, 'getItemName') && ev.itemName == 'VoiceSatellite_State' ? 0 : MAX_TRIES)
