package io.github.achakri.adar.sample.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.sample.AssistantEvent
import io.github.achakri.adar.sample.AssistantState

/** The UI knows nothing about models: it sends an event and renders state like any other screen. */
@Composable
fun AssistantRoute(screen: ADARScreen<AssistantState, AssistantEvent>) {
    val state by screen.state.collectAsStateWithLifecycle()
    var question by rememberSaveable { mutableStateOf("") }

    Column(page, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Assistant", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(question, { question = it }, label = { Text("Ask") }, modifier = Modifier.testTag("question"))
        Button(
            onClick = { screen.send(AssistantEvent.Ask(question)) },
            enabled = !state.thinking,
            modifier = Modifier.testTag("ask"),
        ) { Text("Send") }
        if (state.thinking) CircularProgressIndicator(Modifier.testTag("loading"))
        state.reply?.let { Text(it, Modifier.testTag("reply")) }
        state.transactions.forEach { Text("${it.label}  ${it.amount.formatted}") }
    }
}
