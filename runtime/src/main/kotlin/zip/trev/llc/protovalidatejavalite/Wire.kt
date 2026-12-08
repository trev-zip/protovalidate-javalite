package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.ByteString
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.InvalidProtocolBufferException

internal const val WIRE_VARINT = 0
internal const val WIRE_FIXED64 = 1
internal const val WIRE_LEN = 2
internal const val WIRE_START_GROUP = 3
internal const val WIRE_FIXED32 = 5

/**
 * The fields of one encoded message, found in one pass over its bytes: each occurrence's number and wire
 * type, and its value, for a varint or a fixed-width field, or its bytes, for a length-delimited one or a
 * group, without its tags, which are not copied.
 */
internal class WireIndex(
    bytes: ByteString,
) {
    var size = 0
        private set
    private var numbers = IntArray(INITIAL_CAPACITY)
    private var wireTypes = IntArray(INITIAL_CAPACITY)
    private var raws = LongArray(INITIAL_CAPACITY)
    private var slices = arrayOfNulls<ByteString>(INITIAL_CAPACITY)

    init {
        try {
            val input = bytes.newCodedInput()
            while (true) {
                val tag = input.readTag()
                if (tag == 0) break
                val number = tag ushr 3
                when (val wireType = tag and 7) {
                    WIRE_VARINT -> {
                        add(number, wireType, input.readInt64(), null)
                    }

                    WIRE_FIXED64 -> {
                        add(number, wireType, input.readFixed64(), null)
                    }

                    WIRE_FIXED32 -> {
                        add(number, wireType, input.readFixed32().toLong() and 0xffffffffL, null)
                    }

                    WIRE_LEN -> {
                        add(number, wireType, 0, input.readBytes())
                    }

                    WIRE_START_GROUP -> {
                        val start = input.totalBytesRead
                        if (!input.skipField(tag)) throw malformed()
                        val end = input.totalBytesRead - CodedOutputStream.computeTagSize(number)
                        add(number, wireType, 0, bytes.substring(start, end))
                    }

                    else -> {
                        throw malformed()
                    }
                }
            }
        } catch (e: InvalidProtocolBufferException) {
            throw RuntimeError("malformed message: ${e.message}", e)
        }
    }

    private fun malformed() = RuntimeError("malformed message: unexpected wire type")

    private fun add(
        number: Int,
        wireType: Int,
        raw: Long,
        slice: ByteString?,
    ) {
        if (size == numbers.size) {
            val capacity = size * 2
            numbers = numbers.copyOf(capacity)
            wireTypes = wireTypes.copyOf(capacity)
            raws = raws.copyOf(capacity)
            slices = slices.copyOf(capacity)
        }
        numbers[size] = number
        wireTypes[size] = wireType
        raws[size] = raw
        slices[size] = slice
        size++
    }

    fun number(i: Int): Int = numbers[i]

    fun wireType(i: Int): Int = wireTypes[i]

    /** The value of a varint or fixed-width occurrence. */
    fun raw(i: Int): Long = raws[i]

    /** The bytes of a length-delimited occurrence, or the contents of a group. */
    fun slice(i: Int): ByteString = slices[i]!!

    /** The last occurrence of field [number] with [wireType], which protobuf reads for a singular field, or -1. */
    fun find(
        number: Int,
        wireType: Int,
    ): Int {
        for (i in size - 1 downTo 0) {
            if (numbers[i] == number && wireTypes[i] == wireType) return i
        }
        return -1
    }

    /** How many times field [number] occurs, with any wire type. */
    fun count(number: Int): Int {
        var count = 0
        for (i in 0 until size) {
            if (numbers[i] == number) count++
        }
        return count
    }

    /** Calls [action] with each occurrence of field [number], in order. */
    inline fun forEach(
        number: Int,
        action: (Int) -> Unit,
    ) {
        for (i in 0 until size) {
            if (number(i) == number) action(i)
        }
    }

    /**
     * The bytes of every occurrence of field [number] with [wireType], length-delimited or a group,
     * concatenated, which is how protobuf merges the occurrences of a message field, or null when there is none.
     */
    fun merged(
        number: Int,
        wireType: Int = WIRE_LEN,
    ): ByteString? {
        var merged: ByteString? = null
        forEach(number) { i ->
            if (wireTypes[i] == wireType) merged = merged?.concat(slices[i]) ?: slices[i]
        }
        return merged
    }

    private companion object {
        const val INITIAL_CAPACITY = 8
    }
}
