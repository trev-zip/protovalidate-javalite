package zip.trev.llc.protovalidatejavalite.compiler

import com.google.protobuf.DescriptorProtos.FieldDescriptorProto
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import dev.cel.bundle.CelFactory
import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.types.CelType
import dev.cel.common.types.SimpleType
import zip.trev.llc.protovalidatejavalite.compiled.Cardinality
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiled.Field
import zip.trev.llc.protovalidatejavalite.compiled.MessageType
import zip.trev.llc.protovalidatejavalite.compiled.Rule
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Tests the rules' CEL: native checks are off, so every standard rule is compiled as CEL, as NativeRulesTest's aren't. */
class RuleCompilerTest {
    private val compiler =
        RuleCompiler(FileDescriptorSet.parseFrom(File(System.getProperty("protovalidate.fixtures")).readBytes()), native = false)

    private fun compile(vararg names: String): CompiledRules = compiler.compile(names.map { "fixtures.$it" })

    private fun CompiledRules.type(name: String): MessageType = typesList.single { it.name == "fixtures.$name" }

    private fun MessageType.field(number: Int): Field = fieldsList.single { it.element.fieldNumber == number }

    private fun Rule.path() = rulePath.elementsList.joinToString(".") { it.fieldName + if (it.hasIndex()) "[${it.index}]" else "" }

    /** Evaluates a rule whose `this` isn't a message with cel-java's full runtime. */
    private fun Rule.eval(
        thisType: CelType,
        value: Any,
    ): Any {
        val cel = CelFactory.plannerCelBuilder().addVar("this", thisType).build()
        return cel.createProgram(CelProtoAbstractSyntaxTree.fromCheckedExpr(checked).ast).eval(mapOf("this" to value))
    }

    @Test
    fun foldsStandardRules() {
        val rule =
            compile("Strings")
                .type("Strings")
                .field(1)
                .value.rulesList
                .single()
        assertEquals("string.min_len", rule.id)
        assertEquals("string.min_len", rule.path())
        assertEquals(setOf("this"), variablesOf(rule.checked.expr))
        assertFalse("format" in functionsOf(rule.checked.expr))
        assertEquals("must be at least 3 characters", rule.eval(SimpleType.STRING, "ab"))
        assertEquals("", rule.eval(SimpleType.STRING, "abc"))
    }

    @Test
    fun compilesItemsKeysAndValues() {
        val strings = compile("Strings").type("Strings")
        val tags = strings.field(2)
        assertEquals(Cardinality.CARDINALITY_REPEATED, tags.cardinality)
        assertTrue(tags.items.ignoreIfZero)
        assertEquals(
            "repeated.items.string.min_len",
            tags.items.rulesList
                .single()
                .path(),
        )

        val counts = strings.field(3)
        assertEquals(Cardinality.CARDINALITY_MAP, counts.cardinality)
        assertEquals(FieldDescriptorProto.Type.TYPE_STRING, counts.keyType)
        assertEquals(FieldDescriptorProto.Type.TYPE_INT32, counts.valueType)
        assertEquals(
            "map.keys.string.max_len",
            counts.keys.rulesList
                .single()
                .path(),
        )
        assertEquals(
            "map.values.int32.gt",
            counts.values.rulesList
                .single()
                .path(),
        )
        assertEquals(
            "must be greater than 0",
            counts.values.rulesList
                .single()
                .eval(SimpleType.INT, 0L),
        )
    }

    @Test
    fun unwrapsWrappersAndKeepsDurationsAsCalls() {
        val strings = compile("Strings").type("Strings")
        val wrapped = strings.field(4).value
        assertEquals("google.protobuf.Int32Value", wrapped.typeName)
        assertEquals("must be greater than 10", wrapped.rulesList.single().eval(SimpleType.INT, 10L))

        val timeout =
            strings
                .field(5)
                .value.rulesList
                .single()
        assertTrue("duration" in functionsOf(timeout.checked.expr))
        assertEquals("must be greater than 1.500s", timeout.eval(SimpleType.DURATION, java.time.Duration.ofSeconds(1)))
    }

    @Test
    fun foldsPredefinedRuleValues() {
        val rule =
            compile("Strings")
                .type("Strings")
                .field(6)
                .value.rulesList
                .single()
        assertEquals("int32.at_most", rule.id)
        assertEquals("int32.[fixtures.at_most]", rule.path())
        assertEquals(setOf("this"), variablesOf(rule.checked.expr))
        assertEquals("must be at most 5", rule.eval(SimpleType.INT, 6L))
    }

    @Test
    fun embedsTypesWithRules() {
        val rules = compile("Outer")
        val outer = rules.type("Outer")
        assertTrue(outer.hasRules)
        val strings = rules.typesList.indexOfFirst { it.name == "fixtures.Strings" }
        assertEquals(strings, outer.field(1).value.messageType)
        assertEquals(strings, outer.field(2).items.messageType)
        assertEquals(strings, outer.field(3).values.messageType)
        // NoRules has no rules, so no field leads to it, but it holds strings that must be UTF-8.
        assertTrue(outer.fieldsList.none { it.element.fieldNumber == 4 })
        assertFalse(rules.type("NoRules").hasRules)
    }

    @Test
    fun listsStringsThatMustBeUtf8() {
        val rules = compile("NoRules", "Proto2", "Editions")
        val noRules = rules.type("NoRules")
        assertFalse(noRules.hasRules)
        assertEquals(listOf(1, 2, 3), noRules.utf8List.map { it.number })
        assertEquals(FieldDescriptorProto.Type.TYPE_STRING, noRules.utf8List[0].type)
        assertEquals("fixtures.Leaf", rules.getTypes(noRules.utf8List[1].messageType).name)
        assertEquals("fixtures.NoRules.LabelsEntry", rules.getTypes(noRules.utf8List[2].messageType).name)
        assertTrue(rules.typesList.none { it.name == "fixtures.Empty" })
        assertTrue(rules.type("Proto2").utf8List.isEmpty())
        assertEquals(listOf("fixtures.Editions.verified"), rules.type("Editions").utf8List.map { it.fullName })
    }

    @Test
    fun compilesRecursiveTypes() {
        val recursive = compile("Recursive").type("Recursive")
        assertEquals(0, recursive.field(1).value.messageType)
        assertEquals(
            "int32.lt",
            recursive
                .field(2)
                .value.rulesList
                .single()
                .id,
        )
    }

    @Test
    fun compilesOneofs() {
        val oneofs = compile("Oneofs").type("Oneofs")
        val (message, protobuf) = oneofs.oneofsList
        assertEquals(listOf("a", "b"), message.message.fieldsList.map { it.name })
        assertTrue(message.message.required)
        assertEquals("choice", protobuf.protobuf.name)
        assertEquals(listOf(3, 4), protobuf.protobuf.fieldsList)
        // The fields have no rules of their own, so none is listed.
        assertTrue(oneofs.fieldsList.isEmpty())
    }

    @Test
    fun selectsMessageFieldsByNumber() {
        val rule = compile("MessageRule").type("MessageRule").rulesList.single()
        assertEquals("lo_below_hi", rule.id)
        assertEquals("lo must be below hi", rule.message)
        assertEquals(0, rule.rulePath.elementsCount)
        assertTrue("cel.@attribute" in functionsOf(rule.checked.expr))
    }

    @Test
    fun carriesCompilationErrors() {
        val rules = compile("ContainsInvalid", "Invalid")
        assertEquals("expected rule int32, got string on field value", rules.type("Invalid").compilationError)
        assertEquals(rules.type("Invalid").compilationError, rules.type("ContainsInvalid").compilationError)
        assertTrue(rules.type("ContainsInvalid").hasRules)
    }

    @Test
    fun warnsAboutFieldsSelectedFromAnys() {
        fun warnings(name: String) =
            mutableListOf<CompilationWarning>().also { warnings -> compiler.compile(listOf("fixtures.$name")) { warnings += it } }

        val reason = "from a google.protobuf.Any, which fails when validating unless the Any packs a google.protobuf.Struct"
        val expected =
            listOf("any_selections.message", "any_selections.list", "has(this.value)")
                .map { "fixtures/proto3.proto: fixtures.AnySelections: rule $it selects field value $reason" }
        assertEquals(expected, warnings("AnySelections").map { it.toString() })
        // Each compilation warns about the types it contains, even those that another has compiled.
        assertEquals(expected, warnings("ContainsAnySelections").map { it.toString() })
        assertEquals(emptyList(), warnings("Anys"))
        // A type that can't be compiled carries no rules.
        assertEquals(emptyList(), warnings("InvalidAnySelections"))
    }

    @Test
    fun compilesRequiredAndIgnore() {
        val required = compile("Required").type("Required")
        assertTrue(required.field(1).required)
        // An ignored field has no rules to list.
        assertTrue(required.fieldsList.none { it.element.fieldNumber == 2 })
    }

    @Test
    fun compilesEnums() {
        val proto2 = compile("Proto2").type("Proto2")
        val level = proto2.field(2).value
        assertEquals(listOf(1, 2), level.definedOnly.valuesList)
        assertEquals(1, level.enumZero)
        assertEquals(
            "enum.defined_only",
            level.definedOnly.rulePath.elementsList
                .joinToString(".") { it.fieldName },
        )
        assertEquals(1, proto2.field(3).items.enumZero)
    }
}
