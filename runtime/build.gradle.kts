import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

// The compiler's fixtures, which the tests check the lite runtime against.
val compilerFixtures = configurations.dependencyScope("compilerFixtures")
val compilerFixturesFiles = configurations.resolvable("compilerFixturesFiles") { extendsFrom(compilerFixtures.get()) }

dependencies {
    add(compilerFixtures.name, project(path = ":compiler", configuration = "runtimeFixtures"))
    // The buf.validate classes, such as Violation, extend protobuf-javalite's.
    api("com.google.protobuf:protobuf-javalite:4.37.0")
    // CEL's lite runtime, which evaluates checked expressions without descriptors.
    implementation("dev.cel:runtime-android:0.16.0")

    testImplementation(kotlin("test"))
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

// Android's D8 dexes the runtime into apps, so it targets Java 8, as cel-java and protobuf-javalite do.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
    // JDK 25 warns that Java 8 is obsolete.
    options.compilerArgs.add("-Xlint:-options")
}

kotlin {
    jvmToolchain(25)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        freeCompilerArgs.add("-Xjdk-release=8")
    }
}

// Resolve Guava's Android flavour, which cel-java's runtime-android depends on alongside the JRE one, so
// that the tests run on the classes Android apps get.
configurations.configureEach {
    if (isCanBeResolved) {
        attributes.attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment.ANDROID),
        )
    }
}

// protobuf-java holds the same classes as protobuf-javalite, so an app that got it through the runtime
// would fail to build, or run lite messages on the full runtime. The test classpaths are checked too, so
// that the tests run on protobuf-javalite alone.
val checkLite =
    tasks.register("checkLite") {
        description = "Fails if the runtime's dependencies pull in protobuf-java."
        group = "verification"
        val graphs =
            listOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath")
                .associateWith {
                    configurations
                        .getByName(it)
                        .incoming.resolutionResult.rootComponent
                }
        doLast {
            val found =
                graphs.flatMap { (name, root) ->
                    val seen = mutableSetOf<ResolvedComponentResult>()
                    val queue = ArrayDeque(listOf(root.get()))
                    buildList {
                        while (queue.isNotEmpty()) {
                            val component = queue.removeFirst()
                            if (!seen.add(component)) continue
                            val id = component.moduleVersion
                            if (id?.group == "com.google.protobuf" && id.name == "protobuf-java") {
                                add("$name: $id")
                            }
                            component.dependencies
                                .filterIsInstance<ResolvedDependencyResult>()
                                .forEach { queue.add(it.selected) }
                        }
                    }
                }
            if (found.isNotEmpty()) {
                throw GradleException("the runtime must not depend on protobuf-java:\n${found.joinToString("\n")}")
            }
        }
    }

tasks.check {
    dependsOn(checkLite)
}

tasks.test {
    val fixtures = compilerFixturesFiles.get()
    inputs.files(fixtures).withPropertyName("fixtures")
    jvmArgumentProviders.add { listOf("-Dprotovalidate.fixtures=${fixtures.singleFile}") }
}

// protobuf-javalite classes of the compiler's test protos, which the tests validate as an app would, finding
// their types by their classes.
val generateTestProto =
    tasks.register<Exec>("generateTestProto") {
        description = "Generates protobuf-javalite classes of the compiler's test protos."
        val protovalidate = providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto/protovalidate") }
        val protos = rootProject.layout.projectDirectory.dir("compiler/src/test/proto")
        val output = layout.buildDirectory.dir("generated/sources/proto/test/java")
        inputs.dir(protovalidate).withPropertyName("protovalidate")
        inputs.dir(protos).withPropertyName("protos")
        outputs.dir(output).withPropertyName("output")
        executable = "protoc"
        argumentProviders.add {
            listOf(
                "--proto_path=${protovalidate.get()}",
                "--proto_path=${protos.asFile}",
                "--java_out=lite:${output.get().asFile}",
            ) + fileTree(protos) { include("**/*.proto") }.map { it.relativeTo(protos.asFile).path }.sorted()
        }
        doFirst {
            output.get().asFile.deleteRecursively()
            output.get().asFile.mkdirs()
        }
    }

sourceSets.test {
    java.srcDir(generateTestProto)
}
