package io.github.achakri.adar.sample.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.achakri.adar.compose.ADAREffects
import io.github.achakri.adar.contracts.ADARBuiltInEffect
import io.github.achakri.adar.runtime.ADARPlatformBridge
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.sample.LoginEvent
import io.github.achakri.adar.sample.LoginState
import io.github.achakri.adar.sample.PaymentEvent
import io.github.achakri.adar.sample.PaymentState
import io.github.achakri.adar.sample.ProfileEvent
import io.github.achakri.adar.sample.ProfileState

@Composable
fun LoginRoute(screen: ADARScreen<LoginState, LoginEvent>) {
    val state by screen.state.collectAsStateWithLifecycle()

    Column(page, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("ADAR Sample", style = MaterialTheme.typography.headlineMedium)
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = { screen.send(LoginEvent.SignIn) }, enabled = !state.busy) { Text("Sign in") }
    }
}

@Composable
fun PaymentRoute(screen: ADARScreen<PaymentState, PaymentEvent>, bridge: ADARPlatformBridge) {
    val state by screen.state.collectAsStateWithLifecycle()
    // Text fields keep their own text: a round trip through the runtime would move the cursor.
    var amount by rememberSaveable { mutableStateOf(screen.currentState.amountText) }
    // Saveable so that an open dialog survives rotation.
    var confirmationId by rememberSaveable { mutableStateOf<String?>(null) }
    var summary by rememberSaveable { mutableStateOf("") }

    ADAREffects(screen) { effect ->
        if (effect is ADARBuiltInEffect.ConfirmationRequired) {
            confirmationId = effect.confirmationId
            summary = effect.summary
        }
    }

    Column(page, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("New payment", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(
            value = amount,
            onValueChange = {
                amount = it
                screen.send(PaymentEvent.AmountChanged(it))
            },
            enabled = state.canEdit,
            label = { Text("Amount (EUR)") },
            modifier = Modifier.testTag("amount"),
        )
        if (state.busy) CircularProgressIndicator(Modifier.testTag("loading"))
        state.message?.let { Text(it, Modifier.testTag("message")) }
        Button(onClick = { screen.send(PaymentEvent.Pay) }, enabled = state.canPay, modifier = Modifier.testTag("pay")) {
            Text("Pay")
        }
    }

    confirmationId?.let { id ->
        fun answer(approved: Boolean) {
            confirmationId = null
            bridge.resolveConfirmation(id, approved)
        }
        AlertDialog(
            onDismissRequest = { answer(false) },
            title = { Text("Confirm payment") },
            text = { Text(summary) },
            confirmButton = { TextButton(onClick = { answer(true) }) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = { answer(false) }) { Text("Cancel") } },
        )
    }
}

@Composable
fun ProfileRoute(screen: ADARScreen<ProfileState, ProfileEvent>) {
    val state by screen.state.collectAsStateWithLifecycle()
    var address by rememberSaveable(state.address) { mutableStateOf(state.address.orEmpty()) }

    Column(page, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Profile", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(address, { address = it }, label = { Text("Address") }, modifier = Modifier.testTag("address"))
        state.message?.let { Text(it, Modifier.testTag("message")) }
        Button(onClick = { screen.send(ProfileEvent.Save(address)) }, enabled = !state.busy) { Text("Save") }
    }
}
