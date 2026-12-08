package zip.trev.llc.protovalidatejavalite.compiler

import com.google.protobuf.DescriptorProtos.Edition
import com.google.protobuf.DescriptorProtos.FeatureSet
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.FileDescriptor
import com.google.protobuf.ExtensionRegistry
import com.google.protobuf.JavaFeaturesProto
import com.google.protobuf.JavaFeaturesProto.JavaFeatures
import com.google.protobuf.JavaFeaturesProto.JavaFeatures.NestInFileClassFeature.NestInFileClass

/**
 * The names of the Java classes that protoc-gen-java generates, as its `ClassNameResolver` names them, for
 * protobuf-java and protobuf-javalite alike.
 */
internal object JavaNames {
    private val registry = ExtensionRegistry.newInstance().apply { add(JavaFeaturesProto.java_) }

    /**
     * The binary name of a message type's class, as `Class.getName` has it: its Java package, then its file's
     * class if it is nested in it, then its name, with `$` between nested classes. Null for a map entry, which
     * has no class.
     */
    fun binaryName(message: Descriptor): String? {
        if (message.options.mapEntry) return null
        val file = message.file
        var top = message
        while (top.containingType != null) top = top.containingType
        val nested = generateSequence(message) { it.containingType }.map { it.name }.toList().asReversed()
        val outer = if (nestInFileClass(top)) listOf(fileClass(file)) else emptyList()
        val name = (outer + nested).joinToString("$")
        val pkg = javaPackage(file)
        return if (pkg.isEmpty()) name else "$pkg.$name"
    }

    /** A file's Java package: its `java_package`, or else its proto package. */
    fun javaPackage(file: FileDescriptor): String = if (file.options.hasJavaPackage()) file.options.javaPackage else file.`package`

    /** The name of a file's class, which holds its descriptor and, unless they have their own, its types. */
    fun fileClass(file: FileDescriptor): String {
        if (file.options.hasJavaOuterClassname()) return file.options.javaOuterClassname
        val useOldDefault = fileFeatures(file).useOldOuterClassnameDefault
        val base =
            underscoresToCamelCase(
                file.name
                    .substringAfterLast('/')
                    .removeSuffix(".protodevel")
                    .removeSuffix(".proto"),
            )
        if (!useOldDefault) return base + "Proto"
        // The old default is disambiguated from a type of the same name.
        return if (hasConflictingName(file, base)) base + "OuterClass" else base
    }

    /** Whether a top-level message's class is nested in its file's class. */
    private fun nestInFileClass(message: Descriptor): Boolean =
        when (messageFeatures(message).nestInFileClass) {
            NestInFileClass.YES -> true
            NestInFileClass.NO -> false
            else -> !message.file.options.javaMultipleFiles
        }

    private fun hasConflictingName(
        file: FileDescriptor,
        name: String,
    ): Boolean {
        fun conflicts(message: Descriptor): Boolean =
            message.name == name || message.nestedTypes.any(::conflicts) || message.enumTypes.any { it.name == name }
        return file.enumTypes.any { it.name == name } ||
            file.services.any { it.name == name } ||
            file.messageTypes.any(::conflicts)
    }

    /** The Java features of a file: its own, over its edition's defaults. */
    private fun fileFeatures(file: FileDescriptor): JavaFeatures {
        val defaults = defaults(file)
        val features =
            file
                .toProto()
                .options
                .takeIf { it.hasFeatures() }
                ?.features ?: return defaults
        return defaults.toBuilder().mergeFrom(java(features)).build()
    }

    /** The Java features of a top-level message: its own, over its file's. */
    private fun messageFeatures(message: Descriptor): JavaFeatures {
        val inherited = fileFeatures(message.file)
        val features =
            message
                .toProto()
                .options
                .takeIf { it.hasFeatures() }
                ?.features ?: return inherited
        return inherited.toBuilder().mergeFrom(java(features)).build()
    }

    /** The `pb.java` extension of [features], which options keep as an unknown field. */
    private fun java(features: FeatureSet): JavaFeatures =
        FeatureSet.parseFrom(features.toByteString(), registry).getExtension(JavaFeaturesProto.java_)

    /** The defaults of the Java features that name classes, for a file's edition. */
    private fun defaults(file: FileDescriptor): JavaFeatures {
        val proto = file.toProto()
        val edition2024 = proto.syntax == "editions" && proto.edition.number >= Edition.EDITION_2024_VALUE
        return JavaFeatures
            .newBuilder()
            .setUseOldOuterClassnameDefault(!edition2024)
            .setNestInFileClass(if (edition2024) NestInFileClass.NO else NestInFileClass.LEGACY)
            .build()
    }

    /** protoc-gen-java's `UnderscoresToCamelCase`, with the first letter capitalized. */
    private fun underscoresToCamelCase(input: String): String {
        val result = StringBuilder()
        var capNext = true
        for (c in input) {
            when (c) {
                in 'a'..'z' -> {
                    result.append(if (capNext) c.uppercaseChar() else c)
                    capNext = false
                }

                in 'A'..'Z' -> {
                    result.append(c)
                    capNext = false
                }

                in '0'..'9' -> {
                    result.append(c)
                    capNext = true
                }

                else -> {
                    capNext = true
                }
            }
        }
        return result.toString()
    }
}
