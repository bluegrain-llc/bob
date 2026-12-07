package com.bluegrain.garageaid

/** These names use words in the offline English vocabulary. */
object AssistantName {
    const val DEFAULT = "Garage Aid"
    val choices = listOf(DEFAULT, "Max", "Sam", "Jack", "Bob")
    fun valid(name: String) = name in choices
}
