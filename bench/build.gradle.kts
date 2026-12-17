// The JVM sides of the benchmarks (see README.md): protovalidate-javalite on protobuf-javalite, and
// protovalidate-java on protobuf-java, which hold the same classes, so each is a source set of its own,
// run in a process of its own. harness is what they share: the timing, and the results' format. prepare
// compiles cel.tsv's expressions with cel-java, as the compiler compiles rules, for the javalite side,
// whose runtime has no CEL parser or checker.
import org.gradle.api.attributes.java.TargetJvmEnvironment

plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(25)
}

val harness: SourceSet = sourceSets.create("harness")
val javalite: SourceSet = sourceSets.create("javalite")
val protovalidateJava: SourceSet = sourceSets.create("protovalidateJava")
val prepare: SourceSet = sourceSets.create("prepare")

// protoc-gen-protovalidate-javalite, which writes the javalite side's rules class, as an app's build does.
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

dependencies {
    add(javalite.implementationConfigurationName, harness.output)
    add(javalite.implementationConfigurationName, project(":runtime"))
    add(javalite.implementationConfigurationName, "dev.cel:runtime-android:0.16.0")

    add(protovalidateJava.implementationConfigurationName, harness.output)
    add(protovalidateJava.implementationConfigurationName, "build.buf:protovalidate:1.4.0")
    add(protovalidateJava.implementationConfigurationName, "dev.cel:cel:0.16.0")

    // The cel-java that the compiler type-checks rules with.
    add(prepare.implementationConfigurationName, "dev.cel:cel:0.16.0")

    add(protocPlugin.name, project(":protoc-plugin"))
}

// The javalite side runs on Guava's Android flavour, as apps do.
listOf(javalite.compileClasspathConfigurationName, javalite.runtimeClasspathConfigurationName).forEach {
    configurations.named(it) {
        attributes.attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment.ANDROID),
        )
    }
}

val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
val protovalidate = providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto/protovalidate") }
val benchProtos = layout.projectDirectory.dir("proto")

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

/** A task that generates bench.proto's classes for [sourceSet] with protoc, with [options] the outputs, which the output directory is appended to. */
fun generateProto(
    sourceSet: SourceSet,
    vararg options: String,
    plugin: Boolean = false,
) = tasks.register<Exec>("generate${sourceSet.name.replaceFirstChar(Char::uppercase)}Proto") {
    description = "Generates bench.proto's classes for the ${sourceSet.name} side."
    val output = layout.buildDirectory.dir("generated/sources/proto/${sourceSet.name}/java")
    val launcher = pluginLauncher.map { it.outputs.files.singleFile }
    if (plugin) inputs.files(launcher).withPropertyName("plugin")
    inputs.dir(protovalidate).withPropertyName("protovalidate")
    inputs.dir(benchProtos).withPropertyName("protos")
    outputs.dir(output).withPropertyName("output")
    executable = "protoc"
    argumentProviders.add {
        val dir = output.get().asFile
        listOfNotNull(
            if (plugin) "--plugin=protoc-gen-protovalidate-javalite=${launcher.get()}" else null,
            if (plugin) "--protovalidate-javalite_out=$dir" else null,
            "--proto_path=${protovalidate.get()}",
            "--proto_path=${benchProtos.asFile}",
        ) + options.map { "$it$dir" } + "bench.proto"
    }
    doFirst {
        output.get().asFile.deleteRecursively()
        output.get().asFile.mkdirs()
    }
}

// The javalite side's protobuf-javalite classes and rules class, and the java side's protobuf-java classes,
// whose buf.validate classes are protovalidate-java's.
javalite.java.srcDir(generateProto(javalite, "--java_out=lite:", plugin = true))
protovalidateJava.java.srcDir(generateProto(protovalidateJava, "--java_out="))

// cel.tsv's expressions, type-checked by cel-java, as resources of the javalite side, which plans them.
val prepareCel =
    tasks.register<JavaExec>("prepareCel") {
        description = "Type-checks cel.tsv's expressions for the javalite side."
        classpath = prepare.runtimeClasspath
        mainClass.set("zip.trev.llc.protovalidatejavalite.bench.PrepareKt")
        val tsv = layout.projectDirectory.file("cel.tsv")
        val output = layout.buildDirectory.dir("generated/resources/cel")
        inputs.file(tsv).withPropertyName("tsv")
        outputs.dir(output).withPropertyName("output")
        argumentProviders.add {
            listOf(
                tsv.asFile.path,
                output
                    .get()
                    .asFile
                    .resolve("cel")
                    .path,
            )
        }
        doFirst { output.get().asFile.deleteRecursively() }
    }
javalite.resources.srcDir(prepareCel)

/** A jar of [sourceSet]'s classes, and the harness's. */
fun sideJar(sourceSet: SourceSet) =
    tasks.register<Jar>("${sourceSet.name}Jar") {
        description = "Assembles the ${sourceSet.name} side."
        archiveClassifier.set(sourceSet.name)
        from(sourceSet.output, harness.output)
    }

val sides =
    listOf(
        "javalite" to javalite,
        "java" to protovalidateJava,
    ).map { (name, sourceSet) -> Triple(name, sourceSet, sideJar(sourceSet)) }

// Each side's jars, in a directory of its own, which the Nix package runs each from.
val benchDist =
    tasks.register<Sync>("benchDist") {
        description = "Assembles each JVM side of the benchmarks with its dependencies."
        into(layout.buildDirectory.dir("bench"))
        for ((name, sourceSet, jar) in sides) {
            into(name) {
                from(jar)
                from(sourceSet.runtimeClasspath.filter { it.isFile })
            }
        }
    }
