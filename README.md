# protovalidate-javalite

[![check](https://trev.zip/llc/protovalidate-javalite/actions/workflows/check.yaml/badge.svg?branch=main&logo=forgejo&logoColor=%23bac2de&label=check&labelColor=%23313244)](https://trev.zip/llc/protovalidate-javalite/actions?workflow=check.yaml)
[![vulnerable](https://trev.zip/llc/protovalidate-javalite/actions/workflows/vulnerable.yaml/badge.svg?branch=main&logo=forgejo&logoColor=%23bac2de&label=vulnerable&labelColor=%23313244)](https://trev.zip/llc/protovalidate-javalite/actions?workflow=vulnerable.yaml)
[![nixpkgs](https://shields.trev.zip/endpoint?url=https%3A%2F%2Fnix-shield.trev.zip%2Fbadge%3Furl%3Dhttps%253A%252F%252Ftrev.zip%252Fllc%252Fprotovalidate-javalite%252Fraw%252Fbranch%252Fmain%252Fflake.lock%26input%3Dnixpkgs&logoColor=%23bac2de&labelColor=%23313244&color=%235277C3)](https://nixos.org/)
[![kotlin](<https://shields.trev.zip/badge/dynamic/regex?url=https://trev.zip/llc/protovalidate-javalite/raw/branch/main/build.gradle.kts&search=jvmToolchain%5C((.*)%5C)&replace=%3E%3D%241&logo=kotlin&logoColor=%23bac2de&label=jvm&labelColor=%23313244&color=%237F52FF>)](https://kotlinlang.org/docs/releases.html)

protovalidate for protobuf-javalite

## using

```kotlin
repositories {
    maven("https://trev.zip/api/packages/llc/maven")
}

dependencies {
    implementation("zip.trev.llc:protovalidate-javalite:latest.release")
}
```

## contributing

see [CONTRIBUTING.md](CONTRIBUTING.md) for requirements and getting started
