package zip.trev.llc.protovalidatejavalite.plugin

import com.google.protobuf.DescriptorProtos.FileDescriptorProto
import com.google.protobuf.DescriptorProtos.FileDescriptorSet
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorRequest
import zip.trev.llc.protovalidatejavalite.compiled.CompiledRules
import zip.trev.llc.protovalidatejavalite.compiler.RuleCompiler
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import javax.tools.ToolProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GeneratorTest {
    private val descriptors = FileDescriptorSet.parseFrom(File(System.getProperty("protovalidate.descriptors")).readBytes())

    private fun request(
        file: String,
        parameter: String = "",
    ): CodeGeneratorRequest =
        CodeGeneratorRequest
            .newBuilder()
            .addAllProtoFile(descriptors.fileList)
            .addFileToGenerate(file)
            .setParameter(parameter)
            .build()

    /** Compiles a generated class for Java 8, as on Android, and returns the rules it embeds. */
    private fun load(source: File): CompiledRules {
        val classes = Files.createTempDirectory("generated").toFile()
        val compiled =
            ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "8", "-Xlint:-options", "-d", classes.path, source.path)
        assertEquals(0, compiled, "javac failed on ${source.name}")
        val className =
            source
                .relativeTo(
                    File(System.getProperty("protovalidate.pluginOutput")),
                ).path
                .removeSuffix(".java")
                .replace('/', '.')
        URLClassLoader(arrayOf(classes.toURI().toURL())).use { loader ->
            val encoded = loader.loadClass(className).getMethod("encoded").invoke(null) as ByteArray
            return CompiledRules.parseFrom(encoded)
        }
    }

    @Test
    fun protocRunsThePlugin() {
        val source = File(System.getProperty("protovalidate.pluginOutput"), "com/example/v1/ExampleValidationRules.java")
        val rules = load(source)
        val expected = RuleCompiler(descriptors).compile(listOf("example.v1.User", "example.v1.User.Address", "example.v1.Note"))
        assertEquals(expected, rules)
        assertTrue(rules.typesList.first { it.name == "example.v1.User" }.hasRules)
    }

    @Test
    fun failsOnCompilationErrors() {
        val response = generate(request("example/v1/invalid.proto"))
        assertTrue(response.fileList.isEmpty())
        assertTrue(
            "example/v1/invalid.proto: example.v1.Invalid: expected rule int32, got string on field value" in response.error,
            response.error,
        )
    }

    @Test
    fun carriesCompilationErrorsWhenAllowed() {
        val warnings = mutableListOf<String>()
        val response = generate(request("example/v1/invalid.proto", ALLOW_COMPILATION_ERRORS)) { warnings += it }
        assertEquals("", response.error)
        assertEquals("example/v1/InvalidValidationRules.java", response.fileList.single().name)
        assertEquals(listOf("example/v1/invalid.proto: example.v1.Invalid: expected rule int32, got string on field value"), warnings)
    }

    @Test
    fun warnsAboutFieldsSelectedFromAnysOnce() {
        val warnings = mutableListOf<String>()
        // Both files' rules hold those of packed.proto's type.
        val request = request("example/v1/packed.proto").toBuilder().addFileToGenerate("example/v1/packed_import.proto").build()
        val response = generate(request) { warnings += it }
        assertEquals("", response.error)
        assertEquals(2, response.fileCount)
        assertEquals(
            listOf(
                "example/v1/packed.proto: example.v1.Request: rule user_is_x selects field name from a google.protobuf.Any, " +
                    "which fails when validating unless the Any packs a google.protobuf.Struct",
            ),
            warnings,
        )
    }

    @Test
    fun skipsFilesWithoutMessages() {
        val response = generate(request("example/v1/empty.proto"))
        assertEquals("", response.error)
        assertTrue(response.fileList.isEmpty())
    }

    @Test
    fun rejectsUnknownParameters() {
        assertTrue("unknown parameters: lite" in generate(request("example/v1/example.proto", "lite")).error)
    }

    @Test
    fun namesClassesAfterFiles() {
        fun name(file: String) = className(FileDescriptorProto.newBuilder().setName(file).build())
        assertEquals("FooBarBazValidationRules", name("a/foo_bar-baz.proto"))
        assertEquals("_1xValidationRules", name("1x.proto"))
    }
}
