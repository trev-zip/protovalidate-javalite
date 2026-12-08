package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.ByteString
import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.values.ProtoMessageLiteValueProvider
import dev.cel.runtime.CelLiteRuntimeFactory
import dev.cel.runtime.CelStandardFunctions
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Checks that the lite runtime gets the results that cel-java's full runtime got from the compiler's
 * fixtures (see the compiler's RuntimeFixtures.kt), evaluating the compiled rules over encoded messages.
 */
class CompiledRulesTest {
    private val fixtures = File(System.getProperty("protovalidate.fixtures"))

    private val runtime =
        CelLiteRuntimeFactory
            .newLiteRuntimeBuilder()
            .setStandardFunctions(CelStandardFunctions.ALL_STANDARD_FUNCTIONS)
            .setValueProvider(ProtoMessageLiteValueProvider.newInstance())
            .build()

    @Test
    fun liteRuntimeAgreesWithFullRuntime() {
        val rules = CompiledRules.parseFrom(File(fixtures, "rules.binpb").readBytes())
        assertEquals(1, rules.version)
        assertTrue(rules.typesCount > 0)
        rules.typesList.forEachIndexed { typeIndex, type ->
            val programs = type.rulesList.map { runtime.createProgram(CelProtoAbstractSyntaxTree.fromCheckedExpr(it.checked).ast) }
            val messages = File(fixtures, "type$typeIndex").listFiles { file -> file.name.endsWith(".binpb") }!!
            assertTrue(messages.isNotEmpty(), type.name)
            for (file in messages.sorted()) {
                val message = EncodedMessage(ByteString.copyFrom(file.readBytes()))
                val expected = File(file.parentFile, file.name.replace(".binpb", ".txt")).readLines()
                assertEquals(type.rulesCount, expected.size, "${type.name} ${file.name}")
                type.rulesList.zip(programs).zip(expected).forEach { (compiled, want) ->
                    val (rule, program) = compiled
                    val got = program.eval(mapOf("this" to message)).toString()
                    assertEquals(want, got, "${type.name} ${file.name}: ${rule.expression}")
                }
            }
        }
    }
}
