package zip.trev.llc.protovalidatejavalite

import com.google.common.primitives.UnsignedLong
import dev.cel.common.values.CelByteString
import zip.trev.llc.protovalidatejavalite.compiled.Format
import zip.trev.llc.protovalidatejavalite.compiled.NativeRule
import zip.trev.llc.protovalidatejavalite.compiled.Part
import zip.trev.llc.protovalidatejavalite.compiled.Range
import zip.trev.llc.protovalidatejavalite.compiled.Scalar
import zip.trev.llc.protovalidatejavalite.compiled.Size
import zip.trev.llc.protovalidatejavalite.library.CustomOverload

/**
 * A standard rule, checked natively: it fails exactly when the CEL expression it replaces gives a violation,
 * as protovalidate-swift's native rules do.
 */
internal abstract class NativeCheck {
    /** Whether [value] breaks the rule. */
    abstract fun fails(value: Any): Boolean

    companion object {
        /** The check of a compiled native rule. */
        fun of(rule: NativeRule): NativeCheck =
            when (rule.checkCase) {
                NativeRule.CheckCase.NOT_EQUAL -> {
                    val expected = value(rule.notEqual)
                    check { !celEquals(it, expected) }
                }

                NativeRule.CheckCase.NOT_IN -> {
                    val values = rule.notIn.valuesList.map(::value)
                    check { value -> values.none { celEquals(value, it) } }
                }

                NativeRule.CheckCase.IS_IN -> {
                    val values = rule.isIn.valuesList.map(::value)
                    check { value -> values.any { celEquals(value, it) } }
                }

                NativeRule.CheckCase.RANGE -> {
                    range(rule.range)
                }

                NativeRule.CheckCase.NOT_FINITE -> {
                    check { value -> (value as Double).let { it.isNaN() || it.isInfinite() } }
                }

                NativeRule.CheckCase.SIZE -> {
                    size(rule.size)
                }

                NativeRule.CheckCase.PART -> {
                    part(rule.part)
                }

                NativeRule.CheckCase.EMPTY -> {
                    check { value ->
                        when (value) {
                            is String -> value.isEmpty()
                            is CelByteString -> value.isEmpty
                            else -> throw IllegalArgumentException("not a string or bytes")
                        }
                    }
                }

                NativeRule.CheckCase.FORMAT -> {
                    format(rule.format)
                }

                NativeRule.CheckCase.BYTES_SIZE -> {
                    val sizes = rule.bytesSize.sizesList.toSet()
                    check { value -> (value as CelByteString).let { !it.isEmpty && it.size() !in sizes } }
                }

                NativeRule.CheckCase.NOT_UNIQUE -> {
                    check { !CustomOverload.uniqueList(it as List<*>) }
                }

                else -> {
                    throw CompilationError("unknown native rule ${rule.id}: ${rule.checkCase}")
                }
            }

        private inline fun check(crossinline fails: (Any) -> Boolean): NativeCheck =
            object : NativeCheck() {
                override fun fails(value: Any): Boolean = fails(value)
            }

        /** A rule's value as CEL has it. */
        private fun value(scalar: Scalar): Any =
            when (scalar.kindCase) {
                Scalar.KindCase.INT -> scalar.int
                Scalar.KindCase.UINT -> UnsignedLong.fromLongBits(scalar.uint)
                Scalar.KindCase.DOUBLE -> scalar.double
                Scalar.KindCase.BOOL -> scalar.bool
                Scalar.KindCase.STRING -> scalar.string
                Scalar.KindCase.BYTES -> CelByteString.of(scalar.bytes.toByteArray())
                else -> throw CompilationError("a native rule's value is unset")
            }

        /** CEL's equality of two values of one type: NaN equals nothing, and -0.0 equals 0.0. */
        private fun celEquals(
            a: Any,
            b: Any,
        ): Boolean = if (a is Double && b is Double) ieeeEquals(a, b) else a == b

        /** IEEE 754's equality, which Kotlin's `==` has for values declared as Double, unlike `equals`. */
        private fun ieeeEquals(
            a: Double,
            b: Double,
        ): Boolean = a == b

        private fun range(range: Range): NativeCheck {
            val lower = if (range.hasLower()) value(range.lower) else null
            val upper = if (range.hasUpper()) value(range.upper) else null
            val shape = range.shape
            return check { value ->
                if (value is Double && value.isNaN()) return@check true
                val l = lower?.let { compare(value, it) } ?: 0
                val u = upper?.let { compare(value, it) } ?: 0
                when (shape) {
                    Range.Shape.SHAPE_LT -> u >= 0
                    Range.Shape.SHAPE_LTE -> u > 0
                    Range.Shape.SHAPE_GT -> l <= 0
                    Range.Shape.SHAPE_GTE -> l < 0
                    Range.Shape.SHAPE_GT_LT -> u >= 0 || l <= 0
                    Range.Shape.SHAPE_GT_LT_EXCLUSIVE -> u >= 0 && l <= 0
                    Range.Shape.SHAPE_GT_LTE -> u > 0 || l <= 0
                    Range.Shape.SHAPE_GT_LTE_EXCLUSIVE -> u > 0 && l <= 0
                    Range.Shape.SHAPE_GTE_LT -> u >= 0 || l < 0
                    Range.Shape.SHAPE_GTE_LT_EXCLUSIVE -> u >= 0 && l < 0
                    Range.Shape.SHAPE_GTE_LTE -> u > 0 || l < 0
                    Range.Shape.SHAPE_GTE_LTE_EXCLUSIVE -> u > 0 && l < 0
                    else -> throw CompilationError("unknown range shape $shape")
                }
            }
        }

        /** How [value] compares with [bound], numbers of one type; neither is NaN. */
        private fun compare(
            value: Any,
            bound: Any,
        ): Int =
            when (value) {
                is Long -> value.compareTo(bound as Long)

                is UnsignedLong -> value.compareTo(bound as UnsignedLong)

                // -0.0 and 0.0 are equal, as CEL compares them, though compareTo orders them.
                is Double -> if (ieeeEquals(value, bound as Double)) 0 else value.compareTo(bound)

                else -> throw IllegalArgumentException("not a number")
            }

        private fun size(size: Size): NativeCheck {
            val measure = size.measure
            val bound = size.bound
            val limit = size.limit
            return check { value ->
                val n: Long =
                    when (measure) {
                        Size.Measure.MEASURE_CODE_POINTS -> {
                            (value as String).let { it.codePointCount(0, it.length).toLong() }
                        }

                        Size.Measure.MEASURE_UTF8_BYTES -> {
                            utf8Length(value as String)
                        }

                        Size.Measure.MEASURE_COUNT -> {
                            when (value) {
                                is CelByteString -> value.size().toLong()
                                is List<*> -> value.size.toLong()
                                is Map<*, *> -> value.size.toLong()
                                else -> throw IllegalArgumentException("not bytes, a list or a map")
                            }
                        }

                        else -> {
                            throw CompilationError("unknown size measure $measure")
                        }
                    }
                val compared = java.lang.Long.compareUnsigned(n, limit)
                when (bound) {
                    Size.Bound.BOUND_EXACT -> compared != 0
                    Size.Bound.BOUND_MIN -> compared < 0
                    Size.Bound.BOUND_MAX -> compared > 0
                    else -> throw CompilationError("unknown size bound $bound")
                }
            }
        }

        /** The number of bytes of [s] in UTF-8, with an unpaired surrogate as the replacement character. */
        private fun utf8Length(s: String): Long {
            var n = 0L
            var i = 0
            while (i < s.length) {
                val c = s[i]
                n +=
                    when {
                        c.code < 0x80 -> {
                            1
                        }

                        c.code < 0x800 -> {
                            2
                        }

                        Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                            i++
                            4
                        }

                        else -> {
                            3
                        }
                    }
                i++
            }
            return n
        }

        private fun part(part: Part): NativeCheck {
            val expected = value(part.value)
            val kind = part.kind
            return check { value ->
                val found =
                    when (value) {
                        is String -> {
                            val s = expected as String
                            when (kind) {
                                Part.Kind.KIND_LACKS_PREFIX -> value.startsWith(s)
                                Part.Kind.KIND_LACKS_SUFFIX -> value.endsWith(s)
                                else -> value.contains(s)
                            }
                        }

                        is CelByteString -> {
                            val bytes = value.toByteArray()
                            val sub = (expected as CelByteString).toByteArray()
                            when (kind) {
                                Part.Kind.KIND_LACKS_PREFIX -> {
                                    bytes.size >= sub.size && (sub.indices).all { bytes[it] == sub[it] }
                                }

                                Part.Kind.KIND_LACKS_SUFFIX -> {
                                    bytes.size >= sub.size && (sub.indices).all { bytes[bytes.size - sub.size + it] == sub[it] }
                                }

                                else -> {
                                    indexOf(bytes, sub) >= 0
                                }
                            }
                        }

                        else -> {
                            throw IllegalArgumentException("not a string or bytes")
                        }
                    }
                if (kind == Part.Kind.KIND_HAS_PART) found else !found
            }
        }

        private fun indexOf(
            bytes: ByteArray,
            sub: ByteArray,
        ): Int {
            if (sub.isEmpty()) return 0
            outer@ for (start in 0..bytes.size - sub.size) {
                for (j in sub.indices) {
                    if (bytes[start + j] != sub[j]) continue@outer
                }
                return start
            }
            return -1
        }

        private fun format(format: Format): NativeCheck {
            val emptyPasses = format.emptyPasses
            val version = format.version
            val strict = format.strict
            val matches: (String) -> Boolean =
                when (format.kind) {
                    Format.Kind.KIND_EMAIL -> CustomOverload::isEmail
                    Format.Kind.KIND_HOSTNAME -> CustomOverload::isHostname
                    Format.Kind.KIND_IP -> { s -> CustomOverload.isIp(s, version) }
                    Format.Kind.KIND_IP_PREFIX -> { s -> CustomOverload.isIpPrefix(s, version, strict) }
                    Format.Kind.KIND_URI -> CustomOverload::isUri
                    Format.Kind.KIND_URI_REF -> CustomOverload::isUriRef
                    Format.Kind.KIND_ADDRESS -> { s -> CustomOverload.isHostname(s) || CustomOverload.isIp(s, 0) }
                    Format.Kind.KIND_HOST_AND_PORT -> { s -> CustomOverload.isHostAndPort(s, true) }
                    Format.Kind.KIND_UUID -> ::isUuid
                    Format.Kind.KIND_TUUID -> { s -> s.length == 32 && s.all(::isHex) }
                    Format.Kind.KIND_ULID -> ::isUlid
                    else -> throw CompilationError("unknown format ${format.kind}")
                }
            return check { value ->
                val s = value as String
                if (emptyPasses && s.isEmpty()) false else !matches(s)
            }
        }

        /** `^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$` */
        private fun isUuid(s: String): Boolean =
            s.length == 36 && s.indices.all { i -> if (i == 8 || i == 13 || i == 18 || i == 23) s[i] == '-' else isHex(s[i]) }

        /** `^[0-7][0-9A-HJKMNP-TV-Za-hjkmnp-tv-z]{25}$` */
        private fun isUlid(s: String): Boolean {
            if (s.length != 26 || s[0] !in '0'..'7') return false
            for (i in 1 until 26) {
                val c = s[i]
                val lower = c.lowercaseChar()
                val valid = c in '0'..'9' || (c.code < 0x80 && lower in 'a'..'z' && lower !in "ilou")
                if (!valid) return false
            }
            return true
        }

        private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
    }
}
