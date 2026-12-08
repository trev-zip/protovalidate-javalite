package zip.trev.llc.protovalidatejavalite.compiler

import build.buf.validate.FieldPath
import com.google.protobuf.ByteString
import com.google.protobuf.Descriptors.EnumValueDescriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import dev.cel.common.types.CelType
import dev.cel.common.types.ListType
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType
import dev.cel.expr.CheckedExpr
import dev.cel.expr.Constant
import zip.trev.llc.protovalidatejavalite.compiled.Format
import zip.trev.llc.protovalidatejavalite.compiled.NativeRule
import zip.trev.llc.protovalidatejavalite.compiled.Part
import zip.trev.llc.protovalidatejavalite.compiled.Range
import zip.trev.llc.protovalidatejavalite.compiled.Scalar
import zip.trev.llc.protovalidatejavalite.compiled.Scalars
import zip.trev.llc.protovalidatejavalite.compiled.Size
import zip.trev.llc.protovalidatejavalite.compiled.Sizes
import build.buf.validate.Rule as RuleProto

/**
 * Native checks of the standard rules of `buf/validate/validate.proto`, as protovalidate-swift's
 * `NativeBuilder` builds them: comparisons, `const`, `in` and `not_in` of numbers, bools, enums, strings
 * and bytes, lengths and sizes, prefixes and substrings, the well-known string formats, and the sizes
 * and uniqueness of repeated and map fields.
 *
 * A rule is checked natively only if its expression is exactly the one its native check was written
 * from, so a `validate.proto` whose rules differ is still checked as it says, with CEL. The native
 * rule's message is the one the folded expression gives, which depends only on the rules' values.
 */
internal object NativeRules {
    /** What a rule compiles to. */
    sealed interface Outcome {
        /** A native check. */
        class Native(
            val rule: NativeRule,
        ) : Outcome

        /** No rule: it can't fail with the rules' values. */
        object Passes : Outcome

        /** The rule's CEL expression. */
        object Cel : Outcome
    }

    /** The kinds of type-specific rules messages that have native checks. */
    private enum class Kind { NUMBER, FLOAT, BOOL, STRING, BYTES, ENUM, REPEATED, MAP }

    private class RulesKind(
        val prefix: String,
        val kind: Kind,
        val thisType: CelType? = null,
    )

    private val kinds: Map<String, RulesKind> =
        mapOf(
            "buf.validate.FloatRules" to RulesKind("float", Kind.FLOAT, SimpleType.DOUBLE),
            "buf.validate.DoubleRules" to RulesKind("double", Kind.FLOAT, SimpleType.DOUBLE),
            "buf.validate.Int32Rules" to RulesKind("int32", Kind.NUMBER, SimpleType.INT),
            "buf.validate.Int64Rules" to RulesKind("int64", Kind.NUMBER, SimpleType.INT),
            "buf.validate.SInt32Rules" to RulesKind("sint32", Kind.NUMBER, SimpleType.INT),
            "buf.validate.SInt64Rules" to RulesKind("sint64", Kind.NUMBER, SimpleType.INT),
            "buf.validate.SFixed32Rules" to RulesKind("sfixed32", Kind.NUMBER, SimpleType.INT),
            "buf.validate.SFixed64Rules" to RulesKind("sfixed64", Kind.NUMBER, SimpleType.INT),
            "buf.validate.UInt32Rules" to RulesKind("uint32", Kind.NUMBER, SimpleType.UINT),
            "buf.validate.UInt64Rules" to RulesKind("uint64", Kind.NUMBER, SimpleType.UINT),
            "buf.validate.Fixed32Rules" to RulesKind("fixed32", Kind.NUMBER, SimpleType.UINT),
            "buf.validate.Fixed64Rules" to RulesKind("fixed64", Kind.NUMBER, SimpleType.UINT),
            "buf.validate.BoolRules" to RulesKind("bool", Kind.BOOL, SimpleType.BOOL),
            "buf.validate.StringRules" to RulesKind("string", Kind.STRING, SimpleType.STRING),
            "buf.validate.BytesRules" to RulesKind("bytes", Kind.BYTES, SimpleType.BYTES),
            "buf.validate.EnumRules" to RulesKind("enum", Kind.ENUM, SimpleType.INT),
            "buf.validate.RepeatedRules" to RulesKind("repeated", Kind.REPEATED),
            "buf.validate.MapRules" to RulesKind("map", Kind.MAP),
        )

    /**
     * What the standard rule [rule], an expression of the rule field [ruleField] set in [typeRules], with
     * `this` of type [thisType], compiles to, given [checked], its compiled expression.
     */
    fun build(
        typeRules: Message,
        ruleField: FieldDescriptor,
        rule: RuleProto,
        thisType: CelType,
        checked: CheckedExpr,
        rulePath: FieldPath,
    ): Outcome {
        if (ruleField.isExtension) return Outcome.Cel
        val rulesKind = kinds[typeRules.descriptorForType.fullName] ?: return Outcome.Cel
        val accepts =
            when (rulesKind.kind) {
                Kind.REPEATED -> thisType is ListType
                Kind.MAP -> thisType is MapType
                else -> thisType == rulesKind.thisType
            }
        if (!accepts || !rule.id.startsWith(rulesKind.prefix + ".")) return Outcome.Cel
        val name = rule.id.removePrefix(rulesKind.prefix + ".")
        val builder = Builder(typeRules, rule, thisType, checked)
        val shape = builder.shape(rulesKind.kind, ruleField.name, name) ?: return Outcome.Cel
        return when (shape) {
            is Shape.Passes -> {
                Outcome.Passes
            }

            is Shape.Check -> {
                val message = shape.message ?: builder.conditionalMessage() ?: return Outcome.Cel
                Outcome.Native(
                    shape.check
                        .setId(rule.id)
                        .setMessage(message)
                        .setRulePath(rulePath)
                        .build(),
                )
            }
        }
    }

    private sealed interface Shape {
        object Passes : Shape

        /** A check, with its message, or null if it is the folded expression's. */
        class Check(
            val check: NativeRule.Builder,
            val message: String? = null,
        ) : Shape
    }

    private class Builder(
        val typeRules: Message,
        val rule: RuleProto,
        val thisType: CelType,
        val checked: CheckedExpr,
    ) {
        private val expression = rule.expression

        /** The message of the folded expression `condition ? 'message' : ''`. */
        fun conditionalMessage(): String? {
            val expr = checked.expr
            if (!expr.hasCallExpr() || expr.callExpr.function != "_?_:_" || expr.callExpr.argsCount != 3) return null
            val (_, then, otherwise) = expr.callExpr.argsList
            if (!then.hasConstExpr() || then.constExpr.constantKindCase != Constant.ConstantKindCase.STRING_VALUE) return null
            if (!otherwise.hasConstExpr() || otherwise.constExpr.stringValue != "") return null
            return then.constExpr.stringValue
        }

        fun shape(
            kind: Kind,
            field: String,
            name: String,
        ): Shape? =
            when {
                (kind == Kind.NUMBER || kind == Kind.FLOAT || kind == Kind.BOOL || kind == Kind.ENUM) && field == "const" -> {
                    const("must equal %s")
                }

                kind == Kind.STRING && field == "const" -> {
                    const("must equal `%s`")
                }

                kind == Kind.BYTES && field == "const" -> {
                    const("must be %x")
                }

                (kind == Kind.NUMBER || kind == Kind.FLOAT || kind == Kind.ENUM || kind == Kind.STRING) && field == "in" -> {
                    expect("!(this in getField(rules, 'in')) ? ${formatting("must be in list %s", "getField(rules, 'in')")}") {
                        Shape.Check(NativeRule.newBuilder().setNotIn(list("in")))
                    }
                }

                kind == Kind.BYTES && field == "in" -> {
                    expect(
                        "getField(rules, 'in').size() > 0 && !(this in getField(rules, 'in')) ? " +
                            formatting("must be in list %s", "getField(rules, 'in')"),
                    ) { Shape.Check(NativeRule.newBuilder().setNotIn(list("in"))) }
                }

                kind != Kind.BOOL && kind != Kind.REPEATED && kind != Kind.MAP && field == "not_in" -> {
                    expect("this in rules.not_in ? ${formatting("must not be in list %s", "rules.not_in")}") {
                        Shape.Check(NativeRule.newBuilder().setIsIn(list("not_in")))
                    }
                }

                kind == Kind.FLOAT && field == "finite" -> {
                    expect("rules.finite ? (this.isNan() || this.isInf() ? 'must be finite' : '') : ''") {
                        if (value("finite") == true) Shape.Check(NativeRule.newBuilder().setNotFinite(true)) else Shape.Passes
                    }
                }

                (kind == Kind.NUMBER || kind == Kind.FLOAT) && field in setOf("lt", "lte", "gt", "gte") -> {
                    range(field, name, kind == Kind.FLOAT)
                }

                kind == Kind.STRING -> {
                    string(field, name)
                }

                kind == Kind.BYTES -> {
                    bytes(field, name)
                }

                kind == Kind.REPEATED && field == "min_items" -> {
                    size(Size.Measure.MEASURE_COUNT, Size.Bound.BOUND_MIN, field, "must contain at least %d item(s)")
                }

                kind == Kind.REPEATED && field == "max_items" -> {
                    size(Size.Measure.MEASURE_COUNT, Size.Bound.BOUND_MAX, field, "must contain no more than %s item(s)")
                }

                kind == Kind.REPEATED && field == "unique" -> {
                    val element = (thisType as ListType).elemType()
                    if (element in
                        setOf(SimpleType.BOOL, SimpleType.INT, SimpleType.UINT, SimpleType.DOUBLE, SimpleType.STRING, SimpleType.BYTES)
                    ) {
                        flag("unique", "!rules.unique || this.unique()", NativeRule.newBuilder().setNotUnique(true))
                    } else {
                        null
                    }
                }

                kind == Kind.MAP && field == "min_pairs" -> {
                    size(Size.Measure.MEASURE_COUNT, Size.Bound.BOUND_MIN, field, "map must be at least %d entries")
                }

                kind == Kind.MAP && field == "max_pairs" -> {
                    size(Size.Measure.MEASURE_COUNT, Size.Bound.BOUND_MAX, field, "map must be at most %d entries")
                }

                else -> {
                    null
                }
            }

        // Numbers

        /**
         * The expressions of `lt`, `lte`, `gt` and `gte`, of which one applies to the bounds that are set,
         * each failing on a value outside them, and on NaN for floats. Folding drops those that don't apply.
         */
        private fun range(
            field: String,
            name: String,
            float: Boolean,
        ): Shape? {
            val lowers = mapOf("gt" to ("greater than" to "this <= rules.gt"), "gte" to ("greater than or equal to" to "this < rules.gte"))
            val uppers =
                mapOf(
                    "lt" to Triple("less than", "this >= rules.lt", "rules.lt <= this"),
                    "lte" to Triple("less than or equal to", "this > rules.lte", "rules.lte < this"),
                )
            val nan = if (float) "this.isNan() || " else ""
            uppers[field]?.let { (words, fails, _) ->
                if (name != field) return null
                val condition = if (float) "($nan$fails)" else fails
                return expect("!has(rules.gte) && !has(rules.gt) && $condition? ${formatting("must be $words %s", "rules.$field")}") {
                    val shape = if (field == "lt") Range.Shape.SHAPE_LT else Range.Shape.SHAPE_LTE
                    range(shape, null, value(field))
                }
            }
            val (lowerWords, lowerFails) = lowers[field] ?: return null
            if (name == field) {
                val condition = if (float) "($nan$lowerFails)" else lowerFails
                return expect("!has(rules.lt) && !has(rules.lte) && $condition? ${formatting("must be $lowerWords %s", "rules.$field")}") {
                    val shape = if (field == "gt") Range.Shape.SHAPE_GT else Range.Shape.SHAPE_GTE
                    range(shape, value(field), null)
                }
            }
            for ((upperField, upper) in uppers) {
                val (upperWords, upperFails, upperExclusive) = upper
                val shapes =
                    mapOf(
                        "gt_lt" to (Range.Shape.SHAPE_GT_LT to Range.Shape.SHAPE_GT_LT_EXCLUSIVE),
                        "gt_lte" to (Range.Shape.SHAPE_GT_LTE to Range.Shape.SHAPE_GT_LTE_EXCLUSIVE),
                        "gte_lt" to (Range.Shape.SHAPE_GTE_LT to Range.Shape.SHAPE_GTE_LT_EXCLUSIVE),
                        "gte_lte" to (Range.Shape.SHAPE_GTE_LTE to Range.Shape.SHAPE_GTE_LTE_EXCLUSIVE),
                    )
                val (inclusive, exclusive) = shapes["${field}_$upperField"] ?: continue
                val args = "rules.$field, rules.$upperField"
                when (name) {
                    "${field}_$upperField" -> {
                        return expect(
                            "has(rules.$upperField) && rules.$upperField >= rules.$field && ($nan$upperFails || $lowerFails)? " +
                                formatting("must be $lowerWords %s and $upperWords %s", args),
                        ) { range(inclusive, value(field), value(upperField)) }
                    }

                    "${field}_${upperField}_exclusive" -> {
                        val condition = if (float) "($upperExclusive && $lowerFails)" else "$upperExclusive && $lowerFails"
                        return expect(
                            "has(rules.$upperField) && rules.$upperField < rules.$field && ($nan$condition)? " +
                                formatting("must be $lowerWords %s or $upperWords %s", args),
                        ) { range(exclusive, value(field), value(upperField)) }
                    }
                }
            }
            return null
        }

        private fun range(
            shape: Range.Shape,
            lower: Any?,
            upper: Any?,
        ): Shape {
            val range = Range.newBuilder().setShape(shape)
            lower?.let { range.lower = scalar(it) }
            upper?.let { range.upper = scalar(it) }
            return Shape.Check(NativeRule.newBuilder().setRange(range))
        }

        // Strings and bytes

        private fun string(
            field: String,
            name: String,
        ): Shape? =
            when (field) {
                "len" -> {
                    size(
                        Size.Measure.MEASURE_CODE_POINTS,
                        Size.Bound.BOUND_EXACT,
                        field,
                        "must be %s characters",
                        "uint(this.size()) != rules.len",
                    )
                }

                "min_len" -> {
                    size(
                        Size.Measure.MEASURE_CODE_POINTS,
                        Size.Bound.BOUND_MIN,
                        field,
                        "must be at least %s characters",
                        "uint(this.size()) < rules.min_len",
                    )
                }

                "max_len" -> {
                    size(
                        Size.Measure.MEASURE_CODE_POINTS,
                        Size.Bound.BOUND_MAX,
                        field,
                        "must be at most %s characters",
                        "uint(this.size()) > rules.max_len",
                    )
                }

                "len_bytes" -> {
                    size(
                        Size.Measure.MEASURE_UTF8_BYTES,
                        Size.Bound.BOUND_EXACT,
                        field,
                        "must be %s bytes",
                        "uint(bytes(this).size()) != rules.len_bytes",
                    )
                }

                "min_bytes" -> {
                    size(
                        Size.Measure.MEASURE_UTF8_BYTES,
                        Size.Bound.BOUND_MIN,
                        field,
                        "must be at least %s bytes",
                        "uint(bytes(this).size()) < rules.min_bytes",
                    )
                }

                "max_bytes" -> {
                    size(
                        Size.Measure.MEASURE_UTF8_BYTES,
                        Size.Bound.BOUND_MAX,
                        field,
                        "must be at most %s bytes",
                        "uint(bytes(this).size()) > rules.max_bytes",
                    )
                }

                "prefix" -> {
                    part(field, "!this.startsWith(rules.prefix)", "does not have prefix `%s`", Part.Kind.KIND_LACKS_PREFIX)
                }

                "suffix" -> {
                    part(field, "!this.endsWith(rules.suffix)", "does not have suffix `%s`", Part.Kind.KIND_LACKS_SUFFIX)
                }

                "contains" -> {
                    part(field, "!this.contains(rules.contains)", "does not contain substring `%s`", Part.Kind.KIND_LACKS_PART)
                }

                "not_contains" -> {
                    part(field, "this.contains(rules.not_contains)", "contains substring `%s`", Part.Kind.KIND_HAS_PART)
                }

                "uri_ref" -> {
                    if (name == field) {
                        flag(field, "!rules.uri_ref || this.isUriRef()", format(Format.Kind.KIND_URI_REF, emptyPasses = false))
                    } else {
                        null
                    }
                }

                else -> {
                    val known = FORMATS[field]
                    when {
                        known == null -> {
                            null
                        }

                        name == field -> {
                            flag(
                                field,
                                "!rules.$field || this == '' || ${known.call}",
                                known.format
                                    .toBuilder()
                                    .setEmptyPasses(
                                        true,
                                    ).let {
                                        NativeRule.newBuilder().setFormat(it)
                                    },
                            )
                        }

                        name == "${field}_empty" -> {
                            flag(field, "!rules.$field || this != ''", NativeRule.newBuilder().setEmpty(true))
                        }

                        else -> {
                            null
                        }
                    }
                }
            }

        private fun bytes(
            field: String,
            name: String,
        ): Shape? =
            when (field) {
                "len" -> {
                    size(Size.Measure.MEASURE_COUNT, Size.Bound.BOUND_EXACT, field, "must be %s bytes")
                }

                "min_len" -> {
                    size(Size.Measure.MEASURE_COUNT, Size.Bound.BOUND_MIN, field, "must be at least %s bytes")
                }

                "max_len" -> {
                    size(Size.Measure.MEASURE_COUNT, Size.Bound.BOUND_MAX, field, "must be at most %s bytes")
                }

                "prefix" -> {
                    part(field, "!this.startsWith(rules.prefix)", "does not have prefix %x", Part.Kind.KIND_LACKS_PREFIX)
                }

                "suffix" -> {
                    part(field, "!this.endsWith(rules.suffix)", "does not have suffix %x", Part.Kind.KIND_LACKS_SUFFIX)
                }

                "contains" -> {
                    part(field, "!this.contains(rules.contains)", "does not contain %x", Part.Kind.KIND_LACKS_PART)
                }

                "ip", "ipv4", "ipv6", "uuid" -> {
                    val sizes =
                        mapOf(
                            "ip" to listOf(4, 16),
                            "ipv4" to listOf(4),
                            "ipv6" to listOf(16),
                            "uuid" to listOf(16),
                        ).getValue(field)
                    when (name) {
                        field -> {
                            val allowed = sizes.joinToString("") { " || this.size() == $it" }
                            flag(
                                field,
                                "!rules.$field || this.size() == 0$allowed",
                                NativeRule.newBuilder().setBytesSize(Sizes.newBuilder().addAllSizes(sizes)),
                            )
                        }

                        "${field}_empty" -> {
                            flag(field, "!rules.$field || this.size() != 0", NativeRule.newBuilder().setEmpty(true))
                        }

                        else -> {
                            null
                        }
                    }
                }

                else -> {
                    null
                }
            }

        // Shapes of rules

        /** `const`: `this != getField(rules, 'const') ? '<template>'.format(...) : ''`. */
        private fun const(template: String): Shape? =
            expect("this != getField(rules, 'const') ? ${formatting(template, "getField(rules, 'const')")}") {
                Shape.Check(NativeRule.newBuilder().setNotEqual(scalar(value("const"))))
            }

        /** A size rule: `uint(this.size()) <op> rules.<field> ? '<template>'.format(...) : ''`, or [condition] before the `?`. */
        private fun size(
            measure: Size.Measure,
            bound: Size.Bound,
            field: String,
            template: String,
            condition: String? = null,
        ): Shape? {
            val op =
                when (bound) {
                    Size.Bound.BOUND_EXACT -> "!="
                    Size.Bound.BOUND_MIN -> "<"
                    else -> ">"
                }
            return expect("${condition ?: "uint(this.size()) $op rules.$field"} ? ${formatting(template, "rules.$field")}") {
                val limit = (scalar(value(field)).takeIf { it.hasUint() } ?: return null).uint
                if (bound == Size.Bound.BOUND_MIN && limit == 0L) {
                    Shape.Passes
                } else {
                    Shape.Check(
                        NativeRule.newBuilder().setSize(
                            Size
                                .newBuilder()
                                .setMeasure(measure)
                                .setBound(bound)
                                .setLimit(limit),
                        ),
                    )
                }
            }
        }

        /** A prefix or substring rule: `<condition> ? '<template>'.format([rules.<field>]) : ''`. */
        private fun part(
            field: String,
            condition: String,
            template: String,
            kind: Part.Kind,
        ): Shape? =
            expect("$condition ? ${formatting(template, "rules.$field")}") {
                Shape.Check(NativeRule.newBuilder().setPart(Part.newBuilder().setKind(kind).setValue(scalar(value(field)))))
            }

        /** A rule set by a bool, such as `string.email`, whose violation has the rule's own message. */
        private fun flag(
            field: String,
            expected: String,
            check: NativeRule.Builder,
        ): Shape? =
            expect(expected) {
                if (value(field) != true) {
                    Shape.Passes
                } else {
                    Shape.Check(check, rule.message.ifEmpty { "${quote(expression)} returned false" })
                }
            }

        private fun format(
            kind: Format.Kind,
            emptyPasses: Boolean,
        ): NativeRule.Builder = NativeRule.newBuilder().setFormat(Format.newBuilder().setKind(kind).setEmptyPasses(emptyPasses))

        private inline fun expect(
            expected: String,
            then: () -> Shape?,
        ): Shape? = if (expression == expected) then() else null

        /** The tail of an expression that gives [template] formatted with [args] when it fails. */
        private fun formatting(
            template: String,
            args: String,
        ) = "'$template'.format([$args]) : ''"

        // Rules' values

        private fun value(name: String): Any? {
            val field = typeRules.descriptorForType.findFieldByName(name) ?: return null
            return scalarOf(field, typeRules.getField(field))
        }

        private fun list(name: String): Scalars {
            val field = typeRules.descriptorForType.findFieldByName(name)
            return Scalars.newBuilder().addAllValues((typeRules.getField(field) as List<*>).map { scalar(scalarOf(field, it!!)) }).build()
        }

        /** A rule's value as CEL has it. */
        private fun scalarOf(
            field: FieldDescriptor,
            value: Any,
        ): Any? =
            when (field.type!!) {
                FieldDescriptor.Type.UINT32, FieldDescriptor.Type.FIXED32 -> Unsigned(Integer.toUnsignedLong(value as Int))

                FieldDescriptor.Type.UINT64, FieldDescriptor.Type.FIXED64 -> Unsigned(value as Long)

                FieldDescriptor.Type.INT32, FieldDescriptor.Type.SINT32, FieldDescriptor.Type.SFIXED32 -> (value as Int).toLong()

                FieldDescriptor.Type.FLOAT -> (value as Float).toDouble()

                FieldDescriptor.Type.ENUM -> (value as EnumValueDescriptor).number.toLong()

                FieldDescriptor.Type.INT64, FieldDescriptor.Type.SINT64, FieldDescriptor.Type.SFIXED64,
                FieldDescriptor.Type.DOUBLE, FieldDescriptor.Type.BOOL, FieldDescriptor.Type.STRING, FieldDescriptor.Type.BYTES,
                -> value

                else -> null
            }

        private fun scalar(value: Any?): Scalar =
            when (value) {
                is Long -> Scalar.newBuilder().setInt(value).build()
                is Unsigned -> Scalar.newBuilder().setUint(value.bits).build()
                is Double -> Scalar.newBuilder().setDouble(value).build()
                is Boolean -> Scalar.newBuilder().setBool(value).build()
                is String -> Scalar.newBuilder().setString(value).build()
                is ByteString -> Scalar.newBuilder().setBytes(value).build()
                else -> throw IllegalStateException("not a scalar: $value")
            }

        /** An unsigned value, its 64 bits. */
        private data class Unsigned(
            val bits: Long,
        )
    }

    private class KnownFormat(
        val call: String,
        val format: Format,
    )

    private fun knownFormat(
        call: String,
        kind: Format.Kind,
        version: Long = 0,
        strict: Boolean = false,
    ) = KnownFormat(
        call,
        Format
            .newBuilder()
            .setKind(kind)
            .setVersion(version)
            .setStrict(strict)
            .build(),
    )

    /** The well-known string formats whose rules fail on an invalid string and, by another rule, an empty one. */
    private val FORMATS: Map<String, KnownFormat> =
        mapOf(
            "email" to knownFormat("this.isEmail()", Format.Kind.KIND_EMAIL),
            "hostname" to knownFormat("this.isHostname()", Format.Kind.KIND_HOSTNAME),
            "ip" to knownFormat("this.isIp()", Format.Kind.KIND_IP),
            "ipv4" to knownFormat("this.isIp(4)", Format.Kind.KIND_IP, version = 4),
            "ipv6" to knownFormat("this.isIp(6)", Format.Kind.KIND_IP, version = 6),
            "uri" to knownFormat("this.isUri()", Format.Kind.KIND_URI),
            "address" to knownFormat("this.isHostname() || this.isIp()", Format.Kind.KIND_ADDRESS),
            "uuid" to
                knownFormat(
                    "this.matches('^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$')",
                    Format.Kind.KIND_UUID,
                ),
            "tuuid" to knownFormat("this.matches('^[0-9a-fA-F]{32}$')", Format.Kind.KIND_TUUID),
            "ulid" to knownFormat("this.matches('^[0-7][0-9A-HJKMNP-TV-Za-hjkmnp-tv-z]{25}$')", Format.Kind.KIND_ULID),
            "ip_with_prefixlen" to knownFormat("this.isIpPrefix()", Format.Kind.KIND_IP_PREFIX),
            "ipv4_with_prefixlen" to knownFormat("this.isIpPrefix(4)", Format.Kind.KIND_IP_PREFIX, version = 4),
            "ipv6_with_prefixlen" to knownFormat("this.isIpPrefix(6)", Format.Kind.KIND_IP_PREFIX, version = 6),
            "ip_prefix" to knownFormat("this.isIpPrefix(true)", Format.Kind.KIND_IP_PREFIX, strict = true),
            "ipv4_prefix" to knownFormat("this.isIpPrefix(4, true)", Format.Kind.KIND_IP_PREFIX, version = 4, strict = true),
            "ipv6_prefix" to knownFormat("this.isIpPrefix(6, true)", Format.Kind.KIND_IP_PREFIX, version = 6, strict = true),
            "host_and_port" to knownFormat("this.isHostAndPort(true)", Format.Kind.KIND_HOST_AND_PORT),
        )

    /** [s] quoted as Go's `%q` quotes printable text, as the runtime quotes a failing expression. */
    fun quote(s: String): String =
        buildString {
            append('"')
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\t' -> append("\\t")
                    '\r' -> append("\\r")
                    else -> append(c)
                }
            }
            append('"')
        }
}
