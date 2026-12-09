package com.bluegrain.garageaid;
import android.os.ParcelFileDescriptor;
import com.bluegrain.garageaid.IObdScriptCallback;
oneway interface IObdScriptRuntime {
    void start(in ParcelFileDescriptor payload, String sha256, long generation, IObdScriptCallback callback);
    void turn(long generation, String method, String input);
    void stop(long generation);
}
