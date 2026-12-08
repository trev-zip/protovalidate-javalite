// Writes compiled rules, encoded messages and the results that cel-java's full runtime gets for them, so
// that the runtime's tests can check that its lite runtime gets the same results from the compiled
// rules over the encoded messages. The two halves can't share a classpath: they hold the same classes,
// built for protobuf-java here and for protobuf-javalite there.
package zip.trev.llc.protovalidatejavalite.compiler

import build.buf.validate.DurationRules
import build.buf.validate.FieldRules
import build.buf.validate.Int32Rules
import build.buf.validate.StringRules
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Duration
import com.google.protobuf.Message
import dev.cel.bundle.CelFactory
import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.types.StructTypeReference
import dev.cel.expr.CheckedExpr
import dev.cel.expr.Reference
import dev.cel.expr.Type
import dev.cel.optimizer.CelOptimizerFactory
import dev.cel.parser.CelStandardMacro
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiled.MessageType
import zip.trev.llc.protovalidatejavalite.compiled.Rule
import zip.trev.llc.protovalidatejavalite.compiler.cel.SelectOptimizer
import java.io.File
import build.buf.validate.Rule as CelRule

/** Expressions over `this`, a message of [descriptor]'s type, and messages to evaluate them over. */
private class Subject(
    val descriptor: Descriptor,
    val expressions: List<String>,
    val messages: List<Message>,
)

private val subjects =
    listOf(
        // Nesting, oneofs, repetition and well-known types.
        Subject(
            FieldRules.getDescriptor(),
            listOf(
                "this.string.min_len == 3u && this.string.prefix.startsWith('ab')",
                "has(this.string.max_len)",
                "has(this.string) ? this.string.prefix : 'none'",
                "this.string.example.size() == 2 && this.string.example[1] == 'y'",
                "has(this.int32) || this.int32.const == 0",
                "this.duration.lt == duration('5s')",
                "this.cel.exists(r, r.id == 'a')",
                "this.cel.size() > 0 && this.cel[0].expression.endsWith('> 0')",
            ),
            listOf(
                FieldRules.getDefaultInstance(),
                FieldRules
                    .newBuilder()
                    .setString(
                        StringRules
                            .newBuilder()
                            .setMinLen(3)
                            .setPrefix("abc")
                            .addExample("x")
                            .addExample("y"),
                    ).addCel(CelRule.newBuilder().setId("a").setExpression("this > 0"))
                    .build(),
                FieldRules.newBuilder().setInt32(Int32Rules.newBuilder().setConst(0)).build(),
                FieldRules
                    .newBuilder()
                    .setDuration(DurationRules.newBuilder().setLt(Duration.newBuilder().setSeconds(5)))
                    .addCel(CelRule.newBuilder().setId("b"))
                    .build(),
            ),
        ),
        // Maps, whose encoding in select-optimized expressions changes between cel-java versions.
        Subject(
            CheckedExpr.getDescriptor(),
            listOf(
                "this.reference_map.size()",
                "1 in this.reference_map",
                "this.reference_map[1].name",
                "this.type_map.exists(k, this.type_map[k].primitive == 2)",
            ),
            listOf(
                CheckedExpr
                    .newBuilder()
                    .putReferenceMap(1, Reference.newBuilder().setName("x").build())
                    .putReferenceMap(3, Reference.newBuilder().setName("y").build())
                    .putTypeMap(1, Type.newBuilder().setPrimitive(Type.PrimitiveType.INT64).build())
                    .build(),
                CheckedExpr
                    .newBuilder()
                    .putReferenceMap(1, Reference.getDefaultInstance())
                    .putTypeMap(4, Type.newBuilder().setPrimitive(Type.PrimitiveType.BOOL).build())
                    .build(),
            ),
        ),
    )

fun main(args: Array<String>) {
    val (outputPath, conformancePath, fixturesPath) = args
    val output = File(outputPath).apply { mkdirs() }

    // protovalidate's conformance cases, compiled as CEL, without native checks, so that the runtime's tests
    // can check that the lite runtime can plan every rule.
    val conformance = RuleCompiler(FileDescriptorSet.parseFrom(File(conformancePath).readBytes()), native = false)
    val cases = conformance.messageTypes.filter { it.startsWith("buf.validate.conformance.cases.") }
    File(output, "conformance.binpb").writeBytes(conformance.compile(cases).toByteArray())

    // The tests' own protos, which the runtime's tests validate hand-encoded messages of.
    val fixtures = RuleCompiler(FileDescriptorSet.parseFrom(File(fixturesPath).readBytes()))
    File(output, "fixtures.binpb").writeBytes(fixtures.compile(fixtures.messageTypes.filter { it.startsWith("fixtures.") }).toByteArray())

    val rules = CompiledRules.newBuilder().setVersion(1)
    subjects.forEachIndexed { typeIndex, subject ->
        val cel =
            CelFactory
                .plannerCelBuilder()
                .setStandardMacros(CelStandardMacro.STANDARD_MACROS)
                .addMessageTypes(subject.descriptor)
                .addVar("this", StructTypeReference.create(subject.descriptor.fullName))
                .build()
        val optimizer =
            CelOptimizerFactory
                .standardCelOptimizerBuilder(cel)
                .addAstOptimizers(SelectOptimizer.newInstance(subject.descriptor.file))
                .build()

        val asts = subject.expressions.map { cel.compile(it).ast }
        val type =
            MessageType
                .newBuilder()
                .setName(subject.descriptor.fullName)
                .setHasRules(true)
        subject.expressions.zip(asts).forEachIndexed { index, (expression, ast) ->
            type.addRules(
                Rule
                    .newBuilder()
                    .setId("rule$index")
                    .setExpression(expression)
                    .setChecked(CelProtoAbstractSyntaxTree.fromCelAst(optimizer.optimize(ast)).toCheckedExpr()),
            )
        }
        rules.addTypes(type)

        val programs = asts.map { cel.createProgram(it) }
        val dir = File(output, "type$typeIndex").apply { mkdirs() }
        subject.messages.forEachIndexed { index, message ->
            File(dir, "message$index.binpb").writeBytes(message.toByteArray())
            val results = programs.map { it.eval(mapOf("this" to message)).toString() }
            File(dir, "message$index.txt").writeText(results.joinToString("\n", postfix = "\n"))
        }
    }
    File(output, "rules.binpb").writeBytes(rules.build().toByteArray())
}
