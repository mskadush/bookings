package booking.platform.infrastructure.ktor

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.LocalTime
import java.time.format.DateTimeParseException

/** A wall-clock time as ISO text, `HH:mm` on the wire; a bad value is a 400 before any service runs. */
object LocalTimeSerializer : KSerializer<LocalTime> {
    override val descriptor = PrimitiveSerialDescriptor("java.time.LocalTime", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: LocalTime) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): LocalTime = try {
        LocalTime.parse(decoder.decodeString())
    } catch (ex: DateTimeParseException) {
        throw SerializationException("Not an ISO-8601 time", ex)
    }
}
