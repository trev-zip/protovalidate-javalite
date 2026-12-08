import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

dependencies {
    // The buf.validate classes extend protobuf-java's, and the compiler's API takes descriptors.
    api("com.google.protobuf:protobuf-java:4.36.2")
    // CEL's parser, checker and optimizers, which only the full runtime's artifacts have.
    implementation("dev.cel:cel:0.15.0")

    testImplementation(kotlin("test"))
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

// The compiler runs where code is generated, such as in a protoc plugin or a Gradle task, so it targets
// the oldest JVM that Gradle runs on.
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

// protovalidate's conformance cases, whose thousands of message types cover every standard rule, which
// the tests compile.
val generateConformanceDescriptors =
    tasks.register<Exec>("generateConformanceDescriptors") {
        description = "Builds a FileDescriptorSet of protovalidate's conformance cases."
        val protovalidate = providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto") }
        val output = layout.buildDirectory.file("conformance/cases.binpb")
        inputs.dir(protovalidate).withPropertyName("protos")
        outputs.file(output).withPropertyName("output")
        executable = "protoc"
        argumentProviders.add {
            val testing = protovalidate.get().resolve("protovalidate-testing")
            listOf(
                "--proto_path=${protovalidate.get().resolve("protovalidate")}",
                "--proto_path=$testing",
                "--include_imports",
                "--descriptor_set_out=${output.get().asFile}",
            ) +
                fileTree(testing) { include("buf/validate/conformance/cases/**/*.proto") }
                    .map { it.relativeTo(testing).path }
                    .sorted()
        }
        doFirst {
            output
                .get()
                .asFile.parentFile
                .mkdirs()
        }
    }

// The tests' own protos, in src/test/proto.
val generateTestDescriptors =
    tasks.register<Exec>("generateTestDescriptors") {
        description = "Builds a FileDescriptorSet of the tests' protos."
        val protovalidate = providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto/protovalidate") }
        val protos = layout.projectDirectory.dir("src/test/proto")
        val output = layout.buildDirectory.file("test-descriptors/fixtures.binpb")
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

tasks.test {
    val conformance = generateConformanceDescriptors.map { it.outputs.files.singleFile }
    val fixtures = generateTestDescriptors.map { it.outputs.files.singleFile }
    inputs.file(conformance).withPropertyName("conformanceDescriptors")
    inputs.file(fixtures).withPropertyName("testDescriptors")
    jvmArgumentProviders.add {
        listOf("-Dprotovalidate.conformance=${conformance.get()}", "-Dprotovalidate.fixtures=${fixtures.get()}")
    }
}

// The runtime's tests check that its lite runtime agrees with cel-java's full runtime on rules that this
// compiles. The two halves can't share a classpath, so this writes the rules, messages and results to
// files that the runtime's tests read.
val generateRuntimeFixtures =
    tasks.register<JavaExec>("generateRuntimeFixtures") {
        description = "Writes compiled rules and messages for the runtime's tests."
        val output = layout.buildDirectory.dir("runtime-fixtures")
        val descriptors = generateConformanceDescriptors.map { it.outputs.files.singleFile }
        val fixtures = generateTestDescriptors.map { it.outputs.files.singleFile }
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass.set("zip.trev.llc.protovalidatejavalite.compiler.RuntimeFixturesKt")
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
        inputs.file(descriptors).withPropertyName("conformanceDescriptors")
        inputs.file(fixtures).withPropertyName("testDescriptors")
        outputs.dir(output).withPropertyName("output")
        argumentProviders.add { listOf(output.get().asFile.path, descriptors.get().path, fixtures.get().path) }
        doFirst { output.get().asFile.deleteRecursively() }
    }

configurations.consumable("runtimeFixtures")

artifacts {
    add("runtimeFixtures", generateRuntimeFixtures.map { it.outputs.files.singleFile })
}
