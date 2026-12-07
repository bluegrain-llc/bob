package com.bluegrain.garageaid;

import android.media.AudioFormat;
import android.speech.tts.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Test APK only: silent PCM exercises Android TTS queues and cancellation. */
public class FixtureSpeechService extends TextToSpeechService {
    private final AtomicInteger generation = new AtomicInteger();
    @Override public String[] onGetLanguage() { return new String[]{"rus", "RUS", ""}; }
    @Override public int onIsLanguageAvailable(String lang, String country, String variant) {
        return "rus".equals(lang) || "ru".equals(lang) ? TextToSpeech.LANG_COUNTRY_AVAILABLE : TextToSpeech.LANG_NOT_SUPPORTED;
    }
    @Override public int onLoadLanguage(String lang, String country, String variant) { return onIsLanguageAvailable(lang, country, variant); }
    @Override public List<Voice> onGetVoices() {
        return Collections.singletonList(new Voice("fixture-en", Locale.forLanguageTag("en-US"), Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, Collections.emptySet()));
    }
    @Override public String onGetDefaultVoiceNameFor(String lang, String country, String variant) { return "fixture-en"; }
    @Override public int onIsValidVoiceName(String name) { return "fixture-en".equals(name) ? TextToSpeech.SUCCESS : TextToSpeech.ERROR; }
    @Override public int onLoadVoice(String name) { return onIsValidVoiceName(name); }
    @Override public void onStop() { generation.incrementAndGet(); }
    @Override public void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        int version = generation.get();
        if (callback.start(16000, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return;
        byte[] samples = new byte[Math.min(3200, callback.getMaxBufferSize())];
        int count = request.getCharSequenceText().toString().startsWith("Long") ? 300 : 10;
        for (int i = 0; i < count; i++) {
            if (generation.get() != version || callback.audioAvailable(samples, 0, samples.length) != TextToSpeech.SUCCESS) return;
        }
        callback.done();
    }
}
