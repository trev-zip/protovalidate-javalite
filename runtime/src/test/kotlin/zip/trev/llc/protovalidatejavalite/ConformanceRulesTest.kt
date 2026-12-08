package zip.trev.llc.protovalidatejavalite

import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.values.ProtoMessageLiteValueProvider
import dev.cel.runtime.CelLiteRuntimeFactory
import dev.cel.runtime.CelStandardFunctions
import zip.trev.llc.protovalidatejavalite.cel.CelStringRuntimeLibrary
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.library.CustomOverload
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
            .addFunctionBindings(CustomOverload.create())
            .addLibraries(CelStringRuntimeLibrary.strings())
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
                runCatching { runtime.createProgram(CelProtoAbstractSyntaxTree.fromCheckedExpr(rule.checked).ast) }
                    .exceptionOrNull()
                    ?.let { "$type ${rule.id}: ${it.message}" }
            }
        assertEquals(emptyList(), unplanned)
    }
}
