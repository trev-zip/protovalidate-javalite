package zip.trev.llc.protovalidatejavalite.compiler

import dev.cel.expr.Expr
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiled.Rule

/** The functions that an expression calls. */
fun functionsOf(expr: Expr): Set<String> = names(expr).first

/** The variables that an expression reads, other than those its comprehensions bind. */
fun variablesOf(expr: Expr): Set<String> = names(expr).second

/** Every CEL rule of the compiled types, with its type's name. */
fun CompiledRules.allRules(): List<Pair<String, Rule>> =
    typesList.flatMap { type ->
        (type.rulesList + type.fieldsList.flatMap { it.value.rulesList + it.items.rulesList + it.keys.rulesList + it.values.rulesList })
            .map { type.name to it }
    }

private fun names(expr: Expr): Pair<Set<String>, Set<String>> {
    val functions = mutableSetOf<String>()
    val variables = mutableSetOf<String>()

    fun walk(
        e: Expr,
        bound: Set<String>,
    ) {
        when (e.exprKindCase) {
            Expr.ExprKindCase.IDENT_EXPR -> {
                if (e.identExpr.name !in bound) variables += e.identExpr.name
            }

            Expr.ExprKindCase.SELECT_EXPR -> {
                walk(e.selectExpr.operand, bound)
            }

            Expr.ExprKindCase.CALL_EXPR -> {
                functions += e.callExpr.function
                if (e.callExpr.hasTarget()) walk(e.callExpr.target, bound)
                e.callExpr.argsList.forEach { walk(it, bound) }
            }

            Expr.ExprKindCase.LIST_EXPR -> {
                e.listExpr.elementsList.forEach { walk(it, bound) }
            }

            Expr.ExprKindCase.STRUCT_EXPR -> {
                e.structExpr.entriesList.forEach { walk(it.value, bound) }
            }

            Expr.ExprKindCase.COMPREHENSION_EXPR -> {
                e.comprehensionExpr.run {
                    walk(iterRange, bound)
                    walk(accuInit, bound)
                    val inner = bound + listOf(iterVar, iterVar2, accuVar)
                    listOf(loopCondition, loopStep, result).forEach { walk(it, inner) }
                }
            }

            else -> {}
        }
    }
    walk(expr, emptySet())
    return functions to variables
}
