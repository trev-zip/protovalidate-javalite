package zip.trev.llc.protovalidatejavalite.compiler

import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiled.Field
import zip.trev.llc.protovalidatejavalite.compiled.Format
import zip.trev.llc.protovalidatejavalite.compiled.MessageType
import zip.trev.llc.protovalidatejavalite.compiled.NativeRule
import zip.trev.llc.protovalidatejavalite.compiled.Range
import zip.trev.llc.protovalidatejavalite.compiled.Size
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Tests the standard rules that the runtime checks natively. */
class NativeRulesTest {
    private val compiler = RuleCompiler(FileDescriptorSet.parseFrom(File(System.getProperty("protovalidate.fixtures")).readBytes()))

    private fun compile(vararg names: String): CompiledRules = compiler.compile(names.map { "fixtures.$it" })

    private fun CompiledRules.type(name: String): MessageType = typesList.single { it.name == "fixtures.$name" }

    private fun MessageType.field(number: Int): Field = fieldsList.single { it.element.fieldNumber == number }

    private fun NativeRule.path() = rulePath.elementsList.joinToString(".") { it.fieldName }

    @Test
    fun checksLengthsNativelyWithTheFoldedMessage() {
        val strings = compile("Strings").type("Strings")
        val name = strings.field(1).value
        assertTrue(name.rulesList.isEmpty())
        val rule = name.nativeList.single()
        assertEquals("string.min_len", rule.id)
        assertEquals("string.min_len", rule.path())
        assertEquals("must be at least 3 characters", rule.message)
        assertEquals(Size.Measure.MEASURE_CODE_POINTS, rule.size.measure)
        assertEquals(Size.Bound.BOUND_MIN, rule.size.bound)
        assertEquals(3L, rule.size.limit)
        val items =
            strings
                .field(2)
                .items.nativeList
                .single()
        assertEquals("repeated.items.string.min_len", items.path())
    }

    @Test
    fun checksRangesNatively() {
        val strings = compile("Strings").type("Strings")
        val wrapped =
            strings
                .field(4)
                .value.nativeList
                .single()
        assertEquals("int32.gt", wrapped.id)
        assertEquals(Range.Shape.SHAPE_GT, wrapped.range.shape)
        assertEquals(10L, wrapped.range.lower.int)
        assertEquals("must be greater than 10", wrapped.message)
        // Durations stay CEL.
        assertEquals(
            listOf("duration.gt"),
            strings
                .field(5)
                .value.rulesList
                .map { it.id },
        )
        // So do predefined rules that extend validate.proto's messages.
        assertEquals(
            listOf("int32.at_most"),
            strings
                .field(6)
                .value.rulesList
                .map { it.id },
        )
    }

    @Test
    fun checksEnumsAndFlagsNatively() {
        val level = compile("Proto2").type("Proto2").field(2).value
        assertTrue(level.hasDefinedOnly())
        assertTrue(level.nativeList.isEmpty())
    }

    @Test
    fun checksMostStandardRulesOfTheConformanceCasesNatively() {
        val conformance = RuleCompiler(FileDescriptorSet.parseFrom(File(System.getProperty("protovalidate.conformance")).readBytes()))
        val rules = conformance.compile(conformance.messageTypes.filter { it.startsWith("buf.validate.conformance.cases.") })
        val natives =
            rules.typesList.flatMap { type ->
                type.fieldsList.flatMap { field -> listOf(field.value, field.items, field.keys, field.values).flatMap { it.nativeList } }
            }
        assertTrue(natives.size > 400, "${natives.size} native rules")
        assertTrue(natives.all { it.message.isNotEmpty() && it.checkCase != NativeRule.CheckCase.CHECK_NOT_SET })
        val formats = natives.filter { it.hasFormat() }.map { it.format.kind }.toSet()
        assertTrue(Format.Kind.KIND_EMAIL in formats && Format.Kind.KIND_IP_PREFIX in formats, "$formats")
        // What stays CEL is mostly the conformance cases' own predefined rules, and regular expressions.
        val cel = rules.allRules().map { it.second.id }
        assertTrue(cel.size < 300, "${cel.size} CEL rules")
    }
}
