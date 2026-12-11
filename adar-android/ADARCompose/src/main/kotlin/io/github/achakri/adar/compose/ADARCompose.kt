package io.github.achakri.adar.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.achakri.adar.contracts.ADARAppEffect
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.BackStackEntry
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.runtime.ADARApplicationRuntime
import io.github.achakri.adar.runtime.ADARPlatformBridge
import io.github.achakri.adar.runtime.ADARScreen
import io.github.achakri.adar.runtime.ScreenDefinition
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

public val LocalADARRuntime: ProvidableCompositionLocal<ADARApplicationRuntime> =
    staticCompositionLocalOf { error("No ADARApplicationRuntime; wrap your UI in ADARNavHost") }

private class Registration<P, S : ADARScreenState, E : ADARScreenEvent>(
    private val definition: ScreenDefinition<P, S, E>,
    private val content: @Composable (ADARScreen<S, E>) -> Unit,
) {
    @Composable
    fun Render(runtime: ADARApplicationRuntime, instanceId: String) {
        // An entry can still be on screen (exit animation) after the runtime disposed it; keep the handle.
        val screen = remember(instanceId) { definition.attachOrNull(runtime, instanceId) } ?: return
        LifecycleStartEffect(instanceId) {
            screen.lifecycle(ScreenLifecycle.APPEAR)
            onStopOrDispose { screen.lifecycle(ScreenLifecycle.DISAPPEAR) }
        }
        content(screen)
    }
}

/** Maps each screen definition to the composable that renders it. */
public class ADARDestinations internal constructor() {
    private val registrations = mutableMapOf<String, Registration<*, *, *>>()

    public fun <P, S : ADARScreenState, E : ADARScreenEvent> screen(
        definition: ScreenDefinition<P, S, E>,
        content: @Composable (screen: ADARScreen<S, E>) -> Unit,
    ) {
        registrations[definition.screenId] = Registration(definition, content)
    }

    @Composable
    internal fun Render(runtime: ADARApplicationRuntime, entry: BackStackEntry) {
        val registration = checkNotNull(registrations[entry.destination.id]) {
            "No composable registered for destination '${entry.destination.id}'"
        }
        registration.Render(runtime, entry.instanceId)
    }
}

/** Renders the runtime-owned back stack. The UI requests pops; it never owns navigation state. */
@Composable
public fun ADARNavHost(
    runtime: ADARApplicationRuntime,
    modifier: Modifier = Modifier,
    destinations: ADARDestinations.() -> Unit,
) {
    val registry = ADARDestinations().apply(destinations)
    val bridge = remember(runtime) { ADARPlatformBridge(runtime) }
    val navigationFlow = remember(runtime) { runtime.applicationState.map { it.navigation }.distinctUntilChanged() }
    val navigation by navigationFlow.collectAsStateWithLifecycle(runtime.applicationState.value.navigation)
    if (navigation.backStack.isEmpty()) return

    CompositionLocalProvider(LocalADARRuntime provides runtime) {
        NavDisplay(
            backStack = navigation.backStack,
            modifier = modifier,
            onBack = { bridge.navigate(NavigationRequest.Pop) },
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
            entryProvider = { entry ->
                NavEntry(entry, contentKey = entry.instanceId) { registry.Render(runtime, it) }
            },
        )
    }
}

@Composable
public fun <P, S : ADARScreenState, E : ADARScreenEvent> rememberADARScreen(
    runtime: ADARApplicationRuntime,
    definition: ScreenDefinition<P, S, E>,
    instanceId: String,
): ADARScreen<S, E> = remember(instanceId) { definition.attach(runtime, instanceId) }

/** Collects a screen's one-off effects while the UI is at least started. */
@Composable
public fun ADAREffects(screen: ADARScreen<*, *>, onEffect: suspend (ADARAppEffect) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val handler by rememberUpdatedState(onEffect)
    LaunchedEffect(screen, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            screen.effects.collect { handler(it) }
        }
    }
}
