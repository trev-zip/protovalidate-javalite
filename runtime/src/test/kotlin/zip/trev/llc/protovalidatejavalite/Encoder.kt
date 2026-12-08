package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.ByteString
import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayOutputStream

/** Hand-encodes a protobuf message, field by field, so that tests don't depend on generated classes. */
class Encoder {
    private val buffer = ByteArrayOutputStream()
    private val out = CodedOutputStream.newInstance(buffer)

    fun string(
        number: Int,
        value: String,
    ) = apply { out.writeString(number, value) }

    fun bytes(
        number: Int,
        value: ByteArray,
    ) = apply { out.writeByteArray(number, value) }

    fun int32(
        number: Int,
        value: Int,
    ) = apply { out.writeInt32(number, value) }

    fun int64(
        number: Int,
        value: Long,
    ) = apply { out.writeInt64(number, value) }

    fun bool(
        number: Int,
        value: Boolean,
    ) = apply { out.writeBool(number, value) }

    /** A nested message, built by [block]. */
    fun message(
        number: Int,
        block: Encoder.() -> Unit,
    ) = apply { out.writeByteArray(number, encode(block)) }

    /** A packed repeated varint field. */
    fun packedInt32s(
        number: Int,
        vararg values: Int,
    ) = apply {
        val packed = ByteArrayOutputStream()
        val packedOut = CodedOutputStream.newInstance(packed)
        values.forEach { packedOut.writeInt32NoTag(it) }
        packedOut.flush()
        out.writeByteArray(number, packed.toByteArray())
    }

    fun toByteArray(): ByteArray {
        out.flush()
        return buffer.toByteArray()
    }

    companion object {
        fun encode(block: Encoder.() -> Unit): ByteArray = Encoder().apply(block).toByteArray()

        /** A `google.protobuf.Any` of [typeUrl]. */
        fun Encoder.any(
            number: Int,
            typeUrl: String,
        ) = message(number) { string(1, typeUrl) }

        fun byteString(block: Encoder.() -> Unit): ByteString = ByteString.copyFrom(encode(block))
    }
}
