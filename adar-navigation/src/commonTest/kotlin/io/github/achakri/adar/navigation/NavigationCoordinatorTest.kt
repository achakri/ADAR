package io.github.achakri.adar.navigation

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.DenialReason
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.DestinationKey
import io.github.achakri.adar.contracts.IdGenerator
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.contracts.NavigationState
import io.github.achakri.adar.contracts.invoke
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class NavigationCoordinatorTest {
    private val home = DestinationKey("home", Unit.serializer())
    private val item = DestinationKey("item", Int.serializer())
    private val locked = DestinationKey("locked", Unit.serializer())
    private var next = 0
    private val coordinator = NavigationCoordinator(
        listOf(DestinationSpec(home), DestinationSpec(item), DestinationSpec(locked)),
        listOf(
            NavigationGuard { spec, _, _ ->
                if (spec.key.id == "locked") ADARError.UnauthorizedOperation("locked", DenialReason.NOT_AUTHENTICATED) else null
            },
        ),
        IdGenerator { "n${++next}" },
    )
    private val session = ADARSession.Anonymous()

    private fun apply(state: NavigationState, request: NavigationRequest) =
        coordinator.reduce(state, request, NavigationOrigin.USER, session)

    private fun accept(state: NavigationState, request: NavigationRequest) =
        assertIs<NavigationOutcome.Accepted>(apply(state, request)).state

    private fun NavigationState.ids() = backStack.map { it.instanceId }

    @Test
    fun everyRequestTypeUpdatesTheStack() {
        var state = accept(NavigationState(emptyList()), NavigationRequest.Push(home()))
        state = accept(state, NavigationRequest.Push(item(1)))
        state = accept(state, NavigationRequest.Push(item(2)))
        assertEquals(listOf("n1", "n2", "n3"), state.ids())
        state = accept(state, NavigationRequest.Replace(item(3)))
        assertEquals(listOf("n1", "n2", "n4"), state.ids())
        state = accept(state, NavigationRequest.Pop)
        assertEquals(listOf("n1", "n2"), state.ids())
        state = accept(state, NavigationRequest.PopTo("n1"))
        assertEquals(listOf("n1"), state.ids())
        state = accept(state, NavigationRequest.ResetTo(item(4)))
        assertEquals(listOf("n5"), state.ids())
    }

    @Test
    fun invalidRequestsAreRejected() {
        val root = accept(NavigationState(emptyList()), NavigationRequest.Push(home()))
        val rejected = listOf(
            NavigationRequest.Pop,
            NavigationRequest.PopTo("missing"),
            NavigationRequest.PopTo("n1", inclusive = true),
            NavigationRequest.Push(Destination("unknown", JsonPrimitive(1))),
            NavigationRequest.Push(Destination("item", JsonPrimitive("not a number"))),
            NavigationRequest.Push(locked()),
        )
        rejected.forEach { assertIs<NavigationOutcome.Rejected>(apply(root, it), it.toString()) }
    }
}
