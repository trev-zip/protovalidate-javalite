package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.ByteString
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.MessageLite
import com.google.protobuf.Parser
import java.io.OutputStream

/**
 * An encoded message, as CEL's lite runtime reads it: a [MessageLite] that is only its bytes.
 *
 * The lite runtime reads a message that it has no `CelLiteDescriptor` for from its encoding, selecting
 * fields by the numbers that the compiler's select optimization put in the expressions. It looks
 * descriptors up by class, and this class has none, so a message given as this is read straight from
 * [bytes]. Everything that would need the message's type throws.
 */
internal class EncodedMessage(
    private val bytes: ByteString,
) : MessageLite {
    override fun toByteString(): ByteString = bytes

    override fun toByteArray(): ByteArray = bytes.toByteArray()

    override fun getSerializedSize(): Int = bytes.size()

    override fun writeTo(output: CodedOutputStream) = output.writeRawBytes(bytes)

    override fun writeTo(output: OutputStream) = bytes.writeTo(output)

    override fun writeDelimitedTo(output: OutputStream) {
        CodedOutputStream.newInstance(output).run {
            writeUInt32NoTag(bytes.size())
            writeRawBytes(bytes)
            flush()
        }
    }

    override fun isInitialized(): Boolean = true

    override fun getDefaultInstanceForType(): MessageLite = EMPTY

    override fun getParserForType(): Parser<out MessageLite> = throw UnsupportedOperationException("an encoded message has no type")

    override fun newBuilderForType(): MessageLite.Builder = throw UnsupportedOperationException("an encoded message has no type")

    override fun toBuilder(): MessageLite.Builder = throw UnsupportedOperationException("an encoded message has no type")

    private companion object {
        val EMPTY = EncodedMessage(ByteString.EMPTY)
    }
}
