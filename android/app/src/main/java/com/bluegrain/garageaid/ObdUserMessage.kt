package com.bluegrain.garageaid

internal fun Exception.obdMessage(fallback: String): String =
    if (this is ObdTransportException) message ?: fallback else userMessage(fallback)
