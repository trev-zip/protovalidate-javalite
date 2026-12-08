// protovalidate-conformance-javalite, the executor of protovalidate's conformance suite, which checks the
// compiler and the runtime together against it. The two hold the same classes, built for protobuf-java and
// for protobuf-javalite, so the executor runs them one after the other, in two processes: main compiles
// the request's rules with the compiler, and validate checks its cases with the runtime.
plugins {
    kotlin("jvm")
}

val validate: SourceSet = sourceSets.create("validate")

dependencies {
    implementation(project(":compiler"))
    "validateImplementation"(project(":runtime"))
}

kotlin {
    jvmToolchain(25)
}

val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }

// The executor: a script that runs the two steps, each on its own classpath.
val launcher =
    tasks.register("conformanceLauncher") {
        description = "Writes protovalidate-conformance-javalite, which runs the compiler and the runtime on the suite's requests."
        val compileClasspath = sourceSets.main.get().runtimeClasspath
        val validateClasspath = validate.runtimeClasspath
        val javaPath = java.map { it.executablePath.asFile.path }
        val output = layout.buildDirectory.file("conformance/protovalidate-conformance-javalite")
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

// protovalidate's conformance suite, run by its harness, protovalidate-conformance, which the dev shell and
// the Nix build put on PATH. The cases that fail for want of what isn't done yet are in expected_failures.yaml.
val conformance =
    tasks.register<Exec>("conformance") {
        description = "Runs protovalidate's conformance suite against the compiler and the runtime."
        group = "verification"
        val script = launcher.map { it.outputs.files.singleFile }
        val expectedFailures = layout.projectDirectory.file("expected_failures.yaml")
        inputs.files(script).withPropertyName("launcher")
        inputs.file(expectedFailures).withPropertyName("expectedFailures")
        executable = "protovalidate-conformance"
        argumentProviders.add {
            listOf(
                "--strict_message",
                "--strict_error",
                "--timeout",
                "600s",
                "--expected_failures",
                expectedFailures.asFile.path,
                script.get().path,
            )
        }
    }

tasks.check {
    dependsOn(conformance)
}
