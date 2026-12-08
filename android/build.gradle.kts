// Checks that the runtime works in Android apps, as their builds treat it: that it and its dependencies
// only use the Android APIs of the lowest API level it supports, that D8 dexes them, and that R8 shrinks them
// with the shrinker rules they hold, after which a smoke-test app and protovalidate's conformance suite still
// pass. It also reports their sizes. The main source set is the tools that do it, Tools.java, and the app
// source set is the smoke-test app.
import org.gradle.api.attributes.java.TargetJvmEnvironment

plugins {
    java
}

/**
 * The lowest Android API level that the runtime supports: 24, Android 7.0. Below 26, apps need core library
 * desugaring, for the `java.time` classes that cel-java and the runtime use.
 */
val minApi = 24

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

val app: SourceSet = sourceSets.create("app")

// The API signature of Android API 24, with the classes that core library desugaring adds.
val apiSignature = configurations.dependencyScope("apiSignature")
val apiSignatureFiles = configurations.resolvable("apiSignatureFiles") { extendsFrom(apiSignature.get()) }

// protoc-gen-protovalidate-javalite, which writes the smoke-test app's rules classes.
val protocPlugin = configurations.dependencyScope("protocPlugin")
val protocPluginClasspath =
    configurations.resolvable("protocPluginClasspath") {
        extendsFrom(protocPlugin.get())
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
            attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        }
    }

// The validating half of the conformance executor, with the runtime, which R8 shrinks for the suite.
val conformanceValidate = configurations.dependencyScope("conformanceValidate")
val conformanceValidateClasspath =
    configurations.resolvable("conformanceValidateClasspath") {
        extendsFrom(conformanceValidate.get())
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        }
    }

dependencies {
    implementation("com.android.tools:r8:9.5.34")
    implementation("org.codehaus.mojo:animal-sniffer:1.29.2")

    add(apiSignature.name, "com.toasttab.android:gummy-bears-api-24:0.16.0:coreLib2@signature")
    add(protocPlugin.name, project(":protoc-plugin"))
    add(conformanceValidate.name, project(path = ":conformance", configuration = "validateElements"))
    add(app.implementationConfigurationName, project(":runtime"))
}

// Resolve Guava's Android flavour, as the runtime's own tests do, so that the checks see what apps get.
configurations.configureEach {
    if (isCanBeResolved && name != protocPluginClasspath.name) {
        attributes.attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment.ANDROID),
        )
    }
}

// The app is dexed into Android apps, as the runtime is.
tasks.named<JavaCompile>(app.compileJavaTaskName) {
    options.release.set(8)
    // JDK 25 warns that Java 8 is obsolete.
    options.compilerArgs.add("-Xlint:-options")
}

/** The runtime's jar and those of its dependencies, as an app gets them. */
val appDependencies = configurations.named(app.runtimeClasspathConfigurationName)
val runtimeJar =
    appDependencies
        .get()
        .incoming
        .artifactView { componentFilter { it is ProjectComponentIdentifier } }
        .files
val dependencyJars =
    appDependencies
        .get()
        .incoming
        .artifactView { componentFilter { it !is ProjectComponentIdentifier } }
        .files

val tools = "zip.trev.llc.protovalidatejavalite.android.Tools"
val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }

// The plugin, as an executable that protoc runs.
val pluginLauncher =
    tasks.register("pluginLauncher") {
        description = "Writes a script that runs protoc-gen-protovalidate-javalite."
        val classpath = protocPluginClasspath.get()
        val javaPath = java.map { it.executablePath.asFile.path }
        val output = layout.buildDirectory.file("plugin/protoc-gen-protovalidate-javalite")
        inputs.files(classpath).withPropertyName("classpath")
        inputs.property("java", javaPath)
        outputs.file(output).withPropertyName("output")
        doLast {
            val script = output.get().asFile
            script.writeText(
                """
                |#!/bin/sh
                |exec "${javaPath.get()}" -cp '${classpath.asPath}' zip.trev.llc.protovalidatejavalite.plugin.MainKt "${'$'}@"
                |
                """.trimMargin(),
            )
            script.setExecutable(true)
        }
    }

// The smoke-test app's message and rules classes, as an app's build generates them.
val generateAppProto =
    tasks.register<Exec>("generateAppProto") {
        description = "Generates the smoke-test app's protobuf-javalite and rules classes."
        val plugin = pluginLauncher.map { it.outputs.files.singleFile }
        val protovalidate = providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto/protovalidate") }
        val protos = layout.projectDirectory.dir("src/app/proto")
        val output = layout.buildDirectory.dir("generated/sources/proto/app/java")
        inputs.files(plugin).withPropertyName("plugin")
        inputs.dir(protovalidate).withPropertyName("protovalidate")
        inputs.dir(protos).withPropertyName("protos")
        outputs.dir(output).withPropertyName("output")
        executable = "protoc"
        argumentProviders.add {
            listOf(
                "--plugin=protoc-gen-protovalidate-javalite=${plugin.get()}",
                "--proto_path=${protovalidate.get()}",
                "--proto_path=${protos.asFile}",
                "--java_out=lite:${output.get().asFile}",
                "--protovalidate-javalite_out=${output.get().asFile}",
                "smoke/v1/smoke.proto",
            )
        }
        doFirst {
            output.get().asFile.deleteRecursively()
            output.get().asFile.mkdirs()
        }
    }

app.java.srcDir(generateAppProto)

val appJar =
    tasks.register<Jar>("appJar") {
        description = "Assembles the smoke-test app."
        archiveClassifier.set("app")
        from(app.output)
    }

// The runtime and its dependencies must only use the Android APIs of API 24, with core library desugaring.
// The Kotlin standard library's kotlin.io.path is an API of java.nio.file, which apps can only call from API
// 26, and its kotlin.internal.jdk8 is only loaded where the APIs it calls are there.
val uncheckedClasses = listOf("kotlin/io/path/", "kotlin/internal/jdk8/")

val checkAndroidApi =
    tasks.register<JavaExec>("checkAndroidApi") {
        description = "Checks that the runtime and its dependencies only use the Android APIs of API level $minApi."
        group = "verification"
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set(tools)
        val signature = apiSignatureFiles.get()
        val marker = layout.buildDirectory.file("android/api-checked")
        inputs.files(signature).withPropertyName("signature")
        inputs.files(runtimeJar).withPropertyName("runtimeJar")
        inputs.files(dependencyJars).withPropertyName("dependencyJars")
        inputs.property("uncheckedClasses", uncheckedClasses)
        outputs.file(marker).withPropertyName("marker")
        argumentProviders.add {
            listOf("api", signature.singleFile.path) + runtimeJar.map { it.path } + "--dependencies" + dependencyJars.map { it.path } +
                "--unchecked" + uncheckedClasses
        }
        doLast { marker.get().asFile.writeText("checked\n") }
    }

// D8 dexes each jar for API 24, as an app's build does, and fails on any warning.
val dexRuntime =
    tasks.register<JavaExec>("dexRuntime") {
        description = "Dexes the runtime and its dependencies with D8 for API level $minApi."
        group = "verification"
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set(tools)
        val output = layout.buildDirectory.dir("android/dex")
        inputs.files(runtimeJar).withPropertyName("runtimeJar")
        inputs.files(dependencyJars).withPropertyName("dependencyJars")
        outputs.dir(output).withPropertyName("output")
        argumentProviders.add {
            listOf("dex", "$minApi", output.get().asFile.path) + (runtimeJar + dependencyJars).map { it.path }
        }
        doFirst { output.get().asFile.deleteRecursively() }
    }

/**
 * A task that shrinks [program] with R8, keeping [keep]'s main method and applying the shrinker rules
 * that the jars hold, into [output]: class files to run on the JVM, or dex for API 24.
 */
fun shrink(
    name: String,
    summary: String,
    dex: Boolean,
    keep: String,
    program: FileCollection,
    output: String,
) = tasks.register<JavaExec>(name) {
    description = summary
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set(tools)
    val file = layout.buildDirectory.file("android/$output")
    inputs.files(program).withPropertyName("program")
    outputs.file(file).withPropertyName("output")
    argumentProviders.add {
        listOf("r8", if (dex) "dex" else "classfile", "$minApi", keep, file.get().asFile.path) + program.map { it.path }
    }
}

val appProgram = files(appJar) + runtimeJar + dependencyJars

val shrinkApp =
    shrink(
        "shrinkApp",
        "Shrinks the smoke-test app with R8, into class files.",
        dex = false,
        keep = "zip.trev.llc.protovalidatejavalite.android.smoke.SmokeApp",
        program = appProgram,
        output = "app/smoke.jar",
    )

// The shrunk app must still validate as the runtime does.
val smokeTest =
    tasks.register<JavaExec>("smokeTest") {
        description = "Runs the smoke-test app, shrunk by R8."
        group = "verification"
        val jar = shrinkApp.map { it.outputs.files.singleFile }
        val marker = layout.buildDirectory.file("android/smoke-tested")
        inputs.files(jar).withPropertyName("app")
        outputs.file(marker).withPropertyName("marker")
        classpath(jar)
        mainClass.set("zip.trev.llc.protovalidatejavalite.android.smoke.SmokeApp")
        doLast { marker.get().asFile.writeText("passed\n") }
    }

val dexApp =
    shrink(
        "dexApp",
        "Shrinks the smoke-test app with R8, into dex for API level $minApi.",
        dex = true,
        keep = "zip.trev.llc.protovalidatejavalite.android.smoke.SmokeApp",
        program = appProgram,
        output = "app/smoke.dex.zip",
    )

val dexBaseline =
    shrink(
        "dexBaseline",
        "Shrinks the smoke-test app without its validation with R8, into dex for API level $minApi.",
        dex = true,
        keep = "zip.trev.llc.protovalidatejavalite.android.smoke.BaselineApp",
        program = appProgram,
        output = "app/baseline.dex.zip",
    )

// The validating half of the conformance executor, shrunk by R8, which the conformance project runs the
// suite with, to check that the shrinker rules keep everything that any rule needs.
val shrinkConformance =
    shrink(
        "shrinkConformance",
        "Shrinks the validating half of the conformance executor with R8, into class files.",
        dex = false,
        keep = "zip.trev.llc.protovalidatejavalite.conformance.ValidateKt",
        program = conformanceValidateClasspath.get(),
        output = "conformance/validate.jar",
    )

configurations.consumable("shrunkConformanceValidate")

artifacts {
    add("shrunkConformanceValidate", shrinkConformance.map { it.outputs.files.singleFile })
}

val sizeReport =
    tasks.register<JavaExec>("sizeReport") {
        description = "Reports the sizes of the runtime, its dependencies, and what they add to an app."
        group = "verification"
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set(tools)
        val dex = dexRuntime.map { it.outputs.files.singleFile }
        val appDex = dexApp.map { it.outputs.files.singleFile }
        val baselineDex = dexBaseline.map { it.outputs.files.singleFile }
        val output = layout.buildDirectory.file("reports/android/size.md")
        inputs.files(dex).withPropertyName("dex")
        inputs.files(appDex).withPropertyName("appDex")
        inputs.files(baselineDex).withPropertyName("baselineDex")
        outputs.file(output).withPropertyName("output")
        argumentProviders.add {
            listOf(
                "report",
                output.get().asFile.path,
                runtimeJar.singleFile.path,
                dex.get().path,
                appDex.get().path,
                baselineDex.get().path,
            ) +
                dependencyJars.map { it.path }
        }
    }

tasks.check {
    dependsOn(checkAndroidApi, dexRuntime, smokeTest, sizeReport)
}
