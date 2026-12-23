import org.gradle.api.artifacts.dsl.LockMode
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.testing.Test
import org.jetbrains.dokka.gradle.DokkaExtension

plugins {
    kotlin("jvm") version "2.5.0" apply false
    // the javadoc jars that Maven Central requires, from the libraries' Kotlin API
    id("org.jetbrains.dokka") version "2.3.1" apply false
}

group = "zip.trev.llc"
version = "0.2.0"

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

/** What each published artifact is, for its POM. */
val descriptions =
    mapOf(
        "compiler" to "Compiles buf.validate rules where code is generated, for protovalidate-javalite's runtime",
        "runtime" to "protovalidate for protobuf-javalite: checks messages against their compiled buf.validate rules",
        "protoc-plugin" to "protoc-gen-protovalidate-javalite, which compiles each .proto file's buf.validate rules into a Java class",
    )

/**
 * protovalidate-javalite's license, and the Apache 2.0 license of the code it copies from protovalidate-java and
 * cel-java, and ports from protovalidate-java, which the published jars hold in META-INF.
 */
val licenseFiles = files("LICENSE", "LICENSES/Apache-2.0.txt")

/** The published artifacts that are programs rather than libraries, whose javadoc jars only link to the README. */
val programs = setOf("protoc-plugin")

/**
 * The javadoc jar's page for a program. It links to the README of the release's own tag, so a published
 * version keeps pointing at its own docs.
 */
fun programJavadoc(
    artifactId: String,
    version: String,
) = """
    <!doctype html>
    <title>$artifactId</title>
    <p>$artifactId is a program, not a library. See
    <a href="https://trev.zip/llc/protovalidate-javalite/src/tag/v$version/README.md">its README</a>.</p>
    """.trimIndent()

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
        val artifactName = "protovalidate-javalite-${project.name}"
        extensions.configure<JavaPluginExtension> {
            withSourcesJar()
        }
        tasks.withType<Jar>().configureEach {
            from(licenseFiles) {
                into("META-INF")
                rename("Apache-2.0.txt", "LICENSE-Apache-2.0.txt")
            }
        }

        // Maven Central requires a javadoc jar beside each jar. The libraries' API is Kotlin, which javadoc
        // can't read, so Dokka documents it.
        val documented = project.name !in programs
        if (documented) {
            pluginManager.apply("org.jetbrains.dokka")
            extensions.configure<DokkaExtension> {
                moduleName.set(artifactName)
                dokkaSourceSets.configureEach {
                    // The Nix build has no network for the JDK's and the standard library's package lists.
                    enableJdkDocumentationLink.set(false)
                    enableKotlinStdLibDocumentationLink.set(false)
                    // protoc's buf.validate and compiled-rules classes, which protobuf documents.
                    suppressedFiles.from(layout.buildDirectory.dir("generated/sources/proto"))
                }
            }
        }
        val javadocJar =
            tasks.register<Jar>("javadocJar") {
                description = "Assembles the javadoc jar that Maven Central requires."
                archiveClassifier.set("javadoc")
                if (documented) {
                    from(tasks.named("dokkaGeneratePublicationHtml"))
                } else {
                    from(resources.text.fromString(programJavadoc(artifactName, project.version.toString()))) {
                        rename { "index.html" }
                    }
                }
            }

        extensions.configure<PublishingExtension> {
            publications {
                create<MavenPublication>("maven") {
                    artifactId = artifactName
                    from(components["java"])
                    artifact(javadocJar)
                    pom {
                        name.set("protovalidate-javalite-${project.name}")
                        description.set(descriptions.getValue(project.name))
                        url.set("https://trev.zip/llc/protovalidate-javalite")
                        licenses {
                            license {
                                name.set("MIT")
                                url.set("https://trev.zip/llc/protovalidate-javalite/src/branch/main/LICENSE")
                            }
                            license {
                                name.set("Apache-2.0")
                                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                                comments.set("the code copied from protovalidate-java and cel-java, and ported from protovalidate-java")
                            }
                        }
                        developers {
                            developer {
                                id.set("trev")
                                name.set("Trev")
                                email.set("me@trev.xyz")
                                url.set("https://trev.xyz")
                            }
                        }
                        scm {
                            url.set("https://trev.zip/llc/protovalidate-javalite")
                            connection.set("scm:git:https://trev.zip/llc/protovalidate-javalite.git")
                            developerConnection.set("scm:git:https://trev.zip/llc/protovalidate-javalite.git")
                        }
                    }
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
