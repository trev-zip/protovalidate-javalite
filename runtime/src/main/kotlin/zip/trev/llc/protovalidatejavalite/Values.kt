package zip.trev.llc.protovalidatejavalite

import com.google.common.primitives.UnsignedLong
import com.google.protobuf.ByteString
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto.Type
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.ListValue
import com.google.protobuf.MessageLite
import com.google.protobuf.Struct
import dev.cel.common.values.CelByteString
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import com.google.protobuf.Any as AnyMessage
import com.google.protobuf.Value as JsonValue

/** The wire type that a field of [type] is encoded with, unpacked. */
internal fun wireTypeOf(type: Type): Int =
    when (type) {
        Type.TYPE_DOUBLE, Type.TYPE_FIXED64, Type.TYPE_SFIXED64 -> WIRE_FIXED64
        Type.TYPE_FLOAT, Type.TYPE_FIXED32, Type.TYPE_SFIXED32 -> WIRE_FIXED32
        Type.TYPE_STRING, Type.TYPE_BYTES, Type.TYPE_MESSAGE -> WIRE_LEN
        Type.TYPE_GROUP -> WIRE_START_GROUP
        else -> WIRE_VARINT
    }

/** Whether a repeated field of [type] may be packed. */
internal fun isPackable(type: Type): Boolean =
    when (type) {
        Type.TYPE_STRING, Type.TYPE_BYTES, Type.TYPE_MESSAGE, Type.TYPE_GROUP -> false
        else -> true
    }

/** A varint or fixed-width value of a field of [type], as CEL has it. */
internal fun scalar(
    type: Type,
    raw: Long,
): Any =
    when (type) {
        Type.TYPE_INT64, Type.TYPE_SFIXED64 -> {
            raw
        }

        Type.TYPE_INT32, Type.TYPE_ENUM, Type.TYPE_SFIXED32 -> {
            raw.toInt().toLong()
        }

        Type.TYPE_SINT32 -> {
            val n = raw.toInt()
            ((n ushr 1) xor -(n and 1)).toLong()
        }

        Type.TYPE_SINT64 -> {
            (raw ushr 1) xor -(raw and 1)
        }

        Type.TYPE_UINT64, Type.TYPE_FIXED64 -> {
            UnsignedLong.fromLongBits(raw)
        }

        Type.TYPE_UINT32, Type.TYPE_FIXED32 -> {
            UnsignedLong.fromLongBits(raw and 0xffffffffL)
        }

        Type.TYPE_BOOL -> {
            raw != 0L
        }

        Type.TYPE_FLOAT -> {
            java.lang.Float
                .intBitsToFloat(raw.toInt())
                .toDouble()
        }

        Type.TYPE_DOUBLE -> {
            java.lang.Double.longBitsToDouble(raw)
        }

        else -> {
            throw IllegalArgumentException("$type is not a scalar type")
        }
    }

/** The value of occurrence [i] of a field of [type], which is not a message. */
internal fun decode(
    type: Type,
    index: WireIndex,
    i: Int,
): Any =
    when (type) {
        Type.TYPE_STRING -> index.slice(i).toStringUtf8()
        Type.TYPE_BYTES -> CelByteString.of(index.slice(i).toByteArray())
        else -> scalar(type, index.raw(i))
    }

/** What a field of [type] holds when it is unset, with [enumZero] the number of its enum's first value. */
internal fun zeroOf(
    type: Type,
    enumZero: Int,
    typeName: String,
): Any =
    when (type) {
        Type.TYPE_STRING -> ""
        Type.TYPE_BYTES -> CelByteString.EMPTY
        Type.TYPE_BOOL -> false
        Type.TYPE_FLOAT, Type.TYPE_DOUBLE -> 0.0
        Type.TYPE_UINT32, Type.TYPE_UINT64, Type.TYPE_FIXED32, Type.TYPE_FIXED64 -> UnsignedLong.ZERO
        Type.TYPE_ENUM -> enumZero.toLong()
        Type.TYPE_MESSAGE, Type.TYPE_GROUP -> messageValue(ByteString.EMPTY, typeName)
        else -> 0L
    }

/** Whether [value] is the zero value of its type, with [enumZero] the number of its enum's first value. */
internal fun isZero(
    value: Any,
    enumZero: Int,
): Boolean =
    when (value) {
        is Long -> value == enumZero.toLong()
        is UnsignedLong -> value == UnsignedLong.ZERO
        is Double -> java.lang.Double.doubleToRawLongBits(value) == 0L
        is Boolean -> !value
        is String -> value.isEmpty()
        is CelByteString -> value.isEmpty
        is Duration -> value.isZero
        is Instant -> value == Instant.EPOCH
        is EncodedMessage -> value.toByteString().isEmpty
        is MessageLite -> value.serializedSize == 0
        else -> false
    }

private val WRAPPER_TYPES =
    mapOf(
        "google.protobuf.BoolValue" to Type.TYPE_BOOL,
        "google.protobuf.BytesValue" to Type.TYPE_BYTES,
        "google.protobuf.DoubleValue" to Type.TYPE_DOUBLE,
        "google.protobuf.FloatValue" to Type.TYPE_FLOAT,
        "google.protobuf.Int32Value" to Type.TYPE_INT32,
        "google.protobuf.Int64Value" to Type.TYPE_INT64,
        "google.protobuf.StringValue" to Type.TYPE_STRING,
        "google.protobuf.UInt32Value" to Type.TYPE_UINT32,
        "google.protobuf.UInt64Value" to Type.TYPE_UINT64,
    )

/**
 * A message of type [typeName], encoded as [bytes], as CEL has it: a duration or a timestamp as its
 * `java.time` value, a wrapper as the value it wraps, and any other message as its encoding, which the lite
 * runtime reads by field number. `google.protobuf.Struct`, `Value`, `ListValue` and `Any` are protobuf-javalite's
 * own messages, which the lite runtime makes a map, a JSON value, a list, and the message an Any packs, as
 * protovalidate-go's CEL does.
 */
internal fun messageValue(
    bytes: ByteString,
    typeName: String,
): Any {
    try {
        when (typeName) {
            "google.protobuf.Duration" -> {
                val fields = WireIndex(bytes)
                return Duration.ofSeconds(fields.int64(1), fields.int64(2).toInt().toLong())
            }

            "google.protobuf.Timestamp" -> {
                val fields = WireIndex(bytes)
                return Instant.ofEpochSecond(fields.int64(1), fields.int64(2).toInt().toLong())
            }

            "google.protobuf.Struct" -> {
                return Struct.parseFrom(bytes)
            }

            "google.protobuf.Value" -> {
                return JsonValue.parseFrom(bytes)
            }

            "google.protobuf.ListValue" -> {
                return ListValue.parseFrom(bytes)
            }

            "google.protobuf.Any" -> {
                return AnyMessage.parseFrom(bytes)
            }
        }
        val wrapped = WRAPPER_TYPES[typeName]
        if (wrapped != null) {
            val fields = WireIndex(bytes)
            val i = fields.find(1, wireTypeOf(wrapped))
            return if (i < 0) zeroOf(wrapped, 0, "") else decode(wrapped, fields, i)
        }
    } catch (e: DateTimeException) {
        throw RuntimeError("invalid $typeName: ${e.message}", e)
    } catch (e: InvalidProtocolBufferException) {
        throw RuntimeError("malformed $typeName: ${e.message}", e)
    }
    return EncodedMessage(bytes)
}

/** The last varint value of field [number], or 0. */
private fun WireIndex.int64(number: Int): Long {
    val i = find(number, WIRE_VARINT)
    return if (i < 0) 0 else raw(i)
}
