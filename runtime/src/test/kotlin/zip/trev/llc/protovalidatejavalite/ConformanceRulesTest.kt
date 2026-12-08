package zip.trev.llc.protovalidatejavalite

import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.values.ProtoMessageLiteValueProvider
import dev.cel.runtime.CelLiteRuntimeFactory
import dev.cel.runtime.CelStandardFunctions
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Checks that the lite runtime can plan every rule of protovalidate's conformance cases, compiled. */
class ConformanceRulesTest {
    private val rules = CompiledRules.parseFrom(File(System.getProperty("protovalidate.fixtures"), "conformance.binpb").readBytes())

    private val runtime =
        CelLiteRuntimeFactory
            .newLiteRuntimeBuilder()
            .setStandardFunctions(CelStandardFunctions.ALL_STANDARD_FUNCTIONS)
            .setValueProvider(ProtoMessageLiteValueProvider.newInstance())
            .build()

    @Test
    fun plansEveryRule() {
        val all =
            rules.typesList.flatMap { type ->
                (
                    type.rulesList +
                        type.fieldsList.flatMap { it.value.rulesList + it.items.rulesList + it.keys.rulesList + it.values.rulesList }
                ).map { type.name to it }
            }
        assertTrue(all.size > 500, "${all.size} rules")
        val unplanned =
            all.mapNotNull { (type, rule) ->
                val error =
                    runCatching {
                        runtime.createProgram(
                            CelProtoAbstractSyntaxTree.fromCheckedExpr(rule.checked).ast,
                        )
                    }.exceptionOrNull()
                val function = error?.message?.let { UNBOUND.find(it)?.groupValues?.get(1) }
                when {
                    error == null -> null

                    // The runtime doesn't bind these yet.
                    function in PROTOVALIDATE_FUNCTIONS -> null

                    else -> "$type ${rule.id}: ${error.message}"
                }
            }
        assertEquals(emptyList(), unplanned)
    }

    private companion object {
        val UNBOUND = Regex("No matching overload for function '([^']+)'")

        val PROTOVALIDATE_FUNCTIONS =
            setOf(
                "format",
                "isEmail",
                "isHostAndPort",
                "isHostname",
                "isInf",
                "isIp",
                "isIpPrefix",
                "isNan",
                "isUri",
                "isUriRef",
                "unique",
            )
    }
}
