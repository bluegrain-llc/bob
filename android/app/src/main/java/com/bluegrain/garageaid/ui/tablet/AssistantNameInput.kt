package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun AssistantNameInput(value: String, onChange: (String) -> Unit, enabled: Boolean = true) {
    val keyboard = LocalSoftwareKeyboardController.current
    val valid = AssistantName.valid(value)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("You’ll say this name before voice commands. One or two syllables are quicker to say and easier to repeat while you work.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(value, { onChange(it.take(80)) }, enabled = enabled, singleLine = true,
            label = { Text("Helper name") }, placeholder = { Text("Enter your own name, e.g. Bob") },
            supportingText = { Text(if (value.isNotEmpty() && !valid) "Use one or two words, 2–24 characters, with English letters. Avoid command words such as ‘no’ or ‘not’." else "Use one or two words, 2–24 characters, with English letters.") },
            isError = value.isNotEmpty() && !valid, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }))
        Text("Need an idea?", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistantName.suggestions.forEach { name ->
                FilterChip(AssistantName.normalize(value).equals(name, ignoreCase = true), { onChange(name) }, enabled = enabled, label = { Text(name) })
            }
        }
        if (valid) Text("Say: ${AssistantName.normalize(value)}, wake up.", style = MaterialTheme.typography.titleMedium)
        Text("Common English names work best with local voice. For an unusual spelling, you can also wake the helper with the microphone button.", style = MaterialTheme.typography.bodySmall)
    }
}
