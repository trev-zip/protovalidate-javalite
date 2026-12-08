// The javalite side of the benchmarks (see bench/README.md): protovalidate-javalite on the messages the Go
// side writes, with the rules class protoc-gen-protovalidate-javalite generated for bench.proto, and CEL's
// lite runtime on cel.tsv's expressions, which the build type-checked.
//
//     bench-javalite [-quick] [-filter RE] DIR
package zip.trev.llc.protovalidatejavalite.bench

import bench.v1.BenchValidationRules
import com.google.protobuf.MessageLite
import dev.cel.common.CelOptions
import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.expr.CheckedExpr
import dev.cel.runtime.CelLiteRuntimeFactory
import dev.cel.runtime.CelStandardFunctions
import zip.trev.llc.protovalidatejavalite.ValidationError
import zip.trev.llc.protovalidatejavalite.Validator
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules

fun main(args: Array<String>) {
    val runner = Runner(parseOptions("bench-javalite", args))
    protovalidate(runner)
    cel(runner)
}

/**
 * Making a validator, compiling each message type's rules, and validating each case: from its encoding
 * (`javalite`), and as a protobuf-javalite message, found by its class (`javalite-message`), which the
 * runtime encodes to validate. The build compiled the rules, so compiling a type at runtime plans them, and
 * those of the types it holds. A validator compiles a type once, so compiling a type is making a validator
 * of the decoded compiled rules and compiling the type with it, less making one, which is measured just
 * before, once the JIT has compiled what it runs.
 */
private fun protovalidate(runner: Runner) {
    runner.bench("new", "javalite", "ok") { Validator.fromEncoded(BenchValidationRules.encoded()) }

    val rules = CompiledRules.parseFrom(BenchValidationRules.encoded())
    val newValidator = { Validator(listOf(rules)) }
    val validator = newValidator()
    val compiled = HashSet<String>()
    for (case in runner.cases()) {
        val compile = "compile/${case.typeName}"
        if (compiled.add(case.typeName) && runner.runs(compile)) {
            val baseline = runner.measure(newValidator).first
            runner.benchOver(compile, "javalite", "ok", baseline) { newValidator().compile(case.typeName) }
        }

        val type = validator.compile(case.typeName)
        val check = validationCheck { type.validate(case.encoded) }
        expectValidity(case, check)
        runner.bench("validate/${case.name}", "javalite", check) { validate { type.validate(case.encoded) } }

        val message = parse(case)
        val messageCheck = validationCheck { validator.validate(message) }
        runner.bench("validate/${case.name}", "javalite-message", messageCheck) { validate { validator.validate(message) } }
    }
}

/** [case]'s message, decoded with its protobuf-javalite class, a member of bench.proto's outer class. */
private fun parse(case: Case): MessageLite {
    val messageClass = Class.forName("bench.v1.Bench\$${case.typeName.substringAfterLast('.')}")
    return messageClass.getMethod("parseFrom", ByteArray::class.java).invoke(null, case.encoded) as MessageLite
}

/** "ok" when [validate] passes, and "violations=N" when it finds N violations. */
private fun validationCheck(validate: () -> Unit): String =
    try {
        validate()
        "ok"
    } catch (e: ValidationError) {
        "violations=${e.violations.size}"
    }

/** What [validate] throws for an invalid message, or null. */
private inline fun validate(validate: () -> Unit): Any? =
    try {
        validate()
        null
    } catch (e: ValidationError) {
        e
    }

/**
 * Planning and evaluating cel.tsv's expressions on CEL's lite runtime, set up as the runtime sets it up
 * for rules, with the expressions the build type-checked. The lite runtime has no parser or checker, so
 * planning (`cel_plan`) is what it does of what the other sides' `cel_compile` does.
 */
private fun cel(runner: Runner) {
    val runtime =
        CelLiteRuntimeFactory
            .newLiteRuntimeBuilder()
            .setOptions(CelOptions.current().enableHeterogeneousNumericComparisons(true).build())
            .setStandardFunctions(CelStandardFunctions.ALL_STANDARD_FUNCTIONS)
            .build()
    for ((name, _) in runner.expressions()) {
        val resource = object {}.javaClass.getResourceAsStream("/cel/$name.binpb") ?: error("$name: not type-checked by the build")
        val ast = CelProtoAbstractSyntaxTree.fromCheckedExpr(resource.use { CheckedExpr.parseFrom(it) }).ast
        val program = runtime.createProgram(ast)
        val check = celCheck(program.eval(celVariables))
        runner.bench("cel_plan/$name", "javalite", "ok") { runtime.createProgram(ast) }
        runner.bench("cel_eval/$name", "javalite", check) { program.eval(celVariables) }
    }
}
