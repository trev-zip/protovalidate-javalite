// The first step of protovalidate-conformance-javalite: compiles the rules of the message types that a
// buf.validate.conformance.harness.TestConformanceRequest's cases are of, from its FileDescriptorSet, as an
// app's build would with protoc-gen-protovalidate-javalite. The second step, Validate.kt, validates the
// cases with the runtime, which can't share this step's classpath.
package zip.trev.llc.protovalidatejavalite.conformance

import com.google.protobuf.ByteString
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.UnknownFieldSet
import zip.trev.llc.protovalidatejavalite.compiler.RuleCompiler
import java.io.File

fun main(args: Array<String>) {
    val (requestPath, rulesPath) = args
    // TestConformanceRequest: fdset = 2, cases = 3 (map<string, google.protobuf.Any>).
    val request = UnknownFieldSet.parseFrom(File(requestPath).readBytes())
    val descriptorSet = FileDescriptorSet.newBuilder()
    request.getField(2).lengthDelimitedList.forEach { descriptorSet.mergeFrom(it) }
    val types =
        request
            .getField(3)
            .lengthDelimitedList
            .mapNotNull { entry -> field(UnknownFieldSet.parseFrom(entry), 2)?.let { any -> field(UnknownFieldSet.parseFrom(any), 1) } }
            .map { it.toStringUtf8().substringAfterLast('/') }
            .distinct()
    val compiler = RuleCompiler(descriptorSet.build())
    val rules = compiler.compile(types.filter { it in compiler.messageTypes })
    File(rulesPath).writeBytes(rules.toByteArray())
}

/** The last length-delimited value of field [number], if there is one. */
private fun field(
    fields: UnknownFieldSet,
    number: Int,
): ByteString? = fields.getField(number).lengthDelimitedList.lastOrNull()
