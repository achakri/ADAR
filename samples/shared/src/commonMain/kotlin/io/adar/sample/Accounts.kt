package io.adar.sample

import io.adar.capabilities.Capability
import io.adar.capabilities.CapabilityContext
import io.adar.capabilities.CapabilityDescriptor
import io.adar.capabilities.CapabilityProvider
import io.adar.contracts.ADARError
import io.adar.contracts.AccessRequirement
import io.adar.contracts.CapabilityKey
import io.adar.contracts.CapabilityResult
import io.adar.contracts.SideEffect
import kotlinx.coroutines.delay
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

// ---- capabilities: the only way ADAR reaches the domain ----

object AccountKeys {
    val list = CapabilityKey("account.list", Unit.serializer(), ListSerializer(AccountSummary.serializer()))
    val details = CapabilityKey("account.getDetails", String.serializer(), AccountDetails.serializer())
}

class AccountCapabilities(repository: FakeAccountRepository) : CapabilityProvider {
    override val capabilities: List<Capability<*, *>> = listOf(
        // The sample has no login yet, so access is explicitly opened (descriptors default to authenticated).
        object : Capability<Unit, List<AccountSummary>> {
            override val descriptor = CapabilityDescriptor(
                AccountKeys.list, "List accounts", SideEffect.READ_ONLY, access = AccessRequirement.None,
            )

            override suspend fun execute(input: Unit, context: CapabilityContext) =
                CapabilityResult.Success(repository.list())
        },
        object : Capability<String, AccountDetails> {
            override val descriptor = CapabilityDescriptor(
                AccountKeys.details, "Read one account", SideEffect.READ_ONLY, access = AccessRequirement.None,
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
