package zip.trev.llc.protovalidatejavalite.compiler

import build.buf.validate.FieldRules
import build.buf.validate.StringRules
import build.buf.validate.ValidateProto
import com.google.protobuf.DescriptorProtos.FieldOptions
import com.google.protobuf.ExtensionRegistry
import kotlin.test.Test
import kotlin.test.assertEquals

class RulesTest {
    @Test
    fun readsFieldRulesFromOptions() {
        val rules = FieldRules.newBuilder().setString(StringRules.newBuilder().setMinLen(1)).build()
        val options = FieldOptions.newBuilder().setExtension(ValidateProto.field, rules).build()

        val registry = ExtensionRegistry.newInstance().also(ValidateProto::registerAllExtensions)
        val parsed = FieldOptions.parseFrom(options.toByteArray(), registry)

        assertEquals(1, parsed.getExtension(ValidateProto.field).string.minLen)
    }

    @Test
    fun descriptorIsFull() {
        assertEquals("buf.validate.FieldRules", FieldRules.getDescriptor().fullName)
    }
}
