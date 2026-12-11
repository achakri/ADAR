package io.github.achakri.adar.inference

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The subset of JSON Schema that model output constraints need. */
@OptIn(ExperimentalSerializationApi::class)
public fun SerialDescriptor.toJsonSchema(): JsonObject {
    if (isInline) return getElementDescriptor(0).toJsonSchema()
    fun type(name: String) = buildJsonObject { put("type", name) }
    return when (kind) {
        PrimitiveKind.BOOLEAN -> type("boolean")
        PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG -> type("integer")
        PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> type("number")
        PrimitiveKind.CHAR, PrimitiveKind.STRING -> type("string")
        SerialKind.ENUM -> buildJsonObject {
            put("type", "string")
            put("enum", buildJsonArray { elementNames.forEach { add(it) } })
        }
        StructureKind.LIST -> buildJsonObject {
            put("type", "array")
            put("items", getElementDescriptor(0).toJsonSchema())
        }
        StructureKind.CLASS, StructureKind.OBJECT -> objectSchema(this, discriminator = null)
        PolymorphicKind.SEALED -> buildJsonObject {
            put(
                "oneOf",
                buildJsonArray {
                    getElementDescriptor(1).elementDescriptors.forEach { add(objectSchema(it, it.serialName)) }
                },
            )
        }
        else -> type("object")
    }
}

@OptIn(ExperimentalSerializationApi::class)
private fun objectSchema(descriptor: SerialDescriptor, discriminator: String?): JsonObject = buildJsonObject {
    put("type", "object")
    put(
        "properties",
        buildJsonObject {
            if (discriminator != null) put("type", buildJsonObject { put("const", discriminator) })
            for (i in 0 until descriptor.elementsCount) {
                put(descriptor.getElementName(i), descriptor.getElementDescriptor(i).toJsonSchema())
            }
        },
    )
    put(
        "required",
        buildJsonArray {
            if (discriminator != null) add(JsonPrimitive("type"))
            for (i in 0 until descriptor.elementsCount) {
                if (!descriptor.isElementOptional(i) && !descriptor.getElementDescriptor(i).isNullable) {
                    add(descriptor.getElementName(i))
                }
            }
        },
    )
    put("additionalProperties", false)
}
