package io.adar.contracts

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
public enum class DataClassification { PUBLIC, INTERNAL, PERSONAL, SENSITIVE, SECRET }

@OptIn(ExperimentalSerializationApi::class)
@SerialInfo
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.CLASS)
public annotation class Classified(val level: DataClassification)

/**
 * Removes every property classified above [max]. A property's level is its own annotation, else its
 * class's, else [default]. SECRET is always removed. Shapes that cannot be inspected are dropped.
 */
@OptIn(ExperimentalSerializationApi::class)
public fun redact(
    element: JsonElement,
    schema: SerialDescriptor,
    max: DataClassification,
    default: DataClassification = DataClassification.PERSONAL,
): JsonElement {
    if (element is JsonNull) return element
    if (schema.isInline) return redact(element, schema.getElementDescriptor(0), max, default)
    return when (schema.kind) {
        is PrimitiveKind, SerialKind.ENUM -> element as? JsonPrimitive ?: JsonNull
        StructureKind.LIST -> (element as? JsonArray)
            ?.let { array -> JsonArray(array.map { redact(it, schema.getElementDescriptor(0), max, default) }) }
            ?: JsonNull
        StructureKind.MAP -> (element as? JsonObject)
            ?.let { map -> JsonObject(map.mapValues { redact(it.value, schema.getElementDescriptor(1), max, default) }) }
            ?: JsonNull
        StructureKind.CLASS, StructureKind.OBJECT ->
            (element as? JsonObject)?.let { redactObject(it, schema, max, default) } ?: JsonNull
        PolymorphicKind.SEALED -> {
            val value = element as? JsonObject ?: return JsonNull
            val type = value["type"] as? JsonPrimitive ?: return JsonNull
            val subtype = schema.getElementDescriptor(1).elementDescriptors
                .firstOrNull { it.serialName == type.content } ?: return JsonNull
            JsonObject(mapOf("type" to type) + redactObject(value, subtype, max, default))
        }
        else -> JsonNull
    }
}

@OptIn(ExperimentalSerializationApi::class)
private fun redactObject(
    value: JsonObject,
    schema: SerialDescriptor,
    max: DataClassification,
    default: DataClassification,
): JsonObject {
    val classLevel = schema.annotations.classification()
    val kept = LinkedHashMap<String, JsonElement>()
    for (index in 0 until schema.elementsCount) {
        val name = schema.getElementName(index)
        val child = value[name] ?: continue
        val level = schema.getElementAnnotations(index).classification() ?: classLevel ?: default
        if (level == DataClassification.SECRET || level > max) continue
        kept[name] = redact(child, schema.getElementDescriptor(index), max, default)
    }
    return JsonObject(kept)
}

private fun List<Annotation>.classification(): DataClassification? =
    filterIsInstance<Classified>().firstOrNull()?.level
