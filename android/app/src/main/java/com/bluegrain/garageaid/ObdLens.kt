package com.bluegrain.garageaid

internal enum class ObdLens(val label: String) {
    OVERVIEW("Overview"), FAULTS("Fault evidence"), SIGNALS("Signals"), READINESS("Readiness"),
    COMPARE("Compare readings"), COSTS("Running costs"), COVERAGE("Coverage")
}
