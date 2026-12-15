# contributing

## requirements

- [nix](https://nixos.org/)

## getting started

```sh
nix develop
```

with [direnv](https://direnv.net/):

```sh
direnv allow
```

### dependencies

the build generates the `buf.validate` and compiled-rules classes with protoc, from [protovalidate](https://github.com/bufbuild/protovalidate) and [cel-spec](https://github.com/google/cel-spec), which the dev shell puts in `PROTOVALIDATE` and `CEL_SPEC`. after changing gradle dependencies, update `*/gradle.lockfile` and `deps.json`:

```sh
nix run .#update-deps
```

after changing the benchmarks' go dependencies (`bench/go/go.mod`) or updating the `protovalidate` input, whose conformance harness is a go module too, update `bench/go/go.sum` and the modules' `gomod2nix.toml`:

```sh
nix run .#update-go-deps
```

### format

```sh
nix fmt
```

with [ktlint](https://pinterest.github.io/ktlint/):

```sh
ktlint --format
```

### check

```sh
nix flake check
```

with [gradle](https://gradle.org/), [protoc](https://protobuf.dev/) and [ktlint](https://pinterest.github.io/ktlint/):

```sh
gradle check
ktlint
```

`gradle check` runs protovalidate's conformance suite with `protovalidate-conformance`, which the dev shell provides, once as it is and once with the runtime shrunk by R8. `gradle :conformance:conformance` runs only the suite. It also runs the `android` project's checks: `gradle :android:check` runs only them, and writes the size report to `android/build/reports/android/size.md`.

### bench

```sh
nix run .#bench -- -quick
```

runs the benchmarks of [`bench`](bench) quickly, to check that they run, as `nix flake check` does. [`bench/README.md`](bench/README.md) says what they measure, and how to run them on the benchmark host, where their figures mean something

### build

```sh
nix build
```

with [gradle](https://gradle.org/) and [protoc](https://protobuf.dev/):

```sh
gradle jar
```

### release

with [bumper](https://trev.zip/llc/bumper):

```sh
bumper
```

releases are automatically created for [significant](https://www.conventionalcommits.org/en/v1.0.0/#summary) changes (`feat`, `fix` and `perf`), with one version for the three artifacts, set in `build.gradle.kts` and `flake.nix`. bumper's tag (`v0.1.0`) triggers the release workflow, where [flake-release](https://trev.zip/llc/flake-release) builds the package and publishes `protovalidate-javalite-compiler`, `-runtime` and `-protoc-plugin` to the Forgejo Maven registry. until 1.0, breaking changes bump the minor version (see `bumper.toml`)
