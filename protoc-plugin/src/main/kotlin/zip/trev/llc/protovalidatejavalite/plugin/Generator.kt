package zip.trev.llc.protovalidatejavalite.plugin

import com.google.protobuf.DescriptorProtos.DescriptorProto
import com.google.protobuf.DescriptorProtos.Edition
import com.google.protobuf.DescriptorProtos.FileDescriptorProto
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorRequest
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorResponse
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiler.RuleCompiler

/** The parameter that carries rules that can't be compiled to the runtime, instead of failing. */
internal const val ALLOW_COMPILATION_ERRORS = "allow_compilation_errors"

/**
 * Generates, for each file to generate that has message types, a Java class that embeds the compiled
 * rules of its message types, and of the types they contain.
 *
 * Rules that can't be compiled fail generation, unless the `allow_compilation_errors` parameter is
 * given: then they are carried to the runtime, which reports a CompilationError when it validates a
 * message of their type, and [warn] is called with each. It is also called with the rules that compile, but
 * that the compiler warns are likely to fail when validating.
 */
internal fun generate(
    request: CodeGeneratorRequest,
    warn: (String) -> Unit = {},
): CodeGeneratorResponse {
    val response =
        CodeGeneratorResponse
            .newBuilder()
            .setSupportedFeatures(
                (
                    CodeGeneratorResponse.Feature.FEATURE_PROTO3_OPTIONAL_VALUE or
                        CodeGeneratorResponse.Feature.FEATURE_SUPPORTS_EDITIONS_VALUE
                ).toLong(),
            ).setMinimumEdition(Edition.EDITION_PROTO2_VALUE)
            .setMaximumEdition(Edition.EDITION_2024_VALUE)
    val parameters =
        request.parameter
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
    val unknown = parameters - ALLOW_COMPILATION_ERRORS
    if (unknown.isNotEmpty()) {
        return response.setError("unknown parameters: ${unknown.joinToString()}; the only one is $ALLOW_COMPILATION_ERRORS").build()
    }
    val allowCompilationErrors = ALLOW_COMPILATION_ERRORS in parameters

    val compiler = RuleCompiler(FileDescriptorSet.newBuilder().addAllFile(request.protoFileList).build())
    val files = request.protoFileList.associateBy { it.name }
    val errors = mutableListOf<String>()
    // A type's rules are compiled for every file with a type that contains it, but warned about once.
    val warnings = mutableSetOf<String>()
    for (name in request.fileToGenerateList) {
        val file = files.getValue(name)
        val types = messageTypes(file)
        if (types.isEmpty()) continue
        val rules = compiler.compile(types) { if (warnings.add(it.toString())) warn(it.toString()) }
        val fileErrors = rules.typesList.filter { it.compilationError.isNotEmpty() }.map { "$name: ${it.name}: ${it.compilationError}" }
        if (allowCompilationErrors) fileErrors.forEach(warn) else errors += fileErrors

        val javaPackage = if (file.options.hasJavaPackage()) file.options.javaPackage else file.`package`
        val className = className(file)
        if (file.messageTypeList.any { it.name == className } ||
            file.enumTypeList.any { it.name == className } ||
            file.serviceList.any { it.name == className }
        ) {
            return response.setError("$name: $className, the class of its rules, would clash with a type of the same name").build()
        }
        response.addFile(
            CodeGeneratorResponse.File
                .newBuilder()
                .setName((if (javaPackage.isEmpty()) "" else javaPackage.replace('.', '/') + "/") + "$className.java")
                .setContent(javaSource(name, javaPackage, className, rules)),
        )
    }
    if (errors.isNotEmpty()) {
        return response
            .clearFile()
            .setError(
                "rules that can't be compiled (give the $ALLOW_COMPILATION_ERRORS parameter to report them when validating instead):\n" +
                    errors.joinToString("\n"),
            ).build()
    }
    return response.build()
}

/** The full names of a file's message types, nested ones included, without map entries. */
private fun messageTypes(file: FileDescriptorProto): List<String> {
    val names = mutableListOf<String>()

    fun add(
        prefix: String,
        message: DescriptorProto,
    ) {
        if (message.options.mapEntry) return
        val name = if (prefix.isEmpty()) message.name else "$prefix.${message.name}"
        names += name
        message.nestedTypeList.forEach { add(name, it) }
    }
    file.messageTypeList.forEach { add(file.`package`, it) }
    return names
}

/** The class of a file's rules: its name in upper camel case, then ValidationRules. */
internal fun className(file: FileDescriptorProto): String {
    val base =
        file.name
            .substringAfterLast('/')
            .removeSuffix(".proto")
            .split(Regex("[^A-Za-z0-9]+"))
            .filter(String::isNotEmpty)
            .joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
    val name = base + "ValidationRules"
    return if (name.first().isDigit()) "_$name" else name
}

/**
 * Java source that embeds the encoded rules in string constants, a character for each byte, as
 * protobuf embeds descriptors. Each constant stays well under the class file's limit of 65535 bytes.
 */
private fun javaSource(
    file: String,
    javaPackage: String,
    className: String,
    rules: CompiledRules,
): String =
    buildString {
        appendLine("// Generated by protoc-gen-protovalidate-javalite. DO NOT EDIT.")
        appendLine("// source: $file")
        appendLine()
        if (javaPackage.isNotEmpty()) {
            appendLine("package $javaPackage;")
            appendLine()
        }
        appendLine("/**")
        appendLine(" * The compiled buf.validate rules of the message types in {@code $file}, and of the types they contain,")
        appendLine(" * for protovalidate-javalite's runtime.")
        appendLine(" */")
        appendLine("public final class $className {")
        appendLine("  private static final String[] ENCODED = {")
        rules.toByteArray().asList().chunked(CHUNK_SIZE).forEach { chunk ->
            append("    \"")
            chunk.forEach { append(escape(it)) }
            appendLine("\",")
        }
        appendLine("  };")
        appendLine()
        appendLine("  /** Returns the encoded rules: a {@code zip.trev.llc.protovalidatejavalite.compiled.CompiledRules}. */")
        appendLine("  public static byte[] encoded() {")
        appendLine("    int size = 0;")
        appendLine("    for (String chunk : ENCODED) {")
        appendLine("      size += chunk.length();")
        appendLine("    }")
        appendLine("    byte[] bytes = new byte[size];")
        appendLine("    int offset = 0;")
        appendLine("    for (String chunk : ENCODED) {")
        appendLine("      for (int i = 0; i < chunk.length(); i++) {")
        appendLine("        bytes[offset++] = (byte) chunk.charAt(i);")
        appendLine("      }")
        appendLine("    }")
        appendLine("    return bytes;")
        appendLine("  }")
        appendLine()
        appendLine("  private $className() {}")
        appendLine("}")
    }

/** Bytes per string constant: at most two bytes each in the class file's modified UTF-8. */
private const val CHUNK_SIZE = 16384

/** A byte as a character in a Java string literal: printable ASCII as itself, anything else in octal. */
private fun escape(byte: Byte): String {
    val value = byte.toInt() and 0xff
    return when {
        value == '"'.code -> "\\\""
        value == '\\'.code -> "\\\\"
        value in 0x20..0x7e -> value.toChar().toString()
        else -> "\\" + value.toString(8).padStart(3, '0')
    }
}
