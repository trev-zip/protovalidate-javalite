package zip.trev.llc.protovalidatejavalite

import com.google.protobuf.ByteString
import dev.cel.common.CelOptions
import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.values.ProtoMessageLiteValueProvider
import dev.cel.runtime.CelLiteRuntime
import dev.cel.runtime.CelLiteRuntimeFactory
import dev.cel.runtime.CelStandardFunctions
import dev.cel.runtime.Program
import zip.trev.llc.protovalidatejavalite.cel.CelStringRuntimeLibrary
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiled.MessageType
import zip.trev.llc.protovalidatejavalite.compiled.NativeRule
import zip.trev.llc.protovalidatejavalite.compiled.Rule
import zip.trev.llc.protovalidatejavalite.library.CustomOverload
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReferenceArray

/** The version of the compiled rules' format that this runtime reads. */
const val COMPILED_RULES_VERSION: Int = 1

/**
 * One [CompiledRules]: its types, which refer to each other by index, and the CEL programs of their rules,
 * planned when the type is first compiled.
 */
internal class Universe(
    val rules: CompiledRules,
) {
    val types: List<MessageType> = rules.typesList
    val indexes: Map<String, Int> =
        HashMap<String, Int>().also { map -> types.forEachIndexed { i, type -> map.putIfAbsent(type.name, i) } }

    /** The types with Java classes, by the classes' binary names. */
    val classes: Map<String, Int> =
        HashMap<String, Int>().also { map ->
            types.forEachIndexed { i, type -> if (type.javaClass.isNotEmpty()) map.putIfAbsent(type.javaClass, i) }
        }

    private val programs = AtomicReferenceArray<Plan>(types.size)
    private val planned = BooleanArray(types.size)

    init {
        if (rules.version != COMPILED_RULES_VERSION) {
            throw CompilationError(
                "the compiled rules are of format version ${rules.version}, which this runtime can't read: " +
                    "it reads version $COMPILED_RULES_VERSION. Compile them with the same release.",
            )
        }
    }

    /** The plan of the rules of type [typeIndex], once [plan] has planned it. */
    fun programsOf(typeIndex: Int): Plan = programs.get(typeIndex)

    /**
     * Plans the programs of the rules of type [root], and of the types its values lead to, and throws a
     * [CompilationError] if the rules of one of them can't be used.
     */
    fun plan(root: Int) {
        synchronized(this) {
            val closure = LinkedHashSet<Int>()
            val queue = ArrayDeque<Int>().apply { add(root) }
            while (queue.isNotEmpty()) {
                val next = queue.removeFirst()
                if (closure.add(next)) queue += references(types[next])
            }
            for (typeIndex in closure) {
                if (planned[typeIndex]) continue
                val type = types[typeIndex]
                if (type.compilationError.isNotEmpty()) throw CompilationError(type.compilationError)
                programs.set(typeIndex, planRules(type))
                planned[typeIndex] = true
            }
        }
    }

    /** The types whose messages the values of [type]'s fields hold, and that have rules. */
    private fun references(type: MessageType): List<Int> =
        type.fieldsList.flatMap { field ->
            listOf(field.value, field.items, field.keys, field.values).filter { it.hasMessageType() }.map { it.messageType }
        }

    private fun planRules(type: MessageType): Plan {
        val planned = IdentityHashMap<Rule, Program>()
        val natives = IdentityHashMap<NativeRule, NativeCheck>()

        fun add(rule: Rule) {
            planned[rule] =
                try {
                    runtime.createProgram(CelProtoAbstractSyntaxTree.fromCheckedExpr(rule.checked).ast)
                } catch (e: Exception) {
                    throw CompilationError("failed to compile rule ${rule.id} of ${type.name}: ${e.message}", e)
                }
        }
        type.rulesList.forEach(::add)
        for (field in type.fieldsList) {
            for (value in listOf(field.value, field.items, field.keys, field.values)) {
                value.rulesList.forEach(::add)
                value.nativeList.forEach { natives[it] = NativeCheck.of(it) }
            }
        }
        return Plan(planned, natives)
    }

    private companion object {
        /** CEL's lite runtime, which evaluates the rules' checked expressions over encoded messages. */
        val runtime: CelLiteRuntime =
            CelLiteRuntimeFactory
                .newLiteRuntimeBuilder()
                .setOptions(CelOptions.current().enableHeterogeneousNumericComparisons(true).build())
                .setStandardFunctions(CelStandardFunctions.ALL_STANDARD_FUNCTIONS)
                // protovalidate's library functions, such as isEmail, ported from protovalidate-java.
                .addFunctionBindings(CustomOverload.create())
                // The strings extension, for format(), which the compiler only folds away when its
                // arguments are constant.
                .addLibraries(CelStringRuntimeLibrary.strings())
                .setValueProvider(ProtoMessageLiteValueProvider.newInstance())
                .build()
    }
}

/** The planned rules of a type: the CEL programs of its rules, and the checks of its native rules. */
internal class Plan(
    val programs: IdentityHashMap<Rule, Program>,
    val natives: IdentityHashMap<NativeRule, NativeCheck>,
)

/**
 * The wire indexes of the messages of one validation, by their bytes, so that the UTF-8 check and the
 * evaluation, which reach a message through the same parent index, read it once.
 */
internal class Indexes {
    private val indexes = IdentityHashMap<ByteString, WireIndex>()

    fun of(bytes: ByteString): WireIndex = indexes.getOrPut(bytes) { WireIndex(bytes) }
}
