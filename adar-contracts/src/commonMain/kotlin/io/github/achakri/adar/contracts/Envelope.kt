package io.github.achakri.adar.contracts

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** The wire format: envelope version and the strict JSON configuration. */
public object ADARProtocol {
    public const val ENVELOPE_VERSION: Int = 1

    /** Strict codec used at every ADAR boundary; decoding doubles as schema validation (ADR-0001). */
    public val json: Json = Json {
        ignoreUnknownKeys = false
        explicitNulls = false
        encodeDefaults = true
        classDiscriminator = "type"
        isLenient = false
        allowSpecialFloatingPointValues = false
    }
}

/** An event in transit, with its identity, destination screen, schema version and JSON payload. */
@Serializable
public data class ADAREventEnvelope(
    val eventId: String,
    val correlationId: String,
    /** Epoch millis from [ADARClock]. */
    val timestamp: Long,
    val source: EventSource,
    /** Target screen instance id; null targets the application lane. */
    val route: String?,
    /** Stable serial name of the concrete event. */
    val eventType: String,
    val payload: JsonElement,
    val schemaVersion: Int,
)

/** What produced an event. */
@Serializable
public enum class EventSource { USER_INTERACTION, SYSTEM, NAVIGATION, CAPABILITY_RESULT, LIFECYCLE }

/** Event types handled by the runtime itself. */
public object ADAREventTypes {
    public const val APP_LIFECYCLE: String = "adar.app.lifecycle"
    public const val SCREEN_LIFECYCLE: String = "adar.screen.lifecycle"
    public const val NAVIGATION_REQUEST: String = "adar.navigation.request"
    public const val CONNECTIVITY: String = "adar.app.connectivity"
}

/** Whether the application is in front of the user. */
@Serializable
public enum class AppLifecycle { STARTING, FOREGROUND, BACKGROUND, SHUTDOWN }

/** A screen appearing or disappearing, reported by the UI. */
@Serializable
public enum class ScreenLifecycle { APPEAR, DISAPPEAR }

/** Network state reported by the host. The cloud is used only when [ONLINE]. */
@Serializable
public enum class Connectivity { UNKNOWN, ONLINE, OFFLINE }
