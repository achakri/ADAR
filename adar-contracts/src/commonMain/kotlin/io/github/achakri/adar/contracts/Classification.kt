package io.github.achakri.adar.contracts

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

/** How sensitive a value is, from least to most. [SECRET] never leaves the application's own code. */
@Serializable
public enum class DataClassification { PUBLIC, INTERNAL, PERSONAL, SENSITIVE, SECRET }

/** Marks how sensitive a property or type is. Unmarked data counts as personal. */
@OptIn(ExperimentalSerializationApi::class)
@SerialInfo
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.CLASS)
public annotation class Classified(val level: DataClassification)

/**
 * Removes every value classified above [max]. A property's level is its own annotation, else its
 * class's, else [default]. A value that belongs to no property, such as a bare string or the keys of a
 * map, has its type's level, else [default]. A type annotated more strictly than the property holding
 * it keeps its own level. SECRET is always removed. Shapes that cannot be inspected are dropped.
 *
 * An annotation on an intermediate class of a sealed hierarchy cannot be seen: annotate the base or
 * the concrete subclass.
 */
public fun redact(
    element: JsonElement,
    schema: SerialDescriptor,
    max: DataClassification,
    default: DataClassification = DataClassification.PERSONAL,
): JsonElement = redactValue(element, schema, max, default, inProperty = false)

@OptIn(ExperimentalSerializationApi::class)
private fun redactValue(
    element: JsonElement,
    schema: SerialDescriptor,
    max: DataClassification,
    default: DataClassification,
    inProperty: Boolean,
): JsonElement {
    if (element is JsonNull) return element
    val structured = schema.kind == StructureKind.CLASS || schema.kind == StructureKind.OBJECT ||
        schema.kind == PolymorphicKind.SEALED
    // A class annotation sets the default for its fields; on any other type it classifies the value.
    if (!structured || schema.isInline) {
        val own = schema.annotations.classification()
        if (own != null && hidden(own, max)) return JsonNull
    }
    if (schema.isInline) {
        // The annotation may sit on the wrapped property instead of the class.
        val wrapped = schema.getElementAnnotations(0).classification()
        if (wrapped != null && hidden(wrapped, max)) return JsonNull
        return redactValue(element, schema.getElementDescriptor(0), max, default, inProperty)
    }
    // Nothing above has classified a bare value or map keys.
    val unclassified = !inProperty && schema.annotations.classification() == null && hidden(default, max)
    return when (schema.kind) {
        is PrimitiveKind, SerialKind.ENUM -> if (unclassified) JsonNull else element as? JsonPrimitive ?: JsonNull
        StructureKind.LIST -> (element as? JsonArray)?.let { array ->
            JsonArray(array.map { redactValue(it, schema.getElementDescriptor(0), max, default, inProperty) })
        } ?: JsonNull
        StructureKind.MAP -> (element as? JsonObject)?.takeUnless {
            (!inProperty && hidden(default, max)) || typeHidden(schema.getElementDescriptor(0), max)
        }?.let { map ->
            JsonObject(map.mapValues { redactValue(it.value, schema.getElementDescriptor(1), max, default, inProperty) })
        } ?: JsonNull
        StructureKind.CLASS, StructureKind.OBJECT ->
            (element as? JsonObject)?.let { redactObject(it, schema, max, default) } ?: JsonNull
        PolymorphicKind.SEALED -> {
            val value = element as? JsonObject ?: return JsonNull
            val type = value["type"] as? JsonPrimitive ?: return JsonNull
            val subtype = schema.getElementDescriptor(1).elementDescriptors
                .firstOrNull { it.serialName == type.content } ?: return JsonNull
            val base = schema.annotations.classification()
            JsonObject(mapOf("type" to type) + redactObject(value, subtype, max, default, base))
        }
        else -> JsonNull
    }
}

private fun hidden(level: DataClassification, max: DataClassification) =
    level == DataClassification.SECRET || level > max

/** Whether a type's own annotations, or those of what a value class wraps, forbid showing it. */
@OptIn(ExperimentalSerializationApi::class)
private fun typeHidden(schema: SerialDescriptor, max: DataClassification): Boolean {
    val own = schema.annotations.classification()
    if (own != null && hidden(own, max)) return true
    if (!schema.isInline) return false
    val wrapped = schema.getElementAnnotations(0).classification()
    return (wrapped != null && hidden(wrapped, max)) || typeHidden(schema.getElementDescriptor(0), max)
}

@OptIn(ExperimentalSerializationApi::class)
private fun redactObject(
    value: JsonObject,
    schema: SerialDescriptor,
    max: DataClassification,
    default: DataClassification,
    inherited: DataClassification? = null,
): JsonObject {
    // A sealed base's level applies to its subclasses; the stricter of the two wins.
    val classLevel = listOfNotNull(inherited, schema.annotations.classification()).maxOrNull()
    val kept = LinkedHashMap<String, JsonElement>()
    for (index in 0 until schema.elementsCount) {
        val name = schema.getElementName(index)
        val child = value[name] ?: continue
        val level = schema.getElementAnnotations(index).classification() ?: classLevel ?: default
        if (hidden(level, max)) continue
        val cleaned = redactValue(child, schema.getElementDescriptor(index), max, default, inProperty = true)
        // Leave the property out altogether when its type's level removed it.
        if (cleaned !is JsonNull || child is JsonNull) kept[name] = cleaned
    }
    return JsonObject(kept)
}

private fun List<Annotation>.classification(): DataClassification? =
    filterIsInstance<Classified>().firstOrNull()?.level
