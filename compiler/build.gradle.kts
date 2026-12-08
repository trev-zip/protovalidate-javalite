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
