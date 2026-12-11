package io.github.achakri.adar.contracts

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline
import kotlin.test.Test
import kotlin.test.assertFalse

@Serializable @JvmInline
private value class Password(@Classified(DataClassification.SECRET) val value: String)

@Serializable @Classified(DataClassification.SECRET)
private sealed class Credential {
    @Serializable data class Pin(val pin: String) : Credential()
}

@Serializable @JvmInline @Classified(DataClassification.SECRET)
private value class ApiToken(val value: String)

@Serializable private data class WithPassword(val password: Password)
@Serializable private data class WithCredential(val credential: Credential)
@Serializable private data class WithTokens(val byToken: Map<ApiToken, Int>)

class RedactionShapeTest {
    private fun <T> check(s: kotlinx.serialization.KSerializer<T>, v: T, secret: String) {
        val out = redact(ADARProtocol.json.encodeToJsonElement(s, v), s.descriptor, DataClassification.SENSITIVE).toString()
        assertFalse(secret in out, "secret kept: $out")
    }

    @Test fun annotationOnValueClassProperty() = check(WithPassword.serializer(), WithPassword(Password("hunter2")), "hunter2")
    @Test fun annotationOnSealedBase() = check(WithCredential.serializer(), WithCredential(Credential.Pin("4929")), "4929")
    @Test fun secretMapKeys() = check(WithTokens.serializer(), WithTokens(mapOf(ApiToken("sk-live-1") to 1)), "sk-live-1")
}
