package zip.trev.llc.protovalidatejavalite.compiler

import build.buf.validate.EnumRules
import build.buf.validate.FieldPath
import build.buf.validate.FieldPathElement
import build.buf.validate.FieldRules
import build.buf.validate.Ignore
import build.buf.validate.MapRules
import build.buf.validate.MessageRules
import build.buf.validate.OneofRules
import build.buf.validate.PredefinedRules
import build.buf.validate.RepeatedRules
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import dev.cel.common.types.CelType
import dev.cel.common.types.ListType
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType
import dev.cel.common.types.StructTypeReference
import zip.trev.llc.protovalidatejavalite.compiled.AnyRules
import zip.trev.llc.protovalidatejavalite.compiled.Cardinality
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiled.DefinedOnly
import zip.trev.llc.protovalidatejavalite.compiled.Field
import zip.trev.llc.protovalidatejavalite.compiled.MessageOneof
import zip.trev.llc.protovalidatejavalite.compiled.MessageType
import zip.trev.llc.protovalidatejavalite.compiled.Oneof
import zip.trev.llc.protovalidatejavalite.compiled.OneofField
import zip.trev.llc.protovalidatejavalite.compiled.ProtobufOneof
import zip.trev.llc.protovalidatejavalite.compiled.Rule
import zip.trev.llc.protovalidatejavalite.compiled.Utf8Field
import zip.trev.llc.protovalidatejavalite.compiled.Value
import java.util.function.Consumer
import build.buf.validate.AnyRules as AnyRulesProto
import build.buf.validate.Rule as RuleProto

/**
 * Compiles the `buf.validate` rules of the message types in a [FileDescriptorSet] into the
 * [CompiledRules] that protovalidate-javalite's runtime checks messages with, as protovalidate-go's
 * builder compiles them.
 *
 * Rules that can't be compiled don't fail compilation. Their type's [MessageType.getCompilationError]
 * says why, and so does that of every type that contains it, and the runtime reports a
 * CompilationError when it validates a message of such a type.
 */
public class RuleCompiler
    @JvmOverloads
    constructor(
        fileDescriptorSet: FileDescriptorSet,
        /**
         * Whether the standard rules are checked natively by the runtime, where they can be, instead of with
         * CEL. It is on by default, and off to check them all with CEL.
         */
        private val native: Boolean = true,
    ) {
        private val pool = DescriptorPool(fileDescriptorSet)
        private val expressions = ExpressionCompiler(pool)
        private val types = HashMap<String, TypeInfo>()

        /** The message types that the set holds, by full name. */
        public val messageTypes: Set<String> get() = pool.messages.keys

        /**
         * Compiles the rules of the message types named [typeNames], and of the types they contain. The
         * named types come first in the result, in the order given.
         *
         * [warn] is called with each rule among them that compiles, but that is likely to fail when a message
         * is validated: those that select a field from a `google.protobuf.Any`, which the runtime can only do
         * when it packs a `google.protobuf.Struct`.
         */
        @JvmOverloads
        public fun compile(
            typeNames: Iterable<String>,
            warn: Consumer<CompilationWarning> = Consumer {},
        ): CompiledRules {
            val roots =
                typeNames.distinct().map { name ->
                    requireNotNull(pool.messages[name]) { "the descriptor set has no message type $name" }
                }
            roots.forEach(::build)
            return emit(roots, warn)
        }

        // Building: the rules of each type, with the types they embed as descriptors.

        /** A type's compiled rules, with the types its values embed still descriptors. */
        private class TypeInfo(
            val descriptor: Descriptor,
        ) {
            var error: String? = null
            val rules = mutableListOf<Rule>()
            val oneofs = mutableListOf<Oneof>()
            val fields = mutableListOf<FieldInfo>()

            /** What is wrong with [rules], if anything, but doesn't fail compilation. */
            val warnings = mutableListOf<String>()
        }

        private class FieldInfo(
            val field: Field.Builder,
            val value: ValueInfo,
            val items: ValueInfo?,
            val keys: ValueInfo?,
            val values: ValueInfo?,
        ) {
            fun values() = listOfNotNull(value, items, keys, values)
        }

        private class ValueInfo(
            val value: Value.Builder,
            var embedded: Descriptor? = null,
        ) {
            /** What is wrong with the value's rules, if anything, but doesn't fail compilation. */
            val warnings = mutableListOf<String>()

            /** Whether the value has rules of its own, not counting those of the message it embeds. */
            val hasOwnRules get() = value.rulesCount > 0 || value.nativeCount > 0 || value.hasDefinedOnly() || value.hasAny()
        }

        private fun build(descriptor: Descriptor): TypeInfo {
            types[descriptor.fullName]?.let { return it }
            val info = TypeInfo(descriptor)
            types[descriptor.fullName] = info
            try {
                buildMessage(info)
            } catch (e: CompileException) {
                info.error = e.message
                info.rules.clear()
                info.oneofs.clear()
                info.fields.clear()
                info.warnings.clear()
            }
            return info
        }

        private fun buildMessage(info: TypeInfo) {
            val descriptor = info.descriptor
            val messageRulesMessage = pool.messageRules(descriptor)
            val messageRules = messageRulesMessage?.let { MessageRules.parseFrom(it.toByteString()) } ?: MessageRules.getDefaultInstance()
            val thisType = StructTypeReference.create(descriptor.fullName)
            for (rule in celRules(messageRules.celExpressionList, messageRules.celList)) {
                compileRule(rule, thisType, FieldPath.getDefaultInstance(), info.warnings)?.let { info.rules += it }
            }

            val inMessageOneof = HashSet<String>()
            for (oneof in messageRules.oneofList) {
                if (oneof.fieldsCount == 0) {
                    throw CompileException("at least one field must be specified in oneof rule for the message ${descriptor.fullName}")
                }
                val fields = LinkedHashSet<FieldDescriptor>()
                for (name in oneof.fieldsList) {
                    val field =
                        descriptor.findFieldByName(name) ?: throw CompileException("field $name not found in ${descriptor.fullName}")
                    if (!fields.add(field)) throw CompileException("duplicate $name in oneof rule for the message ${descriptor.fullName}")
                }
                inMessageOneof += oneof.fieldsList
                info.oneofs +=
                    Oneof
                        .newBuilder()
                        .setMessage(
                            MessageOneof
                                .newBuilder()
                                .addAllFields(
                                    fields.map {
                                        OneofField
                                            .newBuilder()
                                            .setNumber(it.number)
                                            .setName(it.name)
                                            .setType(it.type.toProto())
                                            .setRepeated(it.isRepeated)
                                            .setHasPresence(hasPresence(it))
                                            .build()
                                    },
                                ).setRequired(oneof.required),
                        ).build()
            }
            for (oneof in descriptor.oneofs) {
                val rules = pool.oneofRules(oneof)?.let { OneofRules.parseFrom(it.toByteString()) } ?: continue
                if (!rules.required) continue
                info.oneofs +=
                    Oneof
                        .newBuilder()
                        .setProtobuf(ProtobufOneof.newBuilder().setName(oneof.name).addAllFields(oneof.fields.map { it.number }))
                        .build()
            }

            for (field in descriptor.fields) {
                info.fields += buildField(field, field.name in inMessageOneof)
            }
        }

        private fun buildField(
            field: FieldDescriptor,
            inMessageOneof: Boolean,
        ): FieldInfo {
            val rulesMessage = pool.fieldRules(field)
            val rules = rulesMessage?.let { FieldRules.parseFrom(it.toByteString()) } ?: FieldRules.getDefaultInstance()
            // A field in a message oneof rule is ignored when it's unset, unless its rules say otherwise.
            val ignore = if (!rules.hasIgnore() && inMessageOneof) Ignore.IGNORE_IF_ZERO_VALUE else rules.ignore
            val builder =
                Field
                    .newBuilder()
                    .setElement(element(field))
                    .setType(field.type.toProto())
                    .setCardinality(
                        when {
                            field.isMapField -> Cardinality.CARDINALITY_MAP
                            field.isRepeated -> Cardinality.CARDINALITY_REPEATED
                            else -> Cardinality.CARDINALITY_SINGULAR
                        },
                    ).setHasPresence(hasPresence(field))
                    .setRequired(rules.required)
                    .setIgnore(ignore)
            val value = buildValue(field, rulesMessage, ignore, forItems = false, prefix = emptyList())
            var items: ValueInfo? = null
            var keys: ValueInfo? = null
            var values: ValueInfo? = null
            if (ignore != Ignore.IGNORE_ALWAYS) {
                val typeRules = setTypeRules(rulesMessage)
                if (field.isMapField) {
                    val entry = field.messageType
                    builder.setKeyType(entry.findFieldByNumber(1).type.toProto())
                    builder.setValueType(entry.findFieldByNumber(2).type.toProto())
                    val mapRules = typeRules?.takeIf { it.first.name == "map" }?.second
                    keys = nestedValue(entry.findFieldByNumber(1), mapRules, "keys", FIELD_MAP, MAP_KEYS)
                    values = nestedValue(entry.findFieldByNumber(2), mapRules, "values", FIELD_MAP, MAP_VALUES)
                } else if (field.isRepeated) {
                    val repeatedRules = typeRules?.takeIf { it.first.name == "repeated" }?.second
                    items = nestedValue(field, repeatedRules, "items", FIELD_REPEATED, REPEATED_ITEMS)
                }
            }
            return FieldInfo(builder, value, items, keys, values)
        }

        /** The rules of a list's items, or of a map's keys or values, which are `member` of [parent]. */
        private fun nestedValue(
            field: FieldDescriptor,
            parent: Message?,
            member: String,
            parentElement: FieldPathElement,
            memberElement: FieldPathElement,
        ): ValueInfo {
            val rulesMessage =
                parent?.let { message ->
                    val memberField = message.descriptorForType.findFieldByName(member)
                    if (message.hasField(memberField)) message.getField(memberField) as Message else null
                }
            val ignore = rulesMessage?.let { FieldRules.parseFrom(it.toByteString()).ignore } ?: Ignore.IGNORE_UNSPECIFIED
            return buildValue(field, rulesMessage, ignore, forItems = true, prefix = listOf(parentElement, memberElement))
        }

        /**
         * The rules of a field's value, or of an item, key or value of it when [forItems], whose rule paths
         * start with [prefix].
         */
        private fun buildValue(
            field: FieldDescriptor,
            rulesMessage: Message?,
            ignore: Ignore,
            forItems: Boolean,
            prefix: List<FieldPathElement>,
        ): ValueInfo {
            val value = Value.newBuilder()
            val info = ValueInfo(value)
            val single = forItems || !field.isRepeated
            if (field.type == FieldDescriptor.Type.ENUM && single) {
                value.enumZero =
                    field.enumType.values
                        .first()
                        .number
            }
            if (field.javaType == FieldDescriptor.JavaType.MESSAGE && single &&
                !field.isMapField
            ) {
                value.typeName = field.messageType.fullName
            }
            if (ignore == Ignore.IGNORE_ALWAYS) return info
            value.ignoreIfZero = forItems && ignore == Ignore.IGNORE_IF_ZERO_VALUE

            val thisType = thisType(field, forItems)
            val rules = rulesMessage?.let { FieldRules.parseFrom(it.toByteString()) } ?: FieldRules.getDefaultInstance()
            rules.celExpressionList.forEachIndexed { index, expression ->
                val rule =
                    RuleProto
                        .newBuilder()
                        .setId(expression)
                        .setExpression(expression)
                        .build()
                compileRule(
                    rule,
                    thisType,
                    path(prefix, FIELD_CEL_EXPRESSION.toBuilder().setIndex(index.toLong()).build()),
                    info.warnings,
                )?.let(value::addRules)
            }
            rules.celList.forEachIndexed { index, rule ->
                compileRule(
                    rule,
                    thisType,
                    path(prefix, FIELD_CEL.toBuilder().setIndex(index.toLong()).build()),
                    info.warnings,
                )?.let(value::addRules)
            }

            if (field.javaType == FieldDescriptor.JavaType.MESSAGE && single && !field.isMapField && !isWellKnown(field.messageType)) {
                info.embedded = field.messageType
                build(field.messageType)
            }

            val (set, typeRules) = setTypeRules(rulesMessage) ?: return info
            val expected = expectedRules(field, forItems)
            if (expected == null) {
                throw CompileException("mismatched message rules, ${set.name} is not a valid rule for field ${field.name}")
            }
            if (expected != set.name) {
                throw CompileException("expected rule $expected, got ${set.name} on field ${field.name}")
            }
            if (!typeRules.unknownFields.asMap().isEmpty()) {
                throw CompileException("unrecognized field rules in ${typeRules.descriptorForType.fullName} on field ${field.name}")
            }
            val setElement = element(set)
            when (set.name) {
                "enum" -> {
                    if (EnumRules.parseFrom(typeRules.toByteString()).definedOnly && field.type == FieldDescriptor.Type.ENUM) {
                        value.definedOnly =
                            DefinedOnly
                                .newBuilder()
                                .addAllValues(field.enumType.values.map { it.number })
                                .setRulePath(path(prefix, setElement, ENUM_DEFINED_ONLY))
                                .build()
                    }
                }

                "any" -> {
                    val any = AnyRulesProto.parseFrom(typeRules.toByteString())
                    if (any.inCount > 0 || any.notInCount > 0) {
                        value.any =
                            AnyRules
                                .newBuilder()
                                .addAllIn(any.inList)
                                .addAllNotIn(any.notInList)
                                .setInRulePath(path(prefix, setElement, ANY_IN))
                                .setNotInRulePath(path(prefix, setElement, ANY_NOT_IN))
                                .build()
                    }
                }
            }
            for (ruleField in ruleFields(typeRules)) {
                val predefined = pool.predefinedRules(ruleField)?.let { PredefinedRules.parseFrom(it.toByteString()) } ?: continue
                val rulePath = path(prefix, setElement, element(ruleField))
                for (rule in predefined.celList) {
                    val compiled = compileRule(rule, thisType, rulePath, info.warnings, typeRules, ruleField) ?: continue
                    if (!native) {
                        value.addRules(compiled)
                        continue
                    }
                    when (val outcome = NativeRules.build(typeRules, ruleField, rule, thisType, compiled.checked, rulePath)) {
                        is NativeRules.Outcome.Native -> {
                            value.addNative(outcome.rule)
                        }

                        NativeRules.Outcome.Passes -> {}

                        NativeRules.Outcome.Cel -> {
                            value.addRules(compiled)
                        }
                    }
                }
            }
            return info
        }

        /** The rule fields that a type-specific rules message sets: fields in declaration order, then extensions by number. */
        private fun ruleFields(typeRules: Message): List<FieldDescriptor> =
            typeRules.allFields.keys.sortedWith(
                compareBy<FieldDescriptor> { it.isExtension }.thenBy { if (it.isExtension) it.number else it.index },
            )

        /** The member of FieldRules' `type` oneof that [rules] sets, and its value, if it sets one. */
        private fun setTypeRules(rules: Message?): Pair<FieldDescriptor, Message>? {
            if (rules == null) return null
            val oneof = rules.descriptorForType.oneofs.firstOrNull { it.name == "type" } ?: return null
            val set = rules.getOneofFieldDescriptor(oneof) ?: return null
            return set to rules.getField(set) as Message
        }

        /**
         * A rule, compiled, or null if its expression always passes, as a predefined rule can once its values
         * are folded. Adds what is wrong with it, but doesn't fail compilation, to [warnings].
         */
        private fun compileRule(
            rule: RuleProto,
            thisType: CelType,
            rulePath: FieldPath,
            warnings: MutableList<String>,
            rules: Message? = null,
            ruleField: FieldDescriptor? = null,
        ): Rule? {
            val compiled = expressions.compile(rule.expression, thisType, rules, ruleField) ?: return null
            compiled.selectedFromAnys.mapTo(warnings) { field ->
                "rule ${rule.id.ifEmpty { rule.expression }} selects field $field from a google.protobuf.Any, " +
                    "which fails when validating unless the Any packs a google.protobuf.Struct"
            }
            return Rule
                .newBuilder()
                .setId(rule.id)
                .setMessage(rule.message)
                .setExpression(rule.expression)
                .setChecked(compiled.checked)
                .setRulePath(rulePath)
                .build()
        }

        /** A message's or field's CEL rules: `cel_expression`, whose expressions are their IDs, then `cel`. */
        private fun celRules(
            expressions: List<String>,
            rules: List<RuleProto>,
        ): List<RuleProto> =
            expressions.map {
                RuleProto
                    .newBuilder()
                    .setId(it)
                    .setExpression(it)
                    .build()
            } + rules

        // Emitting: indexes for the types that the runtime needs, which have rules or strings that must
        // be valid UTF-8.

        private fun emit(
            roots: List<Descriptor>,
            warn: Consumer<CompilationWarning>,
        ): CompiledRules {
            val built = types.values.toList()
            // A type has rules if it has its own, or embeds a type that has rules.
            val hasRules = HashMap<String, Boolean>()
            built.forEach { info ->
                hasRules[info.descriptor.fullName] = info.error != null ||
                    info.rules.isNotEmpty() ||
                    info.oneofs.isNotEmpty() ||
                    info.fields.any { field -> field.field.required || field.values().any { it.hasOwnRules } }
            }
            val errors = built.associate { it.descriptor.fullName to it.error }.toMutableMap()
            do {
                var changed = false
                for (info in built) {
                    val name = info.descriptor.fullName
                    for (embedded in info.fields.flatMap { field -> field.values().mapNotNull { it.embedded } }) {
                        if (hasRules[embedded.fullName] == true && hasRules[name] != true) {
                            hasRules[name] = true
                            changed = true
                        }
                        val error = errors[embedded.fullName]
                        if (error != null && errors[name] == null) {
                            errors[name] = error
                            changed = true
                        }
                    }
                }
            } while (changed)

            val utf8 = Utf8(pool)
            val index = LinkedHashMap<String, Int>()
            val queue = ArrayDeque<Descriptor>()

            fun include(descriptor: Descriptor): Int =
                index.getOrPut(descriptor.fullName) {
                    queue.add(descriptor)
                    index.size
                }
            roots.forEach(::include)
            val emitted = mutableListOf<MessageType>()
            while (queue.isNotEmpty()) {
                val descriptor = queue.removeFirst()
                val name = descriptor.fullName
                val type = MessageType.newBuilder().setName(name).setHasRules(hasRules[name] == true)
                JavaNames.binaryName(descriptor)?.let { type.javaClass = it }
                val info = types[name]
                val error = errors[name]
                if (error != null) {
                    type.compilationError = error
                } else if (info != null && hasRules[name] == true) {
                    (info.warnings + info.fields.flatMap { field -> field.values().flatMap { it.warnings } })
                        .forEach { warn.accept(CompilationWarning(descriptor.file.name, name, it)) }
                    type.addAllRules(info.rules)
                    type.addAllOneofs(info.oneofs)
                    for (field in info.fields) {
                        fun emitValue(value: ValueInfo?): Value? {
                            if (value == null) return null
                            val embedded = value.embedded?.takeIf { hasRules[it.fullName] == true }
                            if (embedded != null) value.value.messageType = include(embedded)
                            return value.value.build()
                        }
                        val hasEmbedded = field.values().any { value -> value.embedded?.let { hasRules[it.fullName] } == true }
                        if (!field.field.required && !hasEmbedded && field.values().none { it.hasOwnRules }) continue
                        emitValue(field.value)?.let { field.field.setValue(it) }
                        emitValue(field.items)?.let { field.field.setItems(it) }
                        emitValue(field.keys)?.let { field.field.setKeys(it) }
                        emitValue(field.values)?.let { field.field.setValues(it) }
                        type.addFields(field.field)
                    }
                }
                if (error == null) {
                    for (field in utf8.fields(descriptor)) {
                        val entry =
                            Utf8Field
                                .newBuilder()
                                .setNumber(field.number)
                                .setFullName(field.fullName)
                                .setType(field.type.toProto())
                        if (field.javaType == FieldDescriptor.JavaType.MESSAGE) entry.messageType = include(field.messageType)
                        type.addUtf8(entry)
                    }
                }
                emitted += type.build()
            }
            return CompiledRules
                .newBuilder()
                .setVersion(FORMAT_VERSION)
                .addAllTypes(emitted)
                .build()
        }

        /** Which fields of a type hold strings that must be valid UTF-8, or messages that do. */
        private class Utf8(
            private val pool: DescriptorPool,
        ) {
            /** The types whose messages can hold such a string, in their fields or in their messages'. */
            private val contains: Set<String> =
                HashSet<String>().apply {
                    val messages = pool.messages.values
                    do {
                        val size = this.size
                        for (message in messages) {
                            if (message.fullName !in this && fieldsOf(message).any { holds(it, this) }) add(message.fullName)
                        }
                    } while (this.size != size)
                }

            /** The fields of [descriptor], and the extensions of it, that hold such strings or messages. */
            fun fields(descriptor: Descriptor): List<FieldDescriptor> = fieldsOf(descriptor).filter { holds(it, contains) }

            private fun fieldsOf(descriptor: Descriptor) = descriptor.fields + pool.extensions[descriptor.fullName].orEmpty()

            private fun holds(
                field: FieldDescriptor,
                contains: Set<String>,
            ) = pool.mustBeUtf8(field) || (field.javaType == FieldDescriptor.JavaType.MESSAGE && field.messageType.fullName in contains)
        }

        public companion object {
            /** The version of the compiled rules' format that this compiler writes. */
            public const val FORMAT_VERSION: Int = 1

            private val FIELD_CEL = fieldRulesElement("cel")
            private val FIELD_CEL_EXPRESSION = fieldRulesElement("cel_expression")
            private val FIELD_REPEATED = fieldRulesElement("repeated")
            private val FIELD_MAP = fieldRulesElement("map")
            private val REPEATED_ITEMS = element(RepeatedRules.getDescriptor().findFieldByName("items"))
            private val MAP_KEYS = element(MapRules.getDescriptor().findFieldByName("keys"))
            private val MAP_VALUES = element(MapRules.getDescriptor().findFieldByName("values"))
            private val ENUM_DEFINED_ONLY = element(EnumRules.getDescriptor().findFieldByName("defined_only"))
            private val ANY_IN = element(AnyRulesProto.getDescriptor().findFieldByName("in"))
            private val ANY_NOT_IN = element(AnyRulesProto.getDescriptor().findFieldByName("not_in"))

            private val WRAPPER_RULES =
                mapOf(
                    "google.protobuf.BoolValue" to "bool",
                    "google.protobuf.BytesValue" to "bytes",
                    "google.protobuf.DoubleValue" to "double",
                    "google.protobuf.FloatValue" to "float",
                    "google.protobuf.Int32Value" to "int32",
                    "google.protobuf.Int64Value" to "int64",
                    "google.protobuf.StringValue" to "string",
                    "google.protobuf.UInt32Value" to "uint32",
                    "google.protobuf.UInt64Value" to "uint64",
                )

            private val WELL_KNOWN_RULES =
                mapOf(
                    "google.protobuf.Any" to "any",
                    "google.protobuf.Duration" to "duration",
                    "google.protobuf.FieldMask" to "field_mask",
                    "google.protobuf.Timestamp" to "timestamp",
                ) + WRAPPER_RULES

            private fun fieldRulesElement(name: String) = element(FieldRules.getDescriptor().findFieldByName(name))

            /** A field's path element: its number, its name (an extension's full name in brackets) and its type. */
            private fun element(field: FieldDescriptor): FieldPathElement =
                FieldPathElement
                    .newBuilder()
                    .setFieldNumber(field.number)
                    .setFieldName(if (field.isExtension) "[${field.fullName}]" else field.name)
                    .setFieldType(field.type.toProto())
                    .build()

            private fun path(
                prefix: List<FieldPathElement>,
                vararg elements: FieldPathElement,
            ): FieldPath =
                FieldPath
                    .newBuilder()
                    .addAllElements(prefix)
                    .addAllElements(elements.asList())
                    .build()

            private fun hasPresence(field: FieldDescriptor) = !field.isRepeated && field.hasPresence()

            private fun isWellKnown(descriptor: Descriptor) = descriptor.file.name.startsWith("google/protobuf/")

            /** The FieldRules member that a field's type takes, or null for a message type that takes none. */
            private fun expectedRules(
                field: FieldDescriptor,
                forItems: Boolean,
            ): String? =
                when {
                    !forItems && field.isMapField -> "map"
                    !forItems && field.isRepeated -> "repeated"
                    field.javaType == FieldDescriptor.JavaType.MESSAGE -> WELL_KNOWN_RULES[field.messageType.fullName]
                    else -> field.type.name.lowercase()
                }

            /** The type of `this` in a field's rules: the field's, an item's, or a wrapper's value's. */
            private fun thisType(
                field: FieldDescriptor,
                forItems: Boolean,
            ): CelType {
                if (!forItems && field.isMapField) {
                    val entry = field.messageType
                    return MapType.create(thisType(entry.findFieldByNumber(1), true), thisType(entry.findFieldByNumber(2), true))
                }
                if (!forItems && field.isRepeated) return ListType.create(thisType(field, true))
                return when (field.javaType!!) {
                    FieldDescriptor.JavaType.MESSAGE -> {
                        when (field.messageType.fullName) {
                            in WRAPPER_RULES -> thisType(field.messageType.findFieldByName("value"), true)
                            "google.protobuf.Any" -> SimpleType.ANY
                            "google.protobuf.Duration" -> SimpleType.DURATION
                            "google.protobuf.Timestamp" -> SimpleType.TIMESTAMP
                            "google.protobuf.Struct" -> MapType.create(SimpleType.STRING, SimpleType.DYN)
                            "google.protobuf.Value" -> SimpleType.DYN
                            "google.protobuf.ListValue" -> ListType.create(SimpleType.DYN)
                            else -> StructTypeReference.create(field.messageType.fullName)
                        }
                    }

                    FieldDescriptor.JavaType.INT, FieldDescriptor.JavaType.LONG, FieldDescriptor.JavaType.ENUM -> {
                        when (field.type) {
                            FieldDescriptor.Type.UINT32,
                            FieldDescriptor.Type.UINT64,
                            FieldDescriptor.Type.FIXED32,
                            FieldDescriptor.Type.FIXED64,
                            -> {
                                SimpleType.UINT
                            }

                            else -> {
                                SimpleType.INT
                            }
                        }
                    }

                    FieldDescriptor.JavaType.FLOAT, FieldDescriptor.JavaType.DOUBLE -> {
                        SimpleType.DOUBLE
                    }

                    FieldDescriptor.JavaType.BOOLEAN -> {
                        SimpleType.BOOL
                    }

                    FieldDescriptor.JavaType.STRING -> {
                        SimpleType.STRING
                    }

                    FieldDescriptor.JavaType.BYTE_STRING -> {
                        SimpleType.BYTES
                    }
                }
            }
        }
    }
