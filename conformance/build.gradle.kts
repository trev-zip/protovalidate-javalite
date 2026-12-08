// protovalidate-conformance-javalite, the executor of protovalidate's conformance suite, which checks the
// compiler and the runtime together against it. The two hold the same classes, built for protobuf-java and
// for protobuf-javalite, so the executor runs them one after the other, in two processes: main compiles
// the request's rules with the compiler, and validate checks its cases with the runtime.
plugins {
    kotlin("jvm")
}

val validate: SourceSet = sourceSets.create("validate")

// The validating half as a jar with the runtime, which the android project shrinks with R8, and the shrunk
// jar, which the suite is run with again.
val validateJar =
    tasks.register<Jar>("validateJar") {
        description = "Assembles the validating half of the executor."
        archiveClassifier.set("validate")
        from(validate.output)
    }
configurations.consumable("validateElements") {
    extendsFrom(configurations[validate.implementationConfigurationName])
}
artifacts {
    add("validateElements", validateJar)
}
val shrunkValidate = configurations.dependencyScope("shrunkValidate")
val shrunkValidateFiles = configurations.resolvable("shrunkValidateFiles") { extendsFrom(shrunkValidate.get()) }

dependencies {
    implementation(project(":compiler"))
    "validateImplementation"(project(":runtime"))
    add(shrunkValidate.name, project(path = ":android", configuration = "shrunkConformanceValidate"))
}

kotlin {
    jvmToolchain(25)
}

val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }

/** A task that writes the executor: a script that runs the two steps, the second on [validateClasspath]. */
fun launcher(
    name: String,
    validateClasspath: FileCollection,
) = tasks.register(name) {
    description = "Writes protovalidate-conformance-javalite, which runs the compiler and the runtime on the suite's requests."
    val compileClasspath = sourceSets.main.get().runtimeClasspath
    val javaPath = java.map { it.executablePath.asFile.path }
    val output = layout.buildDirectory.file("conformance/$name/protovalidate-conformance-javalite")
    inputs.files(compileClasspath).withPropertyName("compileClasspath")
    inputs.files(validateClasspath).withPropertyName("validateClasspath")
    inputs.property("java", javaPath)
    outputs.file(output).withPropertyName("output")
    doLast {
        val script = output.get().asFile
        script.writeText(
            """
            |#!/bin/sh
            |set -e
            |dir=${'$'}(mktemp -d)
            |trap 'rm -rf "${'$'}dir"' EXIT
            |cat > "${'$'}dir/request"
            |"${javaPath.get()}" -cp '${compileClasspath.asPath}' zip.trev.llc.protovalidatejavalite.conformance.CompileKt "${'$'}dir/request" "${'$'}dir/rules"
            |"${javaPath.get()}" -cp '${validateClasspath.asPath}' zip.trev.llc.protovalidatejavalite.conformance.ValidateKt "${'$'}dir/request" "${'$'}dir/rules"
            |
            """.trimMargin(),
        )
        script.setExecutable(true)
    }
}

/**
 * A task that runs protovalidate's conformance suite with [launcher]'s executor, by its harness,
 * protovalidate-conformance, which the dev shell and the Nix build put on PATH. Every case must pass.
 */
fun conformance(
    name: String,
    summary: String,
    launcher: TaskProvider<Task>,
) = tasks.register<Exec>(name) {
    description = summary
    group = "verification"
    val script = launcher.map { it.outputs.files.singleFile }
    inputs.files(script).withPropertyName("launcher")
    executable = "protovalidate-conformance"
    argumentProviders.add {
        listOf(
            "--strict_message",
            "--strict_error",
            "--timeout",
            "600s",
            script.get().path,
        )
    }
}

val conformance =
    conformance(
        "conformance",
        "Runs protovalidate's conformance suite against the compiler and the runtime.",
        launcher("conformanceLauncher", validate.runtimeClasspath),
    )

// The suite again, with the runtime shrunk by R8 with its shrinker rules, as in an Android app.
val shrunkConformance =
    conformance(
        "shrunkConformance",
        "Runs protovalidate's conformance suite against the compiler and the runtime, shrunk by R8.",
        launcher("shrunkConformanceLauncher", shrunkValidateFiles.get()),
    )

tasks.check {
    dependsOn(conformance, shrunkConformance)
}
