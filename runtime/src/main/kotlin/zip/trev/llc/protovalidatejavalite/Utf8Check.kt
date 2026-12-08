package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.ByteString
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto.Type

/** How deep messages may nest, as in protobuf's own parsers. */
internal const val MAX_DEPTH = 100

/**
 * Checks that every string a message of type [typeIndex] holds, in its fields and in the messages they lead
 * to, is valid UTF-8 where it must be, as protobuf's own runtimes check when they parse it, whether or not a
 * rule reads it. The compiled rules list the fields that can hold such a string.
 */
internal fun checkUtf8(
    universe: Universe,
    typeIndex: Int,
    bytes: ByteString,
    indexes: Indexes,
    depth: Int = 0,
) {
    val type = universe.types[typeIndex]
    if (type.utf8Count == 0) return
    if (depth > MAX_DEPTH) throw RuntimeError("message nesting is too deep")
    val index = indexes.of(bytes)
    for (field in type.utf8List) {
        index.forEach(field.number) { i ->
            if (index.wireType(i) != if (field.type == Type.TYPE_GROUP) WIRE_START_GROUP else WIRE_LEN) return@forEach
            when (field.type) {
                Type.TYPE_STRING -> {
                    if (!index.slice(i).isValidUtf8) throw RuntimeError("string field ${field.fullName} contains invalid UTF-8")
                }

                else -> {
                    checkUtf8(universe, field.messageType, index.slice(i), indexes, depth + 1)
                }
            }
        }
    }
}
