package com.bluegrain.garageaid

/** Suggestions use common English names; a user can enter their own short name. */
object AssistantName {
    const val DEFAULT = "Garage Aid"
    const val MAX_LENGTH = 24
    val suggestions = listOf("Bob", "Sam", "Max", "Jack")
    val choices = listOf(DEFAULT) + suggestions
    val reservedWords = setOf("no", "not", "never", "dont", "don", "can", "cannot", "if", "say", "said", "do")
    fun normalize(name: String) = name.trim().replace(Regex("\\s+"), " ")
    fun valid(name: String): Boolean {
        val normalized = normalize(name)
        return normalized.length in 2..MAX_LENGTH && Regex("[A-Za-z]+(?: [A-Za-z]+)?").matches(normalized) &&
            normalized.lowercase(java.util.Locale.ROOT).split(' ').none { it in reservedWords }
    }
}
