package booking.platform.infrastructure.ktor

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.ZoneId

/** A time zone as its region id, so a model that holds one can be checked as a serializable class. */
object ZoneIdSerializer : KSerializer<ZoneId> {
    override val descriptor = PrimitiveSerialDescriptor("java.time.ZoneId", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ZoneId) = encoder.encodeString(value.id)

    override fun deserialize(decoder: Decoder): ZoneId = ZoneId.of(decoder.decodeString())
}
