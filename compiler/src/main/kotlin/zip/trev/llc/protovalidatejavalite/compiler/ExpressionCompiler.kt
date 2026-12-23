package zip.trev.llc.protovalidatejavalite.compiler

import com.google.common.primitives.UnsignedLong
import com.google.protobuf.ByteString
import com.google.protobuf.Descriptors.EnumValueDescriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import dev.cel.bundle.Cel
import dev.cel.bundle.CelFactory
import dev.cel.common.CelAbstractSyntaxTree
import dev.cel.common.CelMutableAst
import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.CelValidationException
import dev.cel.common.ast.CelConstant
import dev.cel.common.ast.CelExpr.ExprKind.Kind
import dev.cel.common.ast.CelMutableExpr
import dev.cel.common.ast.CelMutableExpr.CelMutableCall
import dev.cel.common.ast.CelMutableExpr.CelMutableList
import dev.cel.common.ast.CelMutableExpr.CelMutableSelect
import dev.cel.common.ast.CelMutableExpr.CelMutableStruct
import dev.cel.common.types.CelType
import dev.cel.common.types.SimpleType
import dev.cel.common.values.CelByteString
import dev.cel.expr.CheckedExpr
import dev.cel.extensions.CelExtensions
import dev.cel.optimizer.CelOptimizationException
import dev.cel.optimizer.CelOptimizer
import dev.cel.optimizer.CelOptimizerFactory
import dev.cel.optimizer.optimizers.ConstantFoldingOptimizer
import dev.cel.optimizer.optimizers.SelectOptimizer
import dev.cel.parser.CelStandardMacro
import java.math.BigDecimal
import java.time.Instant

/** A rule that can't be compiled, which validating a message of its type reports as a CompilationError. */
internal class CompileException(
    message: String,
) : Exception(message)

/** An expression, compiled, and the names of the fields it selects from `google.protobuf.Any` values. */
internal class CompiledExpression(
    val checked: CheckedExpr,
    val selectedFromAnys: Set<String>,
)

/**
 * Compiles rules' CEL expressions into what the runtime evaluates: type-checked, with the `rules` and
 * `rule` variables folded into constants, constant subexpressions such as the standard rules' message
 * templates evaluated, and field selections rewritten into field numbers by [SelectOptimizer], so that
 * their only variables are `this` and `now` and the lite runtime needs no descriptors.
 */
internal class ExpressionCompiler(
    pool: DescriptorPool,
) {
    private val base: Cel =
        CelFactory
            .plannerCelBuilder()
            .setStandardMacros(CelStandardMacro.STANDARD_MACROS)
            .addCompilerLibraries(CelExtensions.strings())
            .addRuntimeLibraries(CelExtensions.strings())
            .addFunctionDeclarations(protovalidateFunctions)
            .addVar("now", SimpleType.TIMESTAMP)
            .addFileTypes(pool.files)
            .build()

    private val selectOptimizer = SelectOptimizer.newInstance(pool.files)

    /** The environment, folder and select optimizer of each type of `this`. */
    private class Environment(
        val cel: Cel,
        val folder: CelOptimizer,
        val selector: CelOptimizer,
    )

    private val environments = HashMap<CelType, Environment>()

    private fun environment(thisType: CelType): Environment =
        environments.getOrPut(thisType) {
            val cel = base.toCelBuilder().addVar("this", thisType).build()
            Environment(
                cel,
                CelOptimizerFactory.standardCelOptimizerBuilder(cel).addAstOptimizers(ConstantFoldingOptimizer.getInstance()).build(),
                CelOptimizerFactory.standardCelOptimizerBuilder(cel).addAstOptimizers(selectOptimizer).build(),
            )
        }

    /**
     * Compiles [expression], with `this` of type [thisType]. For a predefined rule, [rules] is the
     * rules message that sets it, and [rule] the rule's field in it, whose values `rules` and `rule`
     * are folded into the expression. Returns null if the expression always passes once folded.
     */
    fun compile(
        expression: String,
        thisType: CelType,
        rules: Message? = null,
        rule: FieldDescriptor? = null,
    ): CompiledExpression? {
        val environment = environment(thisType)
        try {
            val parsed = CelMutableAst.fromCelAst(environment.cel.parse(expression).ast)
            if (rules != null) Folding(parsed, rules, rule).fold()
            resolveGetField(parsed.expr())
            var checked = environment.cel.check(parsed.toParsedAst()).ast
            val resultKind = checked.resultType.kind()
            if (checked.resultType != SimpleType.BOOL && checked.resultType != SimpleType.STRING &&
                resultKind != dev.cel.common.types.CelKind.DYN
            ) {
                throw CompileException("expression outputs ${checked.resultType.name()}, wanted either bool or string")
            }
            checked = environment.folder.optimize(checked)
            checked = pruneConditionals(checked, environment.cel)
            if (alwaysPasses(checked)) return null
            checked = restoreLiterals(checked, environment.cel)
            checkLiteRuntimeCanEvaluate(checked)
            return CompiledExpression(
                CelProtoAbstractSyntaxTree.fromCelAst(environment.selector.optimize(checked)).toCheckedExpr(),
                // Before the select optimizer, which replaces the selections.
                fieldsSelectedFromAnys(checked),
            )
        } catch (e: CelValidationException) {
            throw CompileException("failed to compile expression $expression: ${e.message}")
        } catch (e: CelOptimizationException) {
            throw CompileException("failed to optimize expression $expression: ${e.message}")
        } catch (e: UnsupportedOperationException) {
            throw CompileException("failed to optimize expression $expression: ${e.message}")
        }
    }

    /**
     * The lite runtime has no duration or timestamp constants, which folding makes of
     * `duration('5s')` and `timestamp('…')` calls, so they go back to being calls. CEL deprecated
     * those constants, but its folding still makes them.
     */
    @Suppress("DEPRECATION")
    private fun restoreLiterals(
        ast: CelAbstractSyntaxTree,
        cel: Cel,
    ): CelAbstractSyntaxTree {
        val mutable = CelMutableAst.fromCelAst(ast)
        val ids = IdGenerator(mutable.expr())
        var changed = false
        forEachNode(mutable.expr()) { node ->
            if (node.kind != Kind.CONSTANT) return@forEachNode
            val constant = node.constant()
            val literal =
                when (constant.kind) {
                    CelConstant.Kind.DURATION_VALUE -> {
                        ids.call("duration", durationString(constant.durationValue().seconds, constant.durationValue().nanos))
                    }

                    CelConstant.Kind.TIMESTAMP_VALUE -> {
                        ids.call("timestamp", timestampString(constant.timestampValue().seconds, constant.timestampValue().nanos))
                    }

                    else -> {
                        return@forEachNode
                    }
                }
            node.setCall(literal.call())
            changed = true
        }
        return if (changed) cel.check(mutable.toParsedAst()).ast else ast
    }

    /**
     * Rewrites `getField(x, 'f')`, which protovalidate's rules use for fields named after CEL's reserved
     * words, into the selection `x.f`, which the checker checks and [SelectOptimizer] turns into a field
     * number, as the lite runtime has no field names.
     */
    private fun resolveGetField(root: CelMutableExpr) {
        forEachNode(root) { node ->
            if (node.kind != Kind.CALL) return@forEachNode
            val call = node.call()
            val args = call.args()
            if (call.function() != "getField" || call.target().isPresent || args.size != 2) return@forEachNode
            val name =
                args[1].takeIf { it.kind == Kind.CONSTANT && it.constant().kind == CelConstant.Kind.STRING_VALUE } ?: return@forEachNode
            node.setSelect(CelMutableSelect.create(args[0], name.constant().stringValue()))
        }
    }

    /**
     * Prunes what folding leaves when an operand calls a function it doesn't evaluate, such as `isNan`: a
     * conditional with a constant condition becomes the branch it takes, `false && x` false, `true || x`
     * true, `true && x` and `false || x` x, and `!` of a constant its negation. CEL gives the same results,
     * even when `x` is an error.
     */
    private fun pruneConditionals(
        ast: CelAbstractSyntaxTree,
        cel: Cel,
    ): CelAbstractSyntaxTree {
        val mutable = CelMutableAst.fromCelAst(ast)
        var changed = false
        do {
            var pruned = false
            forEachNode(mutable.expr()) { node ->
                if (pruned || node.kind != Kind.CALL) return@forEachNode
                val call = node.call()
                val args = call.args()
                val constants = args.map(::constantBool)
                when {
                    call.function() == "_?_:_" && args.size == 3 && constants[0] != null -> {
                        replace(node, if (constants[0] == true) args[1] else args[2])
                        pruned = true
                    }

                    (call.function() == "_&&_" || call.function() == "_||_") && args.size == 2 -> {
                        // The value that decides the operator on its own: false for &&, true for ||.
                        val decisive = call.function() == "_||_"
                        val index = constants.indexOfFirst { it != null }.takeIf { it >= 0 } ?: return@forEachNode
                        if (constants[index] == decisive) {
                            node.setConstant(CelConstant.ofValue(decisive))
                        } else {
                            replace(node, args[1 - index])
                        }
                        pruned = true
                    }

                    call.function() == "!_" && args.size == 1 && constants[0] != null -> {
                        node.setConstant(CelConstant.ofValue(constants[0] != true))
                        pruned = true
                    }
                }
            }
            changed = changed || pruned
        } while (pruned)
        return if (changed) cel.check(mutable.toParsedAst()).ast else ast
    }

    /** The value of a bool constant, or null for any other expression. */
    private fun constantBool(expr: CelMutableExpr): Boolean? =
        if (expr.kind == Kind.CONSTANT && expr.constant().kind == CelConstant.Kind.BOOLEAN_VALUE) expr.constant().booleanValue() else null

    /** Makes [target] the expression [source] is, keeping its ID. */
    private fun replace(
        target: CelMutableExpr,
        source: CelMutableExpr,
    ) {
        when (source.kind) {
            Kind.CONSTANT -> target.setConstant(source.constant())
            Kind.IDENT -> target.setIdent(source.ident())
            Kind.SELECT -> target.setSelect(source.select())
            Kind.CALL -> target.setCall(source.call())
            Kind.LIST -> target.setList(source.list())
            Kind.STRUCT -> target.setStruct(source.struct())
            Kind.MAP -> target.setMap(source.map())
            Kind.COMPREHENSION -> target.setComprehension(source.comprehension())
            else -> error("unexpected ${source.kind}")
        }
    }

    /** Whether an expression is a constant that passes: true, or the empty string. */
    private fun alwaysPasses(ast: CelAbstractSyntaxTree): Boolean {
        val expr = ast.expr
        if (expr.exprKind().kind != Kind.CONSTANT) return false
        val constant = expr.constant()
        return (constant.kind == CelConstant.Kind.BOOLEAN_VALUE && constant.booleanValue()) ||
            (constant.kind == CelConstant.Kind.STRING_VALUE && constant.stringValue().isEmpty())
    }

    /** The lite runtime only creates messages it has a `CelLiteDescriptor` for, which these aren't. */
    private fun checkLiteRuntimeCanEvaluate(ast: CelAbstractSyntaxTree) {
        forEachNode(CelMutableAst.fromCelAst(ast).expr()) { node ->
            if (node.kind == Kind.STRUCT) {
                throw CompileException("message literals such as ${node.struct().messageName()}{} can't be evaluated on protobuf-javalite")
            }
        }
    }

    /** Replaces `rules.f`, `has(rules.f)`, `getField(rules, 'f')` and `rule` with their values. */
    private class Folding(
        private val ast: CelMutableAst,
        private val rules: Message,
        private val rule: FieldDescriptor?,
    ) {
        private val ids = IdGenerator(ast.expr())

        fun fold() = visit(ast.expr(), emptySet())

        private fun visit(
            expr: CelMutableExpr,
            shadowed: Set<String>,
        ) {
            when (expr.kind) {
                Kind.IDENT -> {
                    val name = expr.ident().name()
                    if (name in shadowed) return
                    if (name == "rule" && rule != null) {
                        become(expr, ids.value(rule, rules.getField(rule)))
                    } else if (name == "rules") {
                        throw CompileException("`rules` can only be read through its fields")
                    }
                }

                Kind.SELECT -> {
                    val select = expr.select()
                    val operand = select.operand()
                    if (operand.kind == Kind.IDENT && operand.ident().name() == "rules" && "rules" !in shadowed) {
                        val field = ruleField(select.field())
                        if (select.testOnly()) {
                            val present = if (field.isRepeated) rules.getRepeatedFieldCount(field) > 0 else rules.hasField(field)
                            expr.setConstant(CelConstant.ofValue(present))
                        } else {
                            become(expr, ids.value(field, rules.getField(field)))
                        }
                        ast.source().macroCalls.remove(expr.id())
                    } else {
                        visit(operand, shadowed)
                    }
                }

                Kind.CALL -> {
                    val call = expr.call()
                    val args = call.args()
                    if (call.function() == "getField" &&
                        !call.target().isPresent &&
                        args.size == 2 &&
                        args[0].kind == Kind.IDENT &&
                        args[0].ident().name() == "rules" &&
                        "rules" !in shadowed &&
                        args[1].kind == Kind.CONSTANT &&
                        args[1].constant().kind == CelConstant.Kind.STRING_VALUE
                    ) {
                        val field = ruleField(args[1].constant().stringValue())
                        become(expr, ids.value(field, rules.getField(field)))
                        return
                    }
                    call.target().ifPresent { visit(it, shadowed) }
                    args.forEach { visit(it, shadowed) }
                }

                Kind.LIST -> {
                    expr.list().elements().forEach { visit(it, shadowed) }
                }

                Kind.STRUCT -> {
                    expr.struct().entries().forEach { visit(it.value(), shadowed) }
                }

                Kind.MAP -> {
                    expr.map().entries().forEach {
                        visit(it.key(), shadowed)
                        visit(it.value(), shadowed)
                    }
                }

                Kind.COMPREHENSION -> {
                    val comprehension = expr.comprehension()
                    visit(comprehension.iterRange(), shadowed)
                    visit(comprehension.accuInit(), shadowed)
                    val inner = shadowed + listOf(comprehension.iterVar(), comprehension.iterVar2(), comprehension.accuVar())
                    visit(comprehension.loopCondition(), inner)
                    visit(comprehension.loopStep(), inner)
                    visit(comprehension.result(), inner)
                }

                else -> {}
            }
        }

        private fun ruleField(name: String): FieldDescriptor =
            rules.descriptorForType.findFieldByName(name)
                ?: throw CompileException("${rules.descriptorForType.fullName} has no field $name")

        private fun become(
            target: CelMutableExpr,
            source: CelMutableExpr,
        ) {
            when (source.kind) {
                Kind.CONSTANT -> target.setConstant(source.constant())
                Kind.LIST -> target.setList(source.list())
                Kind.CALL -> target.setCall(source.call())
                Kind.STRUCT -> target.setStruct(source.struct())
                else -> error("unexpected ${source.kind}")
            }
        }
    }

    /** Makes expressions with IDs that no expression in an AST has. */
    private class IdGenerator(
        root: CelMutableExpr,
    ) {
        private var next = 1L

        init {
            forEachNode(root) { next = maxOf(next, it.id() + 1) }
        }

        private fun nextId() = next++

        fun constant(value: CelConstant): CelMutableExpr = CelMutableExpr.ofConstant(nextId(), value)

        fun call(
            function: String,
            argument: String,
        ): CelMutableExpr = CelMutableExpr.ofCall(nextId(), CelMutableCall.create(function, constant(CelConstant.ofValue(argument))))

        /** A field's value in a rules message, as an expression. */
        fun value(
            field: FieldDescriptor,
            value: Any,
        ): CelMutableExpr {
            if (field.isMapField) throw CompileException("map rule ${field.fullName} can't be folded")
            if (field.isRepeated) {
                return CelMutableExpr.ofList(nextId(), CelMutableList.create((value as List<*>).map { scalar(field, it!!) }))
            }
            return scalar(field, value)
        }

        private fun scalar(
            field: FieldDescriptor,
            value: Any,
        ): CelMutableExpr =
            when (field.type!!) {
                FieldDescriptor.Type.BOOL -> {
                    constant(CelConstant.ofValue(value as Boolean))
                }

                FieldDescriptor.Type.STRING -> {
                    constant(CelConstant.ofValue(value as String))
                }

                FieldDescriptor.Type.BYTES -> {
                    constant(CelConstant.ofValue(CelByteString.of((value as ByteString).toByteArray())))
                }

                FieldDescriptor.Type.INT32, FieldDescriptor.Type.SINT32, FieldDescriptor.Type.SFIXED32 -> {
                    constant(CelConstant.ofValue((value as Int).toLong()))
                }

                FieldDescriptor.Type.INT64, FieldDescriptor.Type.SINT64, FieldDescriptor.Type.SFIXED64 -> {
                    constant(CelConstant.ofValue(value as Long))
                }

                FieldDescriptor.Type.UINT32, FieldDescriptor.Type.FIXED32 -> {
                    constant(CelConstant.ofValue(UnsignedLong.fromLongBits(Integer.toUnsignedLong(value as Int))))
                }

                FieldDescriptor.Type.UINT64, FieldDescriptor.Type.FIXED64 -> {
                    constant(CelConstant.ofValue(UnsignedLong.fromLongBits(value as Long)))
                }

                FieldDescriptor.Type.FLOAT -> {
                    constant(CelConstant.ofValue((value as Float).toDouble()))
                }

                FieldDescriptor.Type.DOUBLE -> {
                    constant(CelConstant.ofValue(value as Double))
                }

                FieldDescriptor.Type.ENUM -> {
                    constant(CelConstant.ofValue((value as EnumValueDescriptor).number.toLong()))
                }

                FieldDescriptor.Type.MESSAGE, FieldDescriptor.Type.GROUP -> {
                    message(value as Message)
                }
            }

        /**
         * A message, as CEL has it: a duration or timestamp as a call that makes one, a wrapper as the
         * value it wraps, and any other message as a literal, which folding must select fields from,
         * since the lite runtime can't make it.
         */
        private fun message(message: Message): CelMutableExpr {
            val descriptor = message.descriptorForType

            fun field(name: String) = message.getField(descriptor.findFieldByName(name))
            return when (descriptor.fullName) {
                "google.protobuf.Duration" -> {
                    call("duration", durationString(field("seconds") as Long, field("nanos") as Int))
                }

                "google.protobuf.Timestamp" -> {
                    call("timestamp", timestampString(field("seconds") as Long, field("nanos") as Int))
                }

                in WRAPPERS -> {
                    scalar(descriptor.findFieldByName("value"), field("value"))
                }

                "google.protobuf.Any", "google.protobuf.Struct", "google.protobuf.Value", "google.protobuf.ListValue" -> {
                    throw CompileException("rules of type ${descriptor.fullName} can't be folded")
                }

                else -> {
                    CelMutableExpr.ofStruct(
                        nextId(),
                        CelMutableStruct.create(
                            "." + descriptor.fullName,
                            message.allFields.map { (field, fieldValue) ->
                                CelMutableStruct.Entry.create(nextId(), field.name, value(field, fieldValue))
                            },
                        ),
                    )
                }
            }
        }
    }

    private companion object {
        val WRAPPERS =
            setOf(
                "google.protobuf.BoolValue",
                "google.protobuf.BytesValue",
                "google.protobuf.DoubleValue",
                "google.protobuf.FloatValue",
                "google.protobuf.Int32Value",
                "google.protobuf.Int64Value",
                "google.protobuf.StringValue",
                "google.protobuf.UInt32Value",
                "google.protobuf.UInt64Value",
            )

        fun durationString(
            seconds: Long,
            nanos: Int,
        ): String =
            BigDecimal
                .valueOf(seconds)
                .add(BigDecimal.valueOf(nanos.toLong(), 9))
                .stripTrailingZeros()
                .toPlainString() + "s"

        fun timestampString(
            seconds: Long,
            nanos: Int,
        ): String = Instant.ofEpochSecond(seconds, nanos.toLong()).toString()

        /** Calls [action] on every expression of the tree under [root]. */
        fun forEachNode(
            root: CelMutableExpr,
            action: (CelMutableExpr) -> Unit,
        ) {
            action(root)
            when (root.kind) {
                Kind.SELECT -> {
                    forEachNode(root.select().operand(), action)
                }

                Kind.CALL -> {
                    root.call().target().ifPresent { forEachNode(it, action) }
                    root.call().args().forEach { forEachNode(it, action) }
                }

                Kind.LIST -> {
                    root.list().elements().forEach { forEachNode(it, action) }
                }

                Kind.STRUCT -> {
                    root.struct().entries().forEach { forEachNode(it.value(), action) }
                }

                Kind.MAP -> {
                    root.map().entries().forEach {
                        forEachNode(it.key(), action)
                        forEachNode(it.value(), action)
                    }
                }

                Kind.COMPREHENSION -> {
                    root.comprehension().run {
                        listOf(iterRange(), accuInit(), loopCondition(), loopStep(), result()).forEach { forEachNode(it, action) }
                    }
                }

                else -> {}
            }
        }
    }
}
