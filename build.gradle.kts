import org.gradle.api.artifacts.dsl.LockMode
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.testing.Test

plugins {
    kotlin("jvm") version "2.5.0" apply false
}

group = "zip.trev.llc"
version = "0.0.1"

/**
 * protovalidate's protos, from the bufbuild/protovalidate flake input that the dev shell and the
 * Nix build put in PROTOVALIDATE.
 */
val protovalidateProtos =
    providers.environmentVariable("PROTOVALIDATE").map { file(it).resolve("proto/protovalidate") }

/** CEL's protos, from the google/cel-spec flake input that the dev shell and the Nix build put in CEL_SPEC. */
val celSpecProtos = providers.environmentVariable("CEL_SPEC").map { file(it).resolve("proto") }

/** The compiled rules' format, which the compiler writes and the runtime reads. */
val compiledProtos = layout.projectDirectory.dir("proto")

/**
 * protoc's java_out options for each subproject's buf.validate and compiled-rules classes: lite classes
 * for the runtime, which Android apps run on protobuf-javalite, and full classes for the compiler, which
 * reads the rules from descriptors.
 */
val javaOutOptions =
    mapOf(
        "compiler" to "",
        "runtime" to "lite",
    )

subprojects {
    group = rootProject.group
    version = rootProject.version

    dependencyLocking {
        lockAllConfigurations()
        lockMode = LockMode.STRICT
    }

    // The build only resolves some configurations, and STRICT locking fails on any without a lock.
    tasks.register("resolveAndLockAll") {
        description = "Resolves every configuration, so that --write-locks locks them all."
        notCompatibleWithConfigurationCache("Resolves configurations at execution time")
        doFirst {
            require(gradle.startParameter.isWriteDependencyLocks) { "$path must be run with --write-locks" }
        }
        doLast {
            configurations.filter { it.isCanBeResolved }.forEach { it.resolve() }
        }
    }

    pluginManager.withPlugin("java") {
        extensions.configure<BasePluginExtension> {
            archivesName.set("protovalidate-javalite-${project.name}")
        }
    }

    val options = javaOutOptions[project.name]
    if (options != null) {
        pluginManager.withPlugin("java") {
            // Generates the classes of buf/validate/validate.proto and of the compiled rules, into a source
            // directory of their own. cel-java's jars hold the classes of CEL's protos, which the compiled
            // rules import.
            val generateProto =
                tasks.register<Exec>("generateProto") {
                    description = "Generates the buf.validate and compiled-rules classes with protoc."
                    val protos = protovalidateProtos
                    val celProtos = celSpecProtos
                    val compiled = compiledProtos
                    val output = layout.buildDirectory.dir("generated/sources/proto/main/java")
                    inputs.dir(protos).withPropertyName("protos")
                    inputs.dir(celProtos).withPropertyName("celProtos")
                    inputs.dir(compiled).withPropertyName("compiledProtos")
                    inputs.property("javaOutOptions", options)
                    outputs.dir(output).withPropertyName("output")
                    executable = "protoc"
                    argumentProviders.add {
                        listOf(
                            "--proto_path=${protos.get()}",
                            "--proto_path=${celProtos.get()}",
                            "--proto_path=${compiled.asFile}",
                            "--java_out=$options:${output.get().asFile}",
                            "buf/validate/validate.proto",
                            "zip/trev/llc/protovalidatejavalite/compiled/compiled.proto",
                        )
                    }
                    doFirst {
                        val dir = output.get().asFile
                        dir.deleteRecursively()
                        dir.mkdirs()
                    }
                }
            extensions.configure<SourceSetContainer> {
                named("main") { java.srcDir(generateProto) }
            }
        }
    }

    pluginManager.withPlugin("maven-publish") {
        extensions.configure<PublishingExtension> {
            publications {
                create<MavenPublication>("maven") {
                    artifactId = "protovalidate-javalite-${project.name}"
                    from(components["java"])
                }
            }
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}
