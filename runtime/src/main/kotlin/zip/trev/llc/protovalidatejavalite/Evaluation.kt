package zip.trev.llc.protovalidatejavalite

import build.buf.validate.FieldPath
import build.buf.validate.FieldPathElement
import build.buf.validate.FieldRules
import build.buf.validate.Ignore
import build.buf.validate.Violation
import com.google.common.primitives.UnsignedLong
import com.google.protobuf.ByteString
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto.Type
import com.google.protobuf.InvalidProtocolBufferException
import dev.cel.runtime.Program
import zip.trev.llc.protovalidatejavalite.compiled.Cardinality
import zip.trev.llc.protovalidatejavalite.compiled.Field
import zip.trev.llc.protovalidatejavalite.compiled.Oneof
import zip.trev.llc.protovalidatejavalite.compiled.OneofField
import zip.trev.llc.protovalidatejavalite.compiled.Rule
import zip.trev.llc.protovalidatejavalite.compiled.Value
import java.time.Instant
import java.util.IdentityHashMap

/** A rule that a message breaks, before it is made a [Violation]: its field path grows as it leaves nested values. */
internal class Found(
    var field: List<FieldPathElement>,
    val rule: FieldPath?,
    val id: String,
    val message: String,
    var forKey: Boolean = false,
) {
    fun toViolation(): Violation {
        val violation = Violation.newBuilder().setRuleId(id).setMessage(message)
        if (field.isNotEmpty()) violation.setField(FieldPath.newBuilder().addAllElements(field))
        if (rule != null && rule.elementsCount > 0) violation.setRule(rule)
        if (forKey) violation.setForKey(true)
        return violation.build()
    }
}

/**
 * One validation: follows a compiled type over an encoded message, and collects the rules the message
 * breaks, as protovalidate-go's and protovalidate-swift's evaluators do. Its rules' expressions are
 * evaluated by CEL's lite runtime, with `this` the value they check, and `now` the time of the validation.
 */
internal class Evaluation(
    private val universe: Universe,
    private val failFast: Boolean,
    private val indexes: Indexes,
) {
    private var now: Instant? = null

    /** The violations of a message of type [typeIndex], encoded as [bytes], in the order its rules were checked. */
    fun validate(
        typeIndex: Int,
        bytes: ByteString,
    ): List<Violation> {
        val found = ArrayList<Found>()
        message(typeIndex, bytes, found, 0)
        return (if (failFast) found.take(1) else found).map(Found::toViolation)
    }

    private fun stop(found: List<Found>) = failFast && found.isNotEmpty()

    // MARK: Messages

    private fun message(
        typeIndex: Int,
        bytes: ByteString,
        out: MutableList<Found>,
        depth: Int,
    ) {
        if (depth > MAX_DEPTH) throw RuntimeError("message nesting is too deep")
        val type = universe.types[typeIndex]
        if (type.compilationError.isNotEmpty()) throw CompilationError(type.compilationError)
        val programs = universe.programsOf(typeIndex)
        val index = indexes.of(bytes)
        if (type.rulesCount > 0) {
            val self = EncodedMessage(bytes)
            for (rule in type.rulesList) {
                if (stop(out)) return
                evaluate(programs, rule, self, null, out)
            }
        }
        for (oneof in type.oneofsList) {
            if (stop(out)) return
            evaluateOneof(oneof, index, out)
        }
        for (field in type.fieldsList) {
            if (stop(out)) return
            evaluateField(programs, field, index, out, depth)
        }
    }

    private fun evaluateOneof(
        oneof: Oneof,
        index: WireIndex,
        out: MutableList<Found>,
    ) {
        when (oneof.kindCase) {
            Oneof.KindCase.MESSAGE -> {
                val rule = oneof.message
                val names = rule.fieldsList.joinToString(", ") { it.name }
                val set = rule.fieldsList.count { isSet(index, it) }
                if (set > 1) {
                    out += Found(emptyList(), null, "message.oneof", "only one of $names can be set")
                } else if (rule.required && set != 1) {
                    out += Found(emptyList(), null, "message.oneof", "one of $names must be set")
                }
            }

            Oneof.KindCase.PROTOBUF -> {
                val protobuf = oneof.protobuf
                if (protobuf.fieldsList.none { index.count(it) > 0 }) {
                    out +=
                        Found(
                            listOf(FieldPathElement.newBuilder().setFieldName(protobuf.name).build()),
                            null,
                            "required",
                            "exactly one field is required in oneof",
                        )
                }
            }

            else -> {}
        }
    }

    /** Whether a field of a `(buf.validate.message).oneof` rule is set, as protobuf's `hasField` says. */
    private fun isSet(
        index: WireIndex,
        field: OneofField,
    ): Boolean {
        if (field.repeated || field.hasPresence) return index.count(field.number) > 0
        val i = index.find(field.number, wireTypeOf(field.type))
        return i >= 0 && !isZero(decode(field.type, index, i), 0)
    }

    // MARK: Fields

    private fun evaluateField(
        programs: Plan,
        field: Field,
        index: WireIndex,
        out: MutableList<Found>,
        depth: Int,
    ) {
        if (field.ignore == Ignore.IGNORE_ALWAYS) return
        val element = field.element
        val number = element.fieldNumber
        when (field.cardinality) {
            Cardinality.CARDINALITY_MAP -> {
                val entries = readMap(index, number, field)
                if (!present(field, element, entries.isNotEmpty(), out)) return
                evaluateValue(programs, field.value, entries, element, out, depth)
                val keys = entries.keys.sortedWith(KEY_ORDER)
                for (key in keys) {
                    if (stop(out)) return
                    val keyed = ArrayList<Found>()
                    val valued = ArrayList<Found>()
                    evaluateValue(programs, field.keys, key, null, keyed, depth)
                    evaluateValue(programs, field.values, entries.getValue(key), null, valued, depth)
                    if (keyed.isEmpty() && valued.isEmpty()) continue
                    keyed.forEach { it.forKey = true }
                    nest(keyed + valued, keySubscript(element, key, field), out)
                }
            }

            Cardinality.CARDINALITY_REPEATED -> {
                val items = readRepeated(index, number, field)
                if (!present(field, element, items.isNotEmpty(), out)) return
                evaluateValue(programs, field.value, items, element, out, depth)
                for ((i, item) in items.withIndex()) {
                    if (stop(out)) return
                    val found = ArrayList<Found>()
                    evaluateValue(programs, field.items, item, null, found, depth)
                    nest(found, element.toBuilder().setIndex(i.toLong()).build(), out)
                }
            }

            else -> {
                val read = readSingular(index, number, field)
                if (!present(field, element, read.has, out)) return
                evaluateValue(programs, field.value, read.value, element, out, depth)
            }
        }
    }

    /**
     * Whether a field's value is to be checked: a field that is required and unset breaks that rule, and one that
     * tracks presence or is ignored when zero isn't checked while it is unset.
     */
    private fun present(
        field: Field,
        element: FieldPathElement,
        has: Boolean,
        out: MutableList<Found>,
    ): Boolean {
        if (field.required && !has) {
            out += Found(listOf(element), REQUIRED_PATH, "required", "value is required")
            return false
        }
        return has || !(field.hasPresence || field.ignore == Ignore.IGNORE_IF_ZERO_VALUE)
    }

    // MARK: Values

    /**
     * Checks [subject], the value of a field or an item, key or value of one, against [value]'s rules, adding
     * violations whose field path is [element], if it isn't null.
     */
    private fun evaluateValue(
        programs: Plan,
        value: Value,
        subject: Any,
        element: FieldPathElement?,
        out: MutableList<Found>,
        depth: Int,
    ) {
        if (value.ignoreIfZero && isZero(subject, value.enumZero)) return
        val path = if (element == null) emptyList() else listOf(element)
        for (native in value.nativeList) {
            if (stop(out)) return
            val check = programs.natives[native] ?: throw CompilationError("the rule ${native.id} was not compiled")
            val failed =
                try {
                    check.fails(subject)
                } catch (e: RuntimeException) {
                    throw RuntimeError("error evaluating ${native.id}: ${e.message}", e)
                }
            if (failed) out += Found(path, native.rulePath, native.id, native.message)
        }
        if (value.rulesCount > 0) {
            if (value.typeName in UNSUPPORTED_TYPES) {
                throw RuntimeError("rules on ${value.typeName} are not supported yet")
            }
            for (rule in value.rulesList) {
                if (stop(out)) return
                evaluate(programs, rule, subject, element, out)
            }
        }
        if (value.hasMessageType() && subject is EncodedMessage) {
            val found = ArrayList<Found>()
            message(value.messageType, subject.toByteString(), found, depth + 1)
            nest(found, element, out)
        }
        if (value.hasDefinedOnly() && subject is Long) {
            val defined = value.definedOnly
            if (subject < Int.MIN_VALUE || subject > Int.MAX_VALUE || !defined.valuesList.contains(subject.toInt())) {
                out += Found(path, defined.rulePath, "enum.defined_only", "value must be one of the defined enum values")
            }
        }
        if (value.hasAny() && subject is EncodedMessage) {
            val any = value.any
            val url = typeUrl(subject.toByteString())
            if (any.inCount > 0 && url !in any.inList) {
                out += Found(path, any.inRulePath, "any.in", "type URL must be in the allow list")
            }
            if (url in any.notInList) {
                out += Found(path, any.notInRulePath, "any.not_in", "type URL must not be in the block list")
            }
        }
    }

    /** The type URL of an encoded `google.protobuf.Any`. */
    private fun typeUrl(any: ByteString): String {
        val index = WireIndex(any)
        val i = index.find(1, WIRE_LEN)
        return if (i < 0) "" else index.slice(i).toStringUtf8()
    }

    // MARK: Programs

    /** Adds the violation of a rule's program, if there is one: it fails with `false`, or a non-empty string as its message. */
    private fun evaluate(
        programs: Plan,
        rule: Rule,
        subject: Any,
        element: FieldPathElement?,
        out: MutableList<Found>,
    ) {
        val program = programs.programs[rule] ?: throw CompilationError("the rule ${rule.id} was not compiled")
        val now = now ?: Instant.now().also { now = it }
        val result =
            try {
                program.eval(mapOf("this" to subject, "now" to now))
            } catch (e: Exception) {
                throw RuntimeError("error evaluating ${rule.id}: ${e.message}", e)
            }
        val path = if (element == null) emptyList() else listOf(element)
        when {
            result == true -> {}

            result is String -> {
                if (result.isNotEmpty()) out += Found(path, rule.rulePath, rule.id, result)
            }

            result == false -> {
                val message = rule.message.ifEmpty { "${quote(rule.expression)} returned false" }
                out += Found(path, rule.rulePath, rule.id, message)
            }

            else -> {
                throw RuntimeError("error evaluating ${rule.id}: resolved to an unexpected type ${result?.javaClass?.simpleName}")
            }
        }
    }

    // MARK: Reading fields

    private class Read(
        val has: Boolean,
        val value: Any,
    )

    private fun readSingular(
        index: WireIndex,
        number: Int,
        field: Field,
    ): Read {
        val value = field.value
        if (field.type == Type.TYPE_MESSAGE || field.type == Type.TYPE_GROUP) {
            val bytes = index.merged(number, wireTypeOf(field.type))
            return Read(bytes != null, messageValue(bytes ?: ByteString.EMPTY, value.typeName))
        }
        val i = index.find(number, wireTypeOf(field.type))
        if (i < 0) return Read(false, zeroOf(field.type, value.enumZero, ""))
        val decoded = decode(field.type, index, i)
        // A field that doesn't track presence is set when it isn't zero.
        return Read(field.hasPresence || !isZero(decoded, 0), decoded)
    }

    private fun readRepeated(
        index: WireIndex,
        number: Int,
        field: Field,
    ): List<Any> {
        val type = field.type
        val items = ArrayList<Any>()
        try {
            index.forEach(number) { i ->
                val wireType = index.wireType(i)
                when {
                    wireType == WIRE_LEN && type == Type.TYPE_MESSAGE -> {
                        items += messageValue(index.slice(i), field.items.typeName)
                    }

                    wireType == WIRE_START_GROUP && type == Type.TYPE_GROUP -> {
                        items += messageValue(index.slice(i), field.items.typeName)
                    }

                    wireType == WIRE_LEN && !isPackable(type) -> {
                        items += decode(type, index, i)
                    }

                    wireType == WIRE_LEN -> {
                        val packed = index.slice(i).newCodedInput()
                        val expected = wireTypeOf(type)
                        while (!packed.isAtEnd) {
                            val raw =
                                when (expected) {
                                    WIRE_FIXED64 -> packed.readFixed64()
                                    WIRE_FIXED32 -> packed.readFixed32().toLong() and 0xffffffffL
                                    else -> packed.readInt64()
                                }
                            items += scalar(type, raw)
                        }
                    }

                    wireType == wireTypeOf(type) && isPackable(type) -> {
                        items += scalar(type, index.raw(i))
                    }
                }
            }
        } catch (e: InvalidProtocolBufferException) {
            throw RuntimeError("malformed packed field ${field.element.fieldName}: ${e.message}", e)
        }
        return items
    }

    private fun readMap(
        index: WireIndex,
        number: Int,
        field: Field,
    ): Map<Any, Any> {
        val map = LinkedHashMap<Any, Any>()
        index.forEach(number) { i ->
            if (index.wireType(i) != WIRE_LEN) return@forEach
            val entry = WireIndex(index.slice(i))
            val key = readEntry(entry, 1, field.keyType, field.keys.enumZero, "")
            val value = readEntry(entry, 2, field.valueType, field.values.enumZero, field.values.typeName)
            map[key] = value
        }
        return map
    }

    /** The key or value of a map entry, which is its type's zero value when the entry leaves it out. */
    private fun readEntry(
        entry: WireIndex,
        number: Int,
        type: Type,
        enumZero: Int,
        typeName: String,
    ): Any {
        if (type == Type.TYPE_MESSAGE) return messageValue(entry.merged(number) ?: ByteString.EMPTY, typeName)
        val i = entry.find(number, wireTypeOf(type))
        return if (i < 0) zeroOf(type, enumZero, typeName) else decode(type, entry, i)
    }

    // MARK: Paths

    private fun nest(
        found: List<Found>,
        element: FieldPathElement?,
        out: MutableList<Found>,
    ) {
        for (violation in found) {
            if (element != null) violation.field = listOf(element) + violation.field
            out += violation
        }
    }

    private fun keySubscript(
        element: FieldPathElement,
        key: Any,
        field: Field,
    ): FieldPathElement {
        val builder = element.toBuilder().setKeyType(field.keyType).setValueType(field.valueType)
        when (key) {
            is Boolean -> builder.boolKey = key
            is Long -> builder.intKey = key
            is UnsignedLong -> builder.uintKey = key.toLong()
            is String -> builder.stringKey = key
        }
        return builder.build()
    }

    private companion object {
        /** The path of `(buf.validate.field).required`. */
        val REQUIRED_PATH: FieldPath =
            FieldPath
                .newBuilder()
                .addElements(
                    FieldPathElement
                        .newBuilder()
                        .setFieldNumber(FieldRules.REQUIRED_FIELD_NUMBER)
                        .setFieldName("required")
                        .setFieldType(Type.TYPE_BOOL),
                ).build()

        /** The order of a map's keys, which are all of one type: the order of the first violation a validation finds. */
        val KEY_ORDER =
            Comparator<Any> { a, b ->
                when (a) {
                    is Boolean -> a.compareTo(b as Boolean)
                    is Long -> a.compareTo(b as Long)
                    is UnsignedLong -> a.compareTo(b as UnsignedLong)
                    is String -> compareCodePoints(a, b as String)
                    else -> 0
                }
            }

        /** UTF-8 order, which is the order of code points. */
        fun compareCodePoints(
            a: String,
            b: String,
        ): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val x = a.codePointAt(i)
                val y = b.codePointAt(j)
                if (x != y) return x.compareTo(y)
                i += Character.charCount(x)
                j += Character.charCount(y)
            }
            return (a.length - i).compareTo(b.length - j)
        }

        /** [s] quoted as Go's `%q` quotes printable text. */
        fun quote(s: String): String {
            val out = StringBuilder("\"")
            for (c in s) {
                when (c) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n")
                    '\t' -> out.append("\\t")
                    '\r' -> out.append("\\r")
                    else -> out.append(c)
                }
            }
            return out.append('"').toString()
        }
    }
}
