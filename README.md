# protovalidate-javalite

[![check](https://trev.zip/llc/protovalidate-javalite/actions/workflows/check.yaml/badge.svg?branch=main&logo=forgejo&logoColor=%23bac2de&label=check&labelColor=%23313244)](https://trev.zip/llc/protovalidate-javalite/actions?workflow=check.yaml)
[![vulnerable](https://trev.zip/llc/protovalidate-javalite/actions/workflows/vulnerable.yaml/badge.svg?branch=main&logo=forgejo&logoColor=%23bac2de&label=vulnerable&labelColor=%23313244)](https://trev.zip/llc/protovalidate-javalite/actions?workflow=vulnerable.yaml)
[![nixpkgs](https://shields.trev.zip/endpoint?url=https%3A%2F%2Fnix-shield.trev.zip%2Fbadge%3Furl%3Dhttps%253A%252F%252Ftrev.zip%252Fllc%252Fprotovalidate-javalite%252Fraw%252Fbranch%252Fmain%252Fflake.lock%26input%3Dnixpkgs&logoColor=%23bac2de&labelColor=%23313244&color=%235277C3)](https://nixos.org/)
[![kotlin](<https://shields.trev.zip/badge/dynamic/regex?url=https://trev.zip/llc/protovalidate-javalite/raw/branch/main/runtime/build.gradle.kts&search=release%5C.set%5C((.*)%5C)&replace=%3E%3D%241&logo=kotlin&logoColor=%23bac2de&label=jvm&labelColor=%23313244&color=%237F52FF>)](https://kotlinlang.org/docs/releases.html)
[![maven-central](https://shields.trev.zip/maven-central/v/zip.trev.llc/protovalidate-javalite-runtime?strategy=highestVersion&logo=apachemaven&logoColor=%23bac2de&labelColor=%23313244&color=%237F52FF)](https://central.sonatype.com/search?namespace=zip.trev.llc)

protovalidate for protobuf-javalite

> [!NOTE]
> protovalidate-javalite is before 1.0: a minor release may break its API or its compiled rules' format.

## using

Releases are published to Maven Central, and to the [Forgejo Maven registry](https://trev.zip/llc/-/packages?q=zip.trev.llc&type=maven) (`https://trev.zip/api/packages/llc/maven`), which also has the releases from before they went to Maven Central.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    // validates messages on Android, with protobuf-javalite
    implementation("zip.trev.llc:protovalidate-javalite-runtime:0.1.7")
}
```

The rules are compiled where code is generated, by `protoc-gen-protovalidate-javalite`. For each `.proto` file with message types, it writes a Java class, such as `UserValidationRules` for `user.proto`, in the file's Java package. Its `encoded()` returns the compiled rules of the file's message types, and of the types they contain, for the runtime. Rules that can't be compiled fail generation, unless the plugin is given the `allow_compilation_errors` parameter, which reports them when validating instead. It also warns, on stderr, about custom rules that compile but [are likely to fail when validating](#unsupported-in-custom-rules).

With [protobuf-gradle-plugin](https://github.com/google/protobuf-gradle-plugin), which runs the plugin's executable jar:

```kotlin
protobuf {
    plugins {
        create("protovalidate") {
            artifact = "zip.trev.llc:protovalidate-javalite-protoc-plugin:0.1.7:jdk17@jar"
        }
    }
    generateProtoTasks {
        all().configureEach {
            plugins {
                create("protovalidate")
            }
        }
    }
}
```

With [buf](https://buf.build), and the plugin on `PATH` (`nix profile install git+https://trev.zip/llc/protovalidate-javalite` puts it there):

```yaml
version: v2
plugins:
  - local: protoc-gen-protovalidate-javalite
    out: gen/java
```

The plugin runs on Java 17 or later. The plugin and the runtime come from the same release, as the runtime only reads the compiled rules' format of its own release.

`protovalidate-javalite-compiler` is the library the plugin runs, for generators that compile the rules themselves, on the JVM with protobuf-java. It compiles the rules of message types from a `FileDescriptorSet` that holds their files and those they import, as `protoc --include_imports` writes it:

```kotlin
dependencies {
    implementation("zip.trev.llc:protovalidate-javalite-compiler:0.1.7")
}
```

```kotlin
val compiler = RuleCompiler(FileDescriptorSet.parseFrom(descriptorSet))
val rules = compiler.compile(listOf("acme.user.v1.User")) // CompiledRules, of the types and those they contain
val encoded = rules.toByteArray() // what Validator.fromEncoded reads
```

A rule that can't be compiled doesn't fail `compile`: its type's `compilationError` says why, and the runtime throws a `CompilationError` for it. `compile` also takes a callback, which it calls with a `CompilationWarning` for each rule that selects a field from an `Any`.

The runtime checks a message against the rules of its type, which it finds by the message's class, as the plugin records the class protoc-gen-java generates for each type:

```kotlin
val validator = Validator.fromEncoded(listOf(UserValidationRules.encoded(), OrderValidationRules.encoded()))

try {
    validator.validate(user)
} catch (e: ValidationError) {
    e.violations // buf.validate.Violation: field path, rule path, rule ID, message and for_key
    e.toViolations() // buf.validate.Violations, for a status's details
} catch (e: CompilationError) {
    // the type's rules can't be used: they are wrong, or the type is unknown
} catch (e: RuntimeError) {
    // the message can't be decoded, a string that must be valid UTF-8 isn't, or a rule can't be evaluated
}
```

An encoded message is checked with its type's full name: `validator.validate("acme.user.v1.User", bytes)`. A `Validator` is thread-safe and meant to be shared. `validator.compile(User::class.java)`, or `compile(typeName)`, plans a type's rules ahead of time, and says whether it has any (`hasRules`). A type without rules is not decoded, apart from checking its strings for valid UTF-8.

The runtime supports Android API 24 (Android 7.0) and later. Below API 26, apps need [core library desugaring](https://developer.android.com/studio/write/java8-support#library-desugaring) for the `java.time` classes that it and cel-java use:

```kotlin
android {
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
```

The runtime's jar holds its rules for R8, which apps apply when they shrink it: they keep the fields of protobuf-javalite messages, which protobuf-javalite finds by name, and the names of their classes, which the runtime finds a message's rules by. Its methods declare the exceptions they throw, for Java callers.

### unsupported in custom rules

The standard rules all work, but custom CEL rules can't use everything that CEL has. These don't compile, so they fail generation:

- **building messages**, such as `this != User{name: 'root'}`. Compare the fields instead: `this.name != 'root'`
- **optional field selection**, such as `this.?name.orValue('') != 'root'`. Select the field, which has its default value when it is unset, and test whether it is set with `has(this.name)`
- **selecting a group**, or a message field with editions' `DELIMITED` encoding, such as `this.home.city != ''` or `has(this.home)` where `home` is one. Put the rule on the field itself, or in the group's message, where `this` is the group: `this.city != ''`

This compiles with a warning, but fails with a `RuntimeError` when a message is validated:

- **selecting the fields of a message that a `google.protobuf.Any` packs**, such as `this.name == 'x'` on an `Any` that packs a `User`. If the type is known, declare the field with it instead of `Any`. Packed well-known types work: `this <= duration('5s')` on an `Any` that packs a `Duration`, and `this.name == 'x'` on one that packs a `Struct`, which is warned about too, since the rule doesn't say what the `Any` packs

## design

- **compiled rules**: lite messages carry no descriptors, and cel-java's lite runtime has no CEL parser or checker, so the rules can't be read and compiled on the device as [protovalidate-swift](https://trev.zip/llc/protovalidate-swift) and [protovalidate-erlang](https://trev.zip/llc/protovalidate-erlang) compile them at runtime. `compiler` compiles them where code is generated, on the JVM with protobuf-java and cel-java, and `runtime` checks messages with what it wrote. The two hold the same classes, built for protobuf-java and for protobuf-javalite, so they never share a classpath
- **format**: [`compiled.proto`](proto/zip/trev/llc/protovalidatejavalite/compiled/compiled.proto)'s `CompiledRules`, a versioned protobuf message. For each message type it lists the message, oneof and field rules, and each CEL rule as a type-checked `cel.expr.CheckedExpr` whose only variables are `this` and `now`. It also lists the type's strings that must be valid UTF-8. Types refer to each other by index. The runtime rejects rules of another format version, so `compiler` and `runtime` come from the same release
- **shipping**: `runtime` takes an encoded `CompiledRules`, and doesn't care where it comes from. `protoc-gen-protovalidate-javalite` writes it into a Java class for each `.proto` file, which embeds it in string constants, and works with protobuf-gradle-plugin, `buf generate` and plain protoc. Generators such as TrevRPC's can call `compiler` directly
- **CEL**: `compiler` reads each rule's expression from the descriptors, as protovalidate-go does: the standard rules' from `validate.proto`'s predefined-rule options, and predefined rules' from their extensions'. It type-checks them with protovalidate's declarations, then folds the `rules` and `rule` variables into the rule values and evaluates whatever is then constant, pruning the conditionals and logical operators that that decides. That evaluates the standard rules' message templates, so their `format()` calls are gone, and it drops the rules that can then never fail, such as `gt`'s expressions for `lt` when no `lt` is set. For protovalidate's conformance cases, that leaves 678 of 1565 rules, and 18 calls to `format()`. `compiler` also turns `getField(x, 'f')` into the field selection `x.f`. `runtime` binds protovalidate's library functions (`isEmail`, `isIp`, `unique` and the rest), ported from protovalidate-java, and runs `format()` with cel-java's strings extension, which `runtime-android` doesn't publish, so its copy is vendored
- **evaluation**: the runtime follows a compiled type over the message's bytes, as protovalidate-swift's evaluator does. It indexes each message's fields in one pass, which the UTF-8 check and the rules share, so that each message is read once, decodes the ones a rule reads into CEL values (a duration or timestamp as its `java.time` value, a wrapper as the value it wraps, other messages and groups as their encoding), and runs each rule's CEL program on cel-java's lite runtime, with `this` the value and `now` the time of the validation. Violations come in field declaration order, with their field paths subscripted by list index or map key, and their rule paths, rule IDs and messages as protovalidate-java reports them. `required`, oneofs, defined enum values and `Any` type URLs follow protovalidate-go's evaluators. CEL sees a `google.protobuf.Struct` as a map, a `Value` as the JSON value it holds, a `ListValue` as a list, and an `Any` as the message it packs, as protovalidate-go's does: a well-known type as its CEL value, and any other message as its encoding, whose fields the lite runtime can't select by name, so a rule that reads them fails with a `RuntimeError`. `compiler` warns about rules that select a field from an `Any`, but doesn't fail them, as a packed `Struct`'s keys can be selected
- **regular expressions**: `pattern` rules and `matches()` run on [RE2J](https://github.com/google/re2j), which `runtime-android` depends on, so they have RE2's syntax and linear-time matching, as in protovalidate-java and protovalidate-go. The lite runtime compiles a constant pattern once rather than at every evaluation, and the well-known formats that protovalidate-java checks with regular expressions, such as `email`, use patterns compiled once
- **concurrency**: a `Validator` is thread-safe. It plans each type's rules once, the first time the type is compiled or validated, under a lock, and keeps the plan, whose CEL programs are immutable and shared. A validation keeps its state, the messages' field indexes and the violations it finds, to itself, so validations run in parallel without locking
- **native checks**: the standard rules whose expressions are those of `validate.proto` are checked natively by `runtime`, as protovalidate-swift checks them, instead of with CEL: `const`, `in` and `not_in`, numeric ranges and `finite`, string and bytes lengths, prefixes and substrings, the well-known string formats, the IP and UUID sizes of bytes, and the sizes and uniqueness of repeated and map fields. Each fails exactly when its expression gives a violation, with the message that `compiler` gets from the folded expression. A `validate.proto` whose rules differ is checked with CEL. Of the conformance cases' 678 rules, 427 are checked natively
- **conformance**: tested against [protovalidate](https://github.com/bufbuild/protovalidate)'s conformance suite by `nix flake check`, which runs `protovalidate-conformance --strict_message --strict_error` against `protovalidate-conformance-javalite`, and passes all 2886 of its cases. The executor, in [`conformance`](conformance), compiles each request's rules with `compiler` in one process, as an app's build would, and validates its cases with `runtime` in another, since the two can't share a classpath
- **android**: the [`android`](android) project checks the runtime as an Android app's build treats it, in `nix flake check`. [animal-sniffer](https://www.mojohaus.org/animal-sniffer/) checks that it and its dependencies only use the APIs of Android API 24 with core library desugaring, from [gummy-bears](https://github.com/open-toast/gummy-bears)' signatures, apart from Guava's and protobuf-javalite's references to `sun.misc`, which they only make where it is there, and the parts of the Kotlin standard library that need API 26. D8 dexes each jar for API 24, and fails on any warning. R8 shrinks a smoke-test app, whose rules classes `protoc-gen-protovalidate-javalite` generates, with the rules that the jars hold, and the app must still find each message's rules by its class and get the violations it expects. The validating half of the conformance executor, shrunk the same way, must pass the whole suite again. A size report compares the dex of the shrunk app with that of the app without its validation: the runtime adds about 520 KiB to it, most of which is cel-java's lite runtime and the standard library of CEL functions it registers
- **benchmarks**: [`bench`](bench) times the runtime beside protovalidate-java and protovalidate-go, on [protovalidate-erlang](https://trev.zip/llc/protovalidate-erlang)'s and protovalidate-swift's messages and expressions, on the JVM. On the benchmark host, validating takes about as long as protovalidate-java's validating of decoded messages for scalar fields, nested messages, custom rules and string formats, and a quarter as long for repeated and map fields. Compiling a type at runtime, which plans the rules that the build compiled, takes microseconds where protovalidate-java's takes milliseconds, and the lite runtime evaluates CEL in 0.6–0.8× of cel-java's time. [#15](https://trev.zip/llc/protovalidate-javalite/pulls/15) has the figures
- **encoded messages**: messages are read from their encoding, so that bytes and `MessageLite`s, which are encoded once, take the same path. CEL reads fields by number: `compiler` rewrites each field selection with cel-java's `SelectOptimizer`, which puts the field numbers and types in the expression, and the lite runtime selects them from the encoding without descriptors. The runtime reads the encoding that the optimizer writes, which changes between cel-java versions, so `compiler` and `runtime` use the same one. As in protovalidate-swift, every string that must be valid UTF-8 is checked, read by a rule or not, since protobuf's own runtimes refuse to parse a message where one isn't

## license

MIT. protovalidate's CEL functions and the IP and URI checks they use are copied from [protovalidate-java](https://github.com/bufbuild/protovalidate-java), and its CEL declarations ported from it, cel-java's strings extension is copied from [cel-java](https://github.com/google/cel-java), all under the [Apache 2.0 license](LICENSES/Apache-2.0.txt). They keep their copyright headers, which say what was changed, and the published jars hold both licenses in `META-INF`.

## contributing

see [CONTRIBUTING.md](CONTRIBUTING.md) for requirements and getting started
