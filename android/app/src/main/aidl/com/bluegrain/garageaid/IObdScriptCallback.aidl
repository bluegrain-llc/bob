package com.bluegrain.garageaid;
oneway interface IObdScriptCallback {
    void onActions(long generation, String actions);
    void onFailure(long generation, String reason);
}
