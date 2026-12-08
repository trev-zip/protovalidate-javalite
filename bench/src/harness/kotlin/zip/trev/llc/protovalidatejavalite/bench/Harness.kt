// What the JVM sides of the benchmarks share: timing a benchmark as the Go side does, and writing its
// result in the Go side's form, a line per benchmark and implementation: its name, the implementation,
// the median and fastest times per operation in nanoseconds, and what it checks, such as the number of
// violations.
package zip.trev.llc.protovalidatejavalite.bench

import java.io.File
import kotlin.system.exitProcess

/** What a benchmarked function gives, so that the JIT can't optimize its work away. */
@Volatile
var sink: Any? = null

/**
 * How long each sample runs, and how many are taken, after the function has warmed up: run for at least
 * [warmupNanos], and then until its time per call, over windows of [windowNanos], stops improving, or for at
 * most [maxWarmupNanos].
 */
class Sampling(
    val sampleNanos: Long,
    val samples: Int,
    val warmupNanos: Long,
    val maxWarmupNanos: Long,
    val windowNanos: Long,
)

/** A side's options: `[-quick] [-filter RE] DIR`. */
class Options(
    val sampling: Sampling,
    val filter: Regex,
    val dir: File,
)

fun parseOptions(
    side: String,
    args: Array<String>,
): Options {
    var quick = false
    var filter = Regex("")
    var dir: File? = null
    var i = 0
    while (i < args.size) {
        when (val arg = args[i]) {
            "-quick" -> {
                quick = true
            }

            "-filter" -> {
                filter = Regex(args.getOrNull(++i) ?: usage(side))
            }

            else -> {
                if (dir != null || arg.startsWith("-")) usage(side)
                dir = File(arg)
            }
        }
        i++
    }
    // The JIT compiles a function after it has run for a while, and recompiles it as it learns more, so each
    // benchmark runs for half a second, and then until it is no faster, for up to 10 seconds, before it is
    // calibrated and sampled.
    val sampling =
        if (quick) {
            Sampling(1_000_000, 3, 1_000_000, 1_000_000, 1_000_000)
        } else {
            Sampling(20_000_000, 25, 500_000_000, 10_000_000_000, 100_000_000)
        }
    return Options(sampling, filter, dir ?: usage(side))
}

private fun usage(side: String): Nothing {
    System.err.println("usage: $side [-quick] [-filter RE] DIR")
    exitProcess(2)
}

class Runner(
    private val options: Options,
) {
    val dir: File get() = options.dir

    /** Whether the filter lets the benchmark [name] run. */
    fun runs(name: String): Boolean = options.filter.containsMatchIn(name)

    /** Measures [fn] as the benchmark [name] of the implementation [impl], which checks [check], and gives its median time. */
    fun bench(
        name: String,
        impl: String,
        check: String,
        fn: () -> Any?,
    ): Double = benchOver(name, impl, check, 0.0, fn)

    /** [bench], with the times less a [baseline]'s, which noise can make negative. */
    fun benchOver(
        name: String,
        impl: String,
        check: String,
        baseline: Double,
        fn: () -> Any?,
    ): Double {
        if (!runs(name)) return 0.0
        System.err.println("$name ($impl)")
        val (median, fastest) = measure(fn)
        println(
            String.format(
                java.util.Locale.ROOT,
                "%s\t%s\t%.1f\t%.1f\t%s",
                name,
                impl,
                maxOf(0.0, median - baseline),
                maxOf(0.0, fastest - baseline),
                check,
            ),
        )
        System.out.flush()
        return median
    }

    /**
     * The median and fastest of the sampling's times per call of [fn], in nanoseconds, with each sample
     * calling it as many times as fill its time, after it has warmed up. It first collects the garbage that
     * earlier benchmarks left, so that collecting it doesn't slow this one down.
     */
    fun measure(fn: () -> Any?): Pair<Double, Double> {
        val sampling = options.sampling
        System.gc()
        warmUp(fn)
        var iterations = 1L
        while (true) {
            val elapsed = time(fn, iterations)
            if (elapsed >= sampling.sampleNanos / 4) {
                iterations = maxOf(1L, (iterations.toDouble() * sampling.sampleNanos / elapsed).toLong())
                break
            }
            iterations *= 2
        }
        val perCall = DoubleArray(sampling.samples) { time(fn, iterations).toDouble() / iterations }
        perCall.sort()
        val n = perCall.size
        val median = if (n % 2 == 1) perCall[n / 2] else (perCall[n / 2 - 1] + perCall[n / 2]) / 2
        return median to perCall[0]
    }

    /**
     * Runs [fn] for the sampling's warmup: until five windows in a row are no more than 2% faster than the
     * fastest before them, once it has run for the least warmup.
     */
    private fun warmUp(fn: () -> Any?) {
        val sampling = options.sampling
        val start = System.nanoTime()
        var fastest = Double.MAX_VALUE
        var steady = 0
        while (true) {
            val windowStart = System.nanoTime()
            var calls = 0L
            var now = windowStart
            while (now - windowStart < sampling.windowNanos) {
                sink = fn()
                calls++
                now = System.nanoTime()
            }
            val perCall = (now - windowStart).toDouble() / calls
            if (perCall < fastest * 0.98) {
                fastest = perCall
                steady = 0
            } else {
                steady++
            }
            val elapsed = now - start
            if ((elapsed >= sampling.warmupNanos && steady >= 5) || elapsed >= sampling.maxWarmupNanos) return
        }
    }

    private fun time(
        fn: () -> Any?,
        iterations: Long,
    ): Long {
        val start = System.nanoTime()
        for (i in 0 until iterations) sink = fn()
        return System.nanoTime() - start
    }

    /** The lines of the file [name] in the benchmarks' directory, but for empty ones and comments. */
    fun lines(name: String): List<String> = File(dir, name).readLines().filter { it.isNotEmpty() && !it.startsWith("#") }

    /** The cases of cases.tsv: each one's name, its message's type, and whether it is valid. */
    fun cases(): List<Case> =
        lines("cases.tsv").map { line ->
            val fields = line.split("\t")
            require(fields.size == 3) { "cases.tsv: malformed line $line" }
            Case(fields[0], fields[1], fields[2] == "valid", File(dir, "${fields[0]}.binpb").readBytes())
        }

    /** The expressions of cel.tsv, by name. */
    fun expressions(): List<Pair<String, String>> =
        lines("cel.tsv").map { line ->
            val tab = line.indexOf('\t')
            require(tab >= 0) { "cel.tsv: malformed line $line" }
            line.substring(0, tab) to line.substring(tab + 1)
        }
}

/** A message to validate: its name, its type's full name, whether it is valid, and its encoding. */
class Case(
    val name: String,
    val typeName: String,
    val valid: Boolean,
    val encoded: ByteArray,
)

/** Fails unless [check], what validating [case] gave, says what cases.tsv says it should. */
fun expectValidity(
    case: Case,
    check: String,
) {
    check((check == "ok") == case.valid) {
        "${case.name}: expected it to be ${if (case.valid) "valid" else "invalid"}, got $check"
    }
}

/** A CEL result as the Go side writes it: as Go formats it, and strings quoted. */
fun celCheck(value: Any?): String =
    when (value) {
        is Boolean, is Long -> value.toString()
        is String -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        else -> error("unexpected result $value (${value?.javaClass})")
    }

/** The variables of cel.tsv's expressions, as its comment declares them. */
val celVariables: Map<String, Any> =
    mapOf(
        "name" to "alice-example",
        "email" to "alice@example.com",
        "age" to 42L,
        "score" to 87.5,
        "tags" to listOf("a", "b", "c", "d", "e"),
        "scores" to linkedMapOf("math" to 90L, "art" to 75L, "history" to 82L),
    )
