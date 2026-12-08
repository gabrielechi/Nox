package com.gabrielechi.nox.core.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * JSON as written by System.Text.Json in the server and the desktop clients: camelCase names (declared on the
 * models), byte arrays as standard Base64, Guid as "D" text, dates in ISO 8601. Unknown fields are ignored, as
 * .NET does.
 */
val NoxJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
    isLenient = false
    coerceInputValues = true
}

/** Like [NoxJson], but properties left at their default value are omitted (fields .NET writes only when set). */
val NoxJsonSparse: Json = Json(NoxJson) { encodeDefaults = false }

object Base64Serializer : KSerializer<ByteArray> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("nox.Base64", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ByteArray) =
        encoder.encodeString(Base64.getEncoder().encodeToString(value))

    override fun deserialize(decoder: Decoder): ByteArray = Base64.getDecoder().decode(decoder.decodeString())
}

object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("nox.Guid", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): UUID = parseGuid(decoder.decodeString())
}

/**
 * DateTime / DateTimeOffset of .NET. Written in UTC with millisecond precision ("2026-11-08T18:30:05.123Z").
 * Read leniently: up to seven fractional digits, an offset or none (taken as UTC, like a DateTime of kind Utc).
 */
object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("nox.DateTime", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(formatInstant(value))
    override fun deserialize(decoder: Decoder): Instant = parseInstant(decoder.decodeString())
}

fun formatInstant(value: Instant): String = value.truncatedTo(ChronoUnit.MILLIS).toString()

fun parseInstant(text: String): Instant {
    val trimmed = text.trim()
    return try {
        OffsetDateTime.parse(trimmed).toInstant()
    } catch (_: DateTimeParseException) {
        LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC)
    }
}

/** Guid in any of the common .NET text forms: "D" (dashes), "N" (32 digits) or "B" (braces). */
fun parseGuid(text: String): UUID {
    val trimmed = text.trim().removePrefix("{").removeSuffix("}")
    return if (trimmed.length == 32 && '-' !in trimmed) {
        UUID.fromString(
            "${trimmed.substring(0, 8)}-${trimmed.substring(8, 12)}-${trimmed.substring(12, 16)}-" +
                "${trimmed.substring(16, 20)}-${trimmed.substring(20)}",
        )
    } else {
        UUID.fromString(trimmed)
    }
}

/** Guid.ToString("N"): 32 lowercase hex digits, used in the HKDF labels of file keys. */
fun UUID.toNString(): String = toString().replace("-", "")

val EMPTY_GUID: UUID = UUID(0, 0)
