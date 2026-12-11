package io.github.achakri.adar.sample.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.sample.AccountEvent
import io.github.achakri.adar.sample.AccountState
import io.github.achakri.adar.sample.HomeEvent
import io.github.achakri.adar.sample.HomeState

internal val page = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)

@Composable
fun HomeRoute(screen: ADARScreen<HomeState, HomeEvent>) {
    val state by screen.state.collectAsStateWithLifecycle()

    Column(page, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Accounts", style = MaterialTheme.typography.headlineMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { screen.send(HomeEvent.NewPayment) }) { Text("New payment") }
            TextButton(onClick = { screen.send(HomeEvent.OpenProfile) }) { Text("Profile") }
            TextButton(onClick = { screen.send(HomeEvent.SignOut) }) { Text("Sign out") }
        }
        TextButton(onClick = { screen.send(HomeEvent.OpenAssistant) }) { Text("Assistant") }
        if (state.isLoading) CircularProgressIndicator(Modifier.testTag("loading"))
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            Button(onClick = { screen.send(HomeEvent.Retry) }) { Text("Retry") }
        }
        LazyColumn {
            items(state.accounts, key = { it.id }) { account ->
                ListItem(
                    headlineContent = { Text(account.name) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("account-${account.id}")
                        .clickable { screen.send(HomeEvent.Open(account.id)) },
                )
            }
        }
    }
}

@Composable
fun AccountRoute(screen: ADARScreen<AccountState, AccountEvent>) {
    val state by screen.state.collectAsStateWithLifecycle()

    Column(page, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(state.name.orEmpty(), style = MaterialTheme.typography.headlineMedium)
        Text(
            state.balance?.formatted.orEmpty(),
            Modifier.testTag("balance"),
            style = MaterialTheme.typography.displaySmall,
        )
        if (state.isLoading) CircularProgressIndicator(Modifier.testTag("loading"))
        state.error?.let { Text(it, Modifier.testTag("error"), color = MaterialTheme.colorScheme.error) }
        Button(onClick = { screen.send(AccountEvent.Refresh) }) { Text("Refresh") }
        state.activity.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
