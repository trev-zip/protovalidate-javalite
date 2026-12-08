package zip.trev.llc.protovalidatejavalite.compiler

import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Compiles every message type of protovalidate's conformance cases, as CEL, without native checks. */
class ConformanceCorpusTest {
    private val compiler =
        RuleCompiler(FileDescriptorSet.parseFrom(File(System.getProperty("protovalidate.conformance")).readBytes()), native = false)
    private val rules = compiler.compile(compiler.messageTypes.filter { it.startsWith(PACKAGE) })

    @Test
    fun failsOnlyTheCasesThatExpectCompilationErrors() {
        val failed = rules.typesList.filter { it.compilationError.isNotEmpty() }.map { it.name.removePrefix(PACKAGE) }
        assertEquals(EXPECTED_COMPILATION_ERRORS, failed.toSortedSet())
    }

    @Test
    fun foldsRulesAndRule() {
        val rules = rules.allRules()
        assertTrue(rules.size > 500, "${rules.size} rules")
        for ((type, rule) in rules) {
            val variables = variablesOf(rule.checked.expr)
            assertTrue(variables.all { it == "this" || it == "now" }, "$type ${rule.id} reads $variables")
        }
    }

    private companion object {
        const val PACKAGE = "buf.validate.conformance.cases."

        /**
         * The cases that protovalidate's conformance suite expects CompilationErrors for, and two that it
         * has protos for but no tests: SFixed32IncorrectType and SFixed64IncorrectType.
         */
        val EXPECTED_COMPILATION_ERRORS =
            sortedSetOf(
                "AnyWrongTypeMessage",
                "AnyWrongTypeScalar",
                "AnyWrongTypeWKT",
                "AnyWrongTypeWrapper",
                "DoubleIncorrectType",
                "DurationWrongTypeMessage",
                "DurationWrongTypeScalar",
                "DurationWrongTypeWKT",
                "DurationWrongTypeWrapper",
                "Fixed32IncorrectType",
                "Fixed64IncorrectType",
                "FloatIncorrectType",
                "Int32IncorrectType",
                "Int64IncorrectType",
                "MessageOneofDuplicateField",
                "MessageOneofUnknownFieldName",
                "MessageOneofZeroFields",
                "SFixed32IncorrectType",
                "SFixed64IncorrectType",
                "SInt32IncorrectType",
                "SInt64IncorrectType",
                "TimestampWrongTypeMessage",
                "TimestampWrongTypeScalar",
                "TimestampWrongTypeWKT",
                "TimestampWrongTypeWrapper",
                "UInt32IncorrectType",
                "UInt64IncorrectType",
                "custom_rules.IncorrectType",
                "custom_rules.MissingField",
            )
    }
}
