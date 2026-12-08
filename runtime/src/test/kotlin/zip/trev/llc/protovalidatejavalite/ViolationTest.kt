package zip.trev.llc.protovalidatejavalite

import build.buf.validate.FieldPath
import build.buf.validate.FieldPathElement
import build.buf.validate.Violation
import build.buf.validate.Violations
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto
import com.google.protobuf.GeneratedMessageLite
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ViolationTest {
    @Test
    fun violationsRoundTrip() {
        val email =
            FieldPathElement
                .newBuilder()
                .setFieldNumber(1)
                .setFieldName("email")
                .setFieldType(FieldDescriptorProto.Type.TYPE_STRING)
        val violations =
            Violations
                .newBuilder()
                .addViolations(
                    Violation
                        .newBuilder()
                        .setField(FieldPath.newBuilder().addElements(email))
                        .setRuleId("string.email")
                        .setMessage("value must be a valid email address"),
                ).build()

        assertEquals(violations, Violations.parseFrom(violations.toByteArray()))
    }

    @Test
    fun classesAreLite() {
        assertIs<GeneratedMessageLite<*, *>>(Violation.getDefaultInstance())
        // protobuf-java's descriptors, which the runtime must not pull in.
        assertFailsWith<ClassNotFoundException> { Class.forName("com.google.protobuf.Descriptors") }
    }
}
