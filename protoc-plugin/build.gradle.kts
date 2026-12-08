import org.gradle.api.publish.maven.MavenPublication
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    application
    `java-library`
    `maven-publish`
}

dependencies {
    implementation(project(":compiler"))

    testImplementation(kotlin("test"))
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

// The plugin runs where code is generated, as the compiler does.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

kotlin {
    jvmToolchain(25)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

application {
    mainClass.set("zip.trev.llc.protovalidatejavalite.plugin.MainKt")
    applicationName = "protoc-gen-protovalidate-javalite"
}

// The plugin as one executable jar, which protobuf-gradle-plugin runs with `@jar` artifacts. It keeps each
// dependency's license and notice files, in META-INF/licenses/<dependency>.
val executableJar =
    tasks.register<Jar>("executableJar") {
        description = "Assembles protoc-gen-protovalidate-javalite as an executable jar."
        archiveClassifier.set("jdk17")
        manifest.attributes["Main-Class"] = application.mainClass.get()
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        from(sourceSets.main.get().output)
        val runtimeClasspath = configurations.runtimeClasspath.get()
        dependsOn(runtimeClasspath)
        // Each dependency gets its own copy spec, so that its license files can be moved to its own
        // directory, which resolves the classpath when the task is configured.
        runtimeClasspath.filter { it.name.endsWith(".jar") }.forEach { jar ->
            from(zipTree(jar)) {
                exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/*/module-info.class", "module-info.class")
                eachFile {
                    if (Regex("META-INF/(LICENSE|NOTICE|COPYING)[^/]*", RegexOption.IGNORE_CASE).matches(path)) {
                        path = "META-INF/licenses/${jar.nameWithoutExtension}/$name"
                    }
                }
            }
        }
    }

tasks.assemble {
    dependsOn(executableJar)
}

publishing {
    publications.named<MavenPublication>("maven") {
        artifact(executableJar)
    }
}

// The tests' protos, as a FileDescriptorSet, for the tests that run the plugin in-process.
val generateTestDescriptors =
    tasks.register<Exec>("generateTestDescriptors") {
        description = "Builds a FileDescriptorSet of the tests' protos."
        val protovalidate = providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto/protovalidate") }
        val protos = layout.projectDirectory.dir("src/test/proto")
        val output = layout.buildDirectory.file("test-descriptors/example.binpb")
        inputs.dir(protovalidate).withPropertyName("protovalidate")
        inputs.dir(protos).withPropertyName("protos")
        outputs.file(output).withPropertyName("output")
        executable = "protoc"
        argumentProviders.add {
            listOf(
                "--proto_path=${protovalidate.get()}",
                "--proto_path=${protos.asFile}",
                "--include_imports",
                "--descriptor_set_out=${output.get().asFile}",
            ) + fileTree(protos) { include("**/*.proto") }.map { it.relativeTo(protos.asFile).path }.sorted()
        }
        doFirst {
            output
                .get()
                .asFile.parentFile
                .mkdirs()
        }
    }

// Runs the installed plugin with protoc, as an application would, on the tests' valid protos.
val runPlugin =
    tasks.register<Exec>("runPlugin") {
        description = "Generates the tests' rules classes with protoc and the installed plugin."
        val installDist = tasks.named<Sync>("installDist")
        dependsOn(installDist)
        val plugin = installDist.map { it.destinationDir.resolve("bin/protoc-gen-protovalidate-javalite") }
        // The installed plugin, so that the output is regenerated when the plugin changes.
        inputs.files(installDist).withPropertyName("plugin")
        val protovalidate = providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto/protovalidate") }
        val protos = layout.projectDirectory.dir("src/test/proto")
        val output = layout.buildDirectory.dir("plugin-output")
        inputs.dir(protovalidate).withPropertyName("protovalidate")
        inputs.dir(protos).withPropertyName("protos")
        outputs.dir(output).withPropertyName("output")
        executable = "protoc"
        argumentProviders.add {
            listOf(
                "--plugin=protoc-gen-protovalidate-javalite=${plugin.get()}",
                "--proto_path=${protovalidate.get()}",
                "--proto_path=${protos.asFile}",
                "--protovalidate-javalite_out=${output.get().asFile}",
                "example/v1/example.proto",
            )
        }
        doFirst {
            output.get().asFile.deleteRecursively()
            output.get().asFile.mkdirs()
        }
    }

tasks.test {
    val descriptors = generateTestDescriptors.map { it.outputs.files.singleFile }
    val output = runPlugin.map { it.outputs.files.singleFile }
    inputs.file(descriptors).withPropertyName("testDescriptors")
    inputs.dir(output).withPropertyName("pluginOutput")
    jvmArgumentProviders.add {
        listOf("-Dprotovalidate.descriptors=${descriptors.get()}", "-Dprotovalidate.pluginOutput=${output.get()}")
    }
}
