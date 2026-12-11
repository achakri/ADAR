package io.github.achakri.adar.sample

import io.github.achakri.adar.capabilities.Capability
import io.github.achakri.adar.capabilities.CapabilityContext
import io.github.achakri.adar.capabilities.CapabilityDescriptor
import io.github.achakri.adar.capabilities.CapabilityProvider
import io.github.achakri.adar.capabilities.StreamCapability
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.CapabilityKey
import io.github.achakri.adar.contracts.CapabilityResult
import io.github.achakri.adar.contracts.SideEffect
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.math.absoluteValue

// ---- domain models ----

@Serializable
data class Money(val minorUnits: Long, val currency: String) {
    val formatted: String
        get() {
            val sign = if (minorUnits < 0) "-" else ""
            val absolute = minorUnits.absoluteValue
            return "$sign${absolute / 100}.${(absolute % 100).toString().padStart(2, '0')} $currency"
        }
}

@Serializable
data class AccountSummary(val id: String, val name: String)

@Serializable
data class AccountDetails(val id: String, val name: String, val balance: Money)

// ---- data layer: stands in for the app's real repository ----

class FakeAccountRepository(private val latencyMillis: Long = 300) {
    private val accounts = listOf(
        AccountDetails("acc-1", "Everyday", Money(125_050, "EUR")),
        AccountDetails("acc-2", "Savings", Money(980_000, "EUR")),
        AccountDetails("acc-error", "Broken account", Money(0, "EUR")),
    )
    private var reads = 0

    suspend fun list(): List<AccountSummary> {
        delay(latencyMillis)
        return accounts.map { AccountSummary(it.id, it.name) }
    }

    /** Each read adds a cent so a refresh is visible. Returns null for the account that always fails. */
    suspend fun details(id: String): AccountDetails? {
        delay(latencyMillis)
        if (id == "acc-error") return null
        val account = accounts.firstOrNull { it.id == id } ?: return null
        val interest = reads++
        return account.copy(balance = account.balance.copy(minorUnits = account.balance.minorUnits + interest))
    }
}

/** Stands in for a database query or socket: each emission is the whole recent list. */
fun recentActivity(accountId: String): Flow<List<String>> = flow {
    val entries = mutableListOf<String>()
    for (entry in listOf("Card payment", "Transfer received", "Direct debit")) {
        entries.add(0, entry)
        emit(entries.toList())
        delay(700)
    }
    awaitCancellation()
}

class ActivityStream : StreamCapability<String, List<String>> {
    override val descriptor = CapabilityDescriptor(AccountKeys.activity, "Recent activity, live", SideEffect.READ_ONLY)

    override fun open(input: String, context: CapabilityContext) =
        recentActivity(input).map { CapabilityResult.Success(it) }
}

// ---- capabilities: the only way ADAR reaches the domain ----

object AccountKeys {
    val list = CapabilityKey("account.list", Unit.serializer(), ListSerializer(AccountSummary.serializer()))
    val details = CapabilityKey("account.getDetails", String.serializer(), AccountDetails.serializer())
    val activity = CapabilityKey("account.activity", String.serializer(), ListSerializer(String.serializer()))
}

class AccountCapabilities(repository: FakeAccountRepository) : CapabilityProvider {
    override val capabilities: List<Capability<*, *>> = listOf(
        object : Capability<Unit, List<AccountSummary>> {
            override val descriptor = CapabilityDescriptor(
                AccountKeys.list, "List accounts", SideEffect.READ_ONLY,
            )

            override suspend fun execute(input: Unit, context: CapabilityContext) =
                CapabilityResult.Success(repository.list())
        },
        object : Capability<String, AccountDetails> {
            override val descriptor = CapabilityDescriptor(
                AccountKeys.details, "Read one account", SideEffect.READ_ONLY,
            )

            override fun validate(input: String) =
                if (input.isBlank()) listOf("account id is blank") else emptyList()

            override suspend fun execute(input: String, context: CapabilityContext): CapabilityResult<AccountDetails> =
                repository.details(input)?.let { CapabilityResult.Success(it) }
                    ?: CapabilityResult.Failure(
                        ADARError.CapabilityExecutionFailed(descriptor.id, "not_available", retryable = true),
                    )
        },
    )
}
