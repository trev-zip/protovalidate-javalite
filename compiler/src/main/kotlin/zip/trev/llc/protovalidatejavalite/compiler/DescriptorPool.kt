package zip.trev.llc.protovalidatejavalite.compiler

import com.google.protobuf.AnyProto
import com.google.protobuf.ApiProto
import com.google.protobuf.DescriptorProtos
import com.google.protobuf.DescriptorProtos.FeatureSet
import com.google.protobuf.DescriptorProtos.FileDescriptorProto
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Descriptors.FileDescriptor
import com.google.protobuf.DurationProto
import com.google.protobuf.DynamicMessage
import com.google.protobuf.EmptyProto
import com.google.protobuf.ExtensionRegistry
import com.google.protobuf.FieldMaskProto
import com.google.protobuf.Message
import com.google.protobuf.SourceContextProto
import com.google.protobuf.StructProto
import com.google.protobuf.TimestampProto
import com.google.protobuf.TypeProto
import com.google.protobuf.WrappersProto

/**
 * The descriptors of a [FileDescriptorSet], and the `buf.validate` options on them.
 *
 * Protobuf's well-known files are protobuf-java's own descriptors, whatever the set holds for them,
 * so that options parse with extensions registered against the same `*Options` descriptors, and so that
 * CEL knows the well-known types. Every other file, `buf/validate/validate.proto` included, is built
 * from the set, so that the rules' expressions are those of the validate.proto that the set was
 * compiled against.
 */
internal class DescriptorPool(
    set: FileDescriptorSet,
) {
    val files: List<FileDescriptor>
    val messages: Map<String, Descriptor>

    /** Every extension in the set, by the full name of the message it extends. */
    val extensions: Map<String, List<FieldDescriptor>>

    private val registry = ExtensionRegistry.newInstance()
    private val fieldRules: FieldDescriptor?
    private val messageRules: FieldDescriptor?
    private val oneofRules: FieldDescriptor?
    private val predefinedRules: FieldDescriptor?

    init {
        val protos = set.fileList.associateBy { it.name }
        val built = LinkedHashMap<String, FileDescriptor>()

        fun build(
            name: String,
            path: List<String>,
        ): FileDescriptor {
            built[name]?.let { return it }
            wellKnownFiles[name]?.let { return it.also { built[name] = it } }
            require(name !in path) { "import cycle: ${(path + name).joinToString(" -> ")}" }
            val proto = requireNotNull(protos[name]) { "the descriptor set is missing $name" }
            val dependencies = proto.dependencyList.map { build(it, path + name) }
            return FileDescriptor.buildFrom(proto, dependencies.toTypedArray()).also { built[name] = it }
        }
        set.fileList.forEach { build(it.name, emptyList()) }
        files = built.values.toList()

        val messages = LinkedHashMap<String, Descriptor>()

        fun addMessage(descriptor: Descriptor) {
            messages[descriptor.fullName] = descriptor
            descriptor.nestedTypes.forEach(::addMessage)
        }
        files.forEach { it.messageTypes.forEach(::addMessage) }
        this.messages = messages

        val extensions = files.flatMap { it.extensions } + messages.values.flatMap { it.extensions }
        this.extensions = extensions.groupBy { it.containingType.fullName }
        for (extension in extensions) {
            if (extension.javaType == FieldDescriptor.JavaType.MESSAGE) {
                registry.add(extension, DynamicMessage.getDefaultInstance(extension.messageType))
            } else {
                registry.add(extension)
            }
        }
        val byName = extensions.associateBy { it.fullName }
        fieldRules = byName["buf.validate.field"]
        messageRules = byName["buf.validate.message"]
        oneofRules = byName["buf.validate.oneof"]
        predefinedRules = byName["buf.validate.predefined"]
    }

    /** A message type's `(buf.validate.message)` rules, if it has any. */
    fun messageRules(descriptor: Descriptor): DynamicMessage? = option(descriptor.options, messageRules)

    /** A oneof's `(buf.validate.oneof)` rules, if it has any. */
    fun oneofRules(oneof: com.google.protobuf.Descriptors.OneofDescriptor): DynamicMessage? = option(oneof.options, oneofRules)

    /** A field's `(buf.validate.field)` rules, if it has any. */
    fun fieldRules(field: FieldDescriptor): DynamicMessage? = option(field.options, fieldRules)

    /** A rule field's `(buf.validate.predefined)` rules, if it has any. */
    fun predefinedRules(field: FieldDescriptor): DynamicMessage? = option(field.options, predefinedRules)

    /**
     * Options are built with only protobuf-java's own extensions known, so the `buf.validate` ones are
     * in their unknown fields. Parsing them again with the set's extensions reads them, and the
     * predefined rules that extend them.
     */
    private fun option(
        options: Message,
        extension: FieldDescriptor?,
    ): DynamicMessage? {
        if (extension == null) return null
        if (!options.unknownFields.hasField(extension.number) && !options.allFields.containsKey(extension)) return null
        val parsed = options.parserForType.parseFrom(options.toByteString(), registry)
        return if (parsed.hasField(extension)) parsed.getField(extension) as DynamicMessage else null
    }

    /**
     * Whether a string field must hold valid UTF-8, as protobuf's own runtimes check it: when its
     * `utf8_validation` feature is VERIFY, which is proto3's default and editions', and never
     * proto2's.
     */
    fun mustBeUtf8(field: FieldDescriptor): Boolean {
        if (field.type != FieldDescriptor.Type.STRING) return false
        val file = field.file.toProto()
        return when (file.syntax) {
            "proto3" -> true
            "editions" -> utf8Feature(field, file) != FeatureSet.Utf8Validation.NONE
            else -> false
        }
    }

    /** The `utf8_validation` feature that a field, its messages or its file set, if any of them do. */
    private fun utf8Feature(
        field: FieldDescriptor,
        file: FileDescriptorProto,
    ): FeatureSet.Utf8Validation? {
        val features =
            buildList {
                add(field.toProto().options)
                // A map's key and value take the map field's features.
                val entry = field.containingType
                if (entry != null && entry.options.mapEntry) {
                    entry.containingType
                        ?.fields
                        ?.firstOrNull { it.type == FieldDescriptor.Type.MESSAGE && it.messageType == entry }
                        ?.let { add(it.toProto().options) }
                }
                var message: Descriptor? = if (field.isExtension) field.extensionScope else field.containingType
                while (message != null) {
                    add(message.toProto().options)
                    message = message.containingType
                }
                add(file.options)
            }
        return features
            .map { options ->
                when (options) {
                    is DescriptorProtos.FieldOptions -> options.takeIf { it.hasFeatures() }?.features
                    is DescriptorProtos.MessageOptions -> options.takeIf { it.hasFeatures() }?.features
                    is DescriptorProtos.FileOptions -> options.takeIf { it.hasFeatures() }?.features
                    else -> null
                }
            }.firstNotNullOfOrNull { it?.takeIf(FeatureSet::hasUtf8Validation)?.utf8Validation }
    }

    private companion object {
        val wellKnownFiles: Map<String, FileDescriptor> =
            listOf(
                AnyProto.getDescriptor(),
                ApiProto.getDescriptor(),
                DescriptorProtos.getDescriptor(),
                DurationProto.getDescriptor(),
                EmptyProto.getDescriptor(),
                FieldMaskProto.getDescriptor(),
                SourceContextProto.getDescriptor(),
                StructProto.getDescriptor(),
                TimestampProto.getDescriptor(),
                TypeProto.getDescriptor(),
                WrappersProto.getDescriptor(),
            ).associateBy { it.name }
    }
}
