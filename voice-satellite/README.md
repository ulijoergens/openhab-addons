# openHAB voice satellite with Claude (proof of concept)

A small ESP32 board with a microphone acts as a hands-free voice satellite for openHAB 5.3.
The wake word runs on the board.
After the wake word, or while the push-to-talk button is held, the board sends the audio to openHAB.
openHAB then runs its normal voice dialog: Whisper turns the speech into text, the Claude interpreter (the Anthropic add-on from this fork) answers and acts, and the answer is spoken on a Sonos speaker.

Status: working proof of concept on one board (December 2026).
It is not an official openHAB add-on or guide.

## What it does

- **Wake word on the board**, selectable from openHAB: Hey openHAB (default), Hey Jarvis, Hey Mycroft, Alexa or Okay Nabu.
- **Privacy mode**, a switch in openHAB: the wake word is off and the microphone is stopped, so no audio is captured.
  Push-to-talk keeps working.
- **Push-to-talk**: hold the board's BOOT button while speaking.
- **Answers** play on any openHAB audio sink at a fixed volume; the speaker's previous volume is restored afterwards.

## Hardware

- ESP32-WROOM-32 development board (any classic ESP32 or ESP32-S3 with free I2S pins works with adapted pins)
- Adafruit I2S MEMS microphone SPH0645LM4H

| Microphone | ESP32  |
|------------|--------|
| 3V         | 3V3    |
| GND        | GND    |
| BCLK       | GPIO26 |
| LRCL       | GPIO25 |
| DOUT       | GPIO33 |
| SEL        | GND    |

The SPH0645 needs `bits_per_sample: 32bit`, `channel: left` and `correct_dc_offset: true`.
If the board hears nothing, try `channel: right`.

## Software

- openHAB 5.3.0
- [ESPHome binding](https://github.com/seime/openhab-esphome) by seime (third-party), tested with 4.2.0.202612220728.
  It needs openHAB's official Bluetooth add-on to load.
- Whisper speech-to-text add-on, a text-to-speech add-on, and the Anthropic (Claude) add-on as the default interpreter
- Groovy Scripting add-on, for the rule below
- ESPHome 2026.12

## Setup

### 1. Firmware

1. Copy [esphome/voice-satellite.yaml](esphome/voice-satellite.yaml) and create `secrets.yaml` from [esphome/secrets.yaml.example](esphome/secrets.yaml.example).
1. Put the wake word models into a `models/` folder next to the YAML: `hey_openhab`, `hey_jarvis`, `hey_mycroft` and `alexa`, each as `.json` and `.tflite`.
   They are inside the openHAB microWakeWord add-on (`org.openhab.voice.microwakewordks` 5.3.0, from the bundled `micro-wakeword4j` jar, folder `io/github/jvoiceproject/microwakeword/models/`), under the Apache 2.0 licence; keep its LICENSE and NOTICE files with them.
   ESPHome downloads `okay_nabu` itself.
1. Flash with `esphome run voice-satellite.yaml`.

### 2. openHAB Thing and Items

Add an ESPHome Thing (`esphome:device`) with `deviceId` `voice-satellite`, the board's hostname or IP, port 6053, `encryptionKey` = the `api_key` from `secrets.yaml`, and `voiceDialog` = true.
The channels appear by themselves.
Link these example Items:

| Item                        | Type   | Channel        |
|-----------------------------|--------|----------------|
| `VoiceSatellite_WakeWord`   | String | wake_word      |
| `VoiceSatellite_Privacy`    | Switch | privacy        |
| `VoiceSatellite_PushToTalk` | Switch | push_to_talk   |
| `VoiceSatellite_State`      | String | voiceAssistant |

`VoiceSatellite_State` shows IDLE, LISTENING, PROCESSING or RESPONDING.

### 3. Dialog rule

The ESPHome binding starts a voice dialog by itself only when the device has its own speaker (a media player).
This board has none, so a rule keeps a "listen and answer" session waiting on the board's microphone and sends the answer to another speaker.
With a speaker on the board, leave the rule out.

Create a UI rule `voiceSatelliteDialog` with:

- **Triggers**: system start level 100; Item `VoiceSatellite_State` received update `IDLE`; time cron `20 * * * * ? *` (repairs a lost session).
- **Action**: script, type Groovy, with the content of [openhab/voiceSatelliteDialog.groovy](openhab/voiceSatelliteDialog.groovy).
  Set `SINK` to your speaker's sink ID (`GET /rest/audio/sinks`) and `VOLUME` to the answer volume.

openHAB 5.3 has no volume setting for dialog answers, so the script wraps the sink: it sets the answer volume, plays, and restores the previous volume, as openHAB does for sounds played with a volume.
The script is Groovy because openHAB calls the wrapper from other threads, which the JavaScript engine does not handle safely.

After changing `SINK` or `VOLUME`, stop the waiting session once, then run the rule:
`POST /rest/voice/dialog/stop?sourceId=esphome:device:voice-satellite:source:voice_assistant` with `Content-Type: text/plain`.

### 4. Voice settings

- **Whisper**: mode LOCAL, model `small.en`, language `en`, preload model on, single utterance mode on.
  As initial prompt, use a plain list of your room and device names, for example "Hall, Living Room, Dining Room, Kitchen, Bedroom, Garage".
  Don't put a command sentence into the prompt: Whisper can repeat its prompt when it hears silence.
- **Defaults** (Settings, Voice): speech-to-text Whisper, interpreter `anthropic_<ThingId>`, a text-to-speech voice of your choice.
- The openHAB microWakeWord add-on is not needed at run time; the wake word runs on the board.

## Safety

Speech recognition makes mistakes.
In the first tests "Turn on the hall light" became "Turn the whole light on", and every light in the house went on.
Two safeguards are recommended:

- **In the Claude add-on** (this fork): `confirmMultipleDevices` makes Claude ask before a command reaches more than one device; answer "yes" within two minutes.
  `blockUnlocking` refuses opening and unlocking doors, locks and gates, while locking stays allowed.
- **In openHAB core**, for Items no voice command may change, such as charger releases or car windows: give them `voiceSystem` metadata.
  They stay readable, but every command from an interpreter is refused:

  ```text
  PUT /rest/items/FrontDoor_Lock/metadata/voiceSystem
  {"value": "permission", "config": {"permission": "READ_ONLY"}}
  ```

  Values: `NO_ACCESS`, `READ_ONLY`, `READ_WRITE`.
  Groups pass the permission on to their members.

## Test results

- Okay Nabu: 10 of 10 detected at 50 cm and 10 of 10 at 2 m, in a quiet room, with no false detection in 4.5 hours of a quiet night.
- "Hey openHAB" with a question, and push-to-talk: working end to end; about 5 seconds from the end of speech to the answer, most of it Whisper.
- Not measured yet: Hey openHAB at the 0.90 cutoff, background noise or music, false alarms with people talking.

## Known issues

- If the board restarts while a session waits, openHAB may say "Sorry, I didn't understand you".
  The voice setting `speakRecognitionErrors` controls this.
- `micro_wake_word` stops after each detection, so the firmware restarts it after every dialog and after push-to-talk.
