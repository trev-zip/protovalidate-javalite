// Type-checks cel.tsv's expressions with cel-java, as the compiler type-checks rules where code is
// generated, and writes each one's cel.expr.CheckedExpr to OUTPUT/NAME.binpb, for the javalite side,
// whose runtime only plans and evaluates checked expressions. They are not optimized, as cel-go and
// cel-java don't optimize the expressions they compile in the other sides.
//
//     prepare CEL_TSV OUTPUT
package zip.trev.llc.protovalidatejavalite.bench

import dev.cel.bundle.CelFactory
import dev.cel.common.CelOptions
import dev.cel.common.CelProtoAbstractSyntaxTree
import dev.cel.common.types.ListType
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType
import dev.cel.parser.CelStandardMacro
import java.io.File

fun main(args: Array<String>) {
    val (tsvPath, outputPath) = args
    val output = File(outputPath).apply { mkdirs() }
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
    for (line in File(tsvPath).readLines()) {
        if (line.isEmpty() || line.startsWith("#")) continue
        val tab = line.indexOf('\t')
        require(tab >= 0) { "cel.tsv: malformed line $line" }
        val ast = cel.compile(line.substring(tab + 1)).ast
        File(output, "${line.substring(0, tab)}.binpb")
            .writeBytes(CelProtoAbstractSyntaxTree.fromCelAst(ast).toCheckedExpr().toByteArray())
    }
}
