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

// The runtime's tests check that its lite runtime agrees with cel-java's full runtime on rules that this
// compiles. The two halves can't share a classpath, so this writes the rules, messages and results to
// files that the runtime's tests read.
val generateRuntimeFixtures =
    tasks.register<JavaExec>("generateRuntimeFixtures") {
        description = "Writes compiled rules and messages for the runtime's tests."
        val output = layout.buildDirectory.dir("runtime-fixtures")
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass.set("zip.trev.llc.protovalidatejavalite.compiler.RuntimeFixturesKt")
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
        outputs.dir(output).withPropertyName("output")
        argumentProviders.add { listOf(output.get().asFile.path) }
        doFirst { output.get().asFile.deleteRecursively() }
    }

configurations.consumable("runtimeFixtures")

artifacts {
    add("runtimeFixtures", generateRuntimeFixtures.map { it.outputs.files.singleFile })
}
