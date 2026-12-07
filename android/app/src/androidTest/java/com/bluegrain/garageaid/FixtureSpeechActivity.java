package com.bluegrain.garageaid;

/** Launch the test APK once so Android can discover its test-only speech engine. */
public class FixtureSpeechActivity extends android.app.Activity {
    @Override public void onCreate(android.os.Bundle state) { super.onCreate(state); finish(); }
}
