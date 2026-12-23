package zip.trev.llc.protovalidatejavalite.compiler

import dev.cel.common.CelAbstractSyntaxTree
import dev.cel.common.ast.CelExpr
import dev.cel.common.ast.CelExpr.ExprKind.Kind
import dev.cel.common.types.CelType
import dev.cel.common.types.ListType
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType

/**
 * The names of the fields that a type-checked expression selects from `google.protobuf.Any` values, which
 * the lite runtime can only do when the `Any` packs a `google.protobuf.Struct`.
 *
 * The checker's types don't tell on their own: `dyn(this.any)` is dynamic, but so are the JSON values that
 * can be selected from. So this follows the `Any`s from the fields and variables of that type through the
 * expression. What is selected from an `Any`, or is an item of one, is JSON if it is anything, so in
 * `this.any.a.b` only `a` counts.
 */
internal fun fieldsSelectedFromAnys(ast: CelAbstractSyntaxTree): Set<String> = AnySelections(ast).run { fields.also { visit(ast.expr) } }

private class AnySelections(
    private val ast: CelAbstractSyntaxTree,
) {
    val fields = LinkedHashSet<String>()

    /** Where a value can hold an `Any`: whether it can be one, and the same of its items, if it's a list, or values, if it's a map. */
    data class Holds(
        val any: Boolean = false,
        val elements: Holds? = null,
    ) {
        fun or(other: Holds): Holds =
            Holds(
                any || other.any,
                if (elements != null && other.elements != null) elements.or(other.elements) else elements ?: other.elements,
            )
    }

    private fun typeOf(expr: CelExpr): CelType = ast.getType(expr.id()).orElse(SimpleType.DYN)

    private fun holds(type: CelType): Holds =
        when (type) {
            SimpleType.ANY -> Holds(any = true)
            is ListType -> Holds(elements = holds(type.elemType()))
            is MapType -> Holds(elements = holds(type.valueType()))
            else -> NOTHING
        }

    /** Visits an expression, given what the variables that comprehensions bind hold, and returns what its value holds. */
    fun visit(
        expr: CelExpr,
        bound: Map<String, Holds> = emptyMap(),
    ): Holds {
        when (expr.exprKind().kind) {
            Kind.IDENT -> {
                return bound[expr.ident().name()] ?: holds(typeOf(expr))
            }

            Kind.SELECT -> {
                val select = expr.select()
                val operand = visit(select.operand(), bound)
                if (operand.any) fields += select.field()
                if (select.testOnly()) return NOTHING
                // A map's value, or a message's field, which has a type.
                return operand.elements ?: holds(typeOf(expr))
            }

            Kind.CALL -> {
                val call = expr.call()
                call.target().ifPresent { visit(it, bound) }
                val args = call.args().map { visit(it, bound) }
                return when (call.function()) {
                    "_?_:_" -> args[1].or(args[2])
                    "_+_" -> args[0].or(args[1])
                    "_[_]" -> args[0].elements ?: NOTHING
                    "dyn" -> args[0]
                    else -> holds(typeOf(expr))
                }
            }

            Kind.LIST -> {
                return Holds(elements = expr.list().elements().fold(NOTHING) { held, element -> held.or(visit(element, bound)) })
            }

            Kind.MAP -> {
                return Holds(
                    elements =
                        expr.map().entries().fold(NOTHING) { held, entry ->
                            visit(entry.key(), bound)
                            held.or(visit(entry.value(), bound))
                        },
                )
            }

            Kind.COMPREHENSION -> {
                val comprehension = expr.comprehension()
                val range = visit(comprehension.iterRange(), bound)
                // The macros iterate over a list's items, or a map's keys.
                val item = if (typeOf(comprehension.iterRange()) is MapType) NOTHING else range.elements ?: NOTHING
                val inner = bound + (comprehension.iterVar() to item)
                var accumulated = visit(comprehension.accuInit(), bound)
                // The accumulator holds what the steps add to it. The macros' steps only add items to it,
                // or replace it, so this ends.
                while (true) {
                    val variables = inner + (comprehension.accuVar() to accumulated)
                    visit(comprehension.loopCondition(), variables)
                    val next = accumulated.or(visit(comprehension.loopStep(), variables))
                    if (next == accumulated) break
                    accumulated = next
                }
                return visit(comprehension.result(), bound + (comprehension.accuVar() to accumulated))
            }

            // Constants, and message literals, which the compiler has rejected.
            else -> {
                return NOTHING
            }
        }
    }

    private companion object {
        val NOTHING = Holds()
    }
}
