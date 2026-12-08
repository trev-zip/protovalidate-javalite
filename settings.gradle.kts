rootProject.name = "protovalidate-javalite"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

// compiler runs on the JVM with protobuf-java when code is generated: it reads the buf.validate rules
// from descriptors and type-checks them. runtime runs on Android with protobuf-javalite: it evaluates
// what compiler produced. protoc-plugin is protoc-gen-protovalidate-javalite, which runs compiler on the
// files protoc generates code for, and embeds its output in Java classes.
include("compiler", "conformance", "protoc-plugin", "runtime")
