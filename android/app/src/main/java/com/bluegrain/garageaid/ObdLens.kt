package com.bluegrain.garageaid



internal enum class ObdLens(val label: String) {
    OVERVIEW("Overview"), FAULTS("Fault evidence"), SIGNALS("Signals"), READINESS("Readiness"),
    COMPARE("Repair comparison"), COSTS("Running costs"), COVERAGE("Coverage")
}

/** A profile supplies optional context for the next session, never adapter access. */
