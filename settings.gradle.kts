rootProject.name = "protovalidate-javalite"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        // D8 and R8, which the android project dexes and shrinks the runtime with, as apps do.
        exclusiveContent {
            forRepository { google() }
            filter { includeGroup("com.android.tools") }
        }
    }
}

// compiler runs on the JVM with protobuf-java when code is generated: it reads the buf.validate rules
// from descriptors and type-checks them. runtime runs on Android with protobuf-javalite: it evaluates
// what compiler produced. protoc-plugin is protoc-gen-protovalidate-javalite, which runs compiler on the
// files protoc generates code for, and embeds its output in Java classes. android checks that runtime works
// in Android apps: on their API level, dexed, and shrunk by R8. bench is the JVM sides of the benchmarks.
include("android", "bench", "compiler", "conformance", "protoc-plugin", "runtime")
