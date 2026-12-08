// The java side of the benchmarks (see bench/README.md): protovalidate-java on the messages the Go side
// writes, with bench.proto's protobuf-java classes, and cel-java on cel.tsv's expressions. Android apps
// can't use it, as protobuf-java and protobuf-javalite hold the same classes, but it is what
// protovalidate-javalite would be on the JVM.
//
//     bench-java [-quick] [-filter RE] DIR
package zip.trev.llc.protovalidatejavalite.bench

import bench.v1.Bench
import build.buf.protovalidate.Config
import build.buf.protovalidate.ValidationResult
import build.buf.protovalidate.ValidatorFactory
import com.google.protobuf.Message
import com.google.protobuf.Parser
import dev.cel.bundle.CelFactory
import dev.cel.common.CelOptions
import dev.cel.common.types.ListType
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType
import dev.cel.parser.CelStandardMacro

fun main(args: Array<String>) {
    val runner = Runner(parseOptions("bench-java", args))
    protovalidate(runner)
    cel(runner)
}

/**
 * Making a validator, compiling each message type's rules, and validating each case: decoded, as
 * protovalidate-java validates messages (`java`), from its encoding, as protovalidate-javalite validates
 * them (`java-decode`), and decoded with the standard rules evaluated as CEL rather than natively
 * (`java-cel`). protovalidate-java compiles a type's rules when a validator is made with it, or first sees
 * it, so compiling a type is making a validator with it, less making one without, which is measured just
 * before, once the JIT has compiled what it runs.
 */
private fun protovalidate(runner: Runner) {
    val newValidator = { ValidatorFactory.newBuilder().build() }
    runner.bench("new", "java", "ok", newValidator)

    val validator = newValidator()
    val celValidator = ValidatorFactory.newBuilder().withConfig(Config.newBuilder().setEnableNativeRules(false).build()).build()
    val compiled = HashSet<String>()
    for (case in runner.cases()) {
        val simpleName = case.typeName.substringAfterLast('.')
        val compile = "compile/${case.typeName}"
        if (compiled.add(case.typeName) && runner.runs(compile)) {
            val descriptor = Bench.getDescriptor().findMessageTypeByName(simpleName)
            val baseline = runner.measure(newValidator).first
            runner.benchOver(compile, "java", "ok", baseline) {
                ValidatorFactory.newBuilder().buildWithDescriptors(listOf(descriptor), false)
            }
        }

        @Suppress("UNCHECKED_CAST")
        val parser = Class.forName("bench.v1.Bench\$$simpleName").getMethod("parser").invoke(null) as Parser<Message>
        val message = parser.parseFrom(case.encoded)
        val check = validationCheck(validator.validate(message))
        expectValidity(case, check)
        runner.bench("validate/${case.name}", "java", check) { validator.validate(message) }
        runner.bench("validate/${case.name}", "java-decode", check) { validator.validate(parser.parseFrom(case.encoded)) }
        runner.bench("validate/${case.name}", "java-cel", validationCheck(celValidator.validate(message))) {
            celValidator.validate(message)
        }
    }
}

/** "ok" for a valid message, and "violations=N" for one with N violations. */
private fun validationCheck(result: ValidationResult): String = if (result.isSuccess) "ok" else "violations=${result.violations.size}"

/** Compiling (parsing, checking and planning) and evaluating cel.tsv's expressions with cel-java, on the planner runtime, as protovalidate-java evaluates rules. */
private fun cel(runner: Runner) {
    val cel =
        CelFactory
            .plannerCelBuilder()
            .setOptions(CelOptions.current().enableHeterogeneousNumericComparisons(true).build())
            .setStandardMacros(CelStandardMacro.STANDARD_MACROS)
            .addVar("name", SimpleType.STRING)
            .addVar("email", SimpleType.STRING)
            .addVar("age", SimpleType.INT)
            .addVar("score", SimpleType.DOUBLE)
            .addVar("tags", ListType.create(SimpleType.STRING))
            .addVar("scores", MapType.create(SimpleType.STRING, SimpleType.INT))
            .build()
    for ((name, expression) in runner.expressions()) {
        val compile = { cel.createProgram(cel.compile(expression).ast) }
        val program = compile()
        val check = celCheck(program.eval(celVariables))
        runner.bench("cel_compile/$name", "java", "ok", compile)
        runner.bench("cel_eval/$name", "java", check) { program.eval(celVariables) }
    }
}
