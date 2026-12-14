# bench

benchmarks of protovalidate-javalite and [cel-java](https://github.com/google/cel-java)'s lite runtime, beside [protovalidate-java](https://github.com/bufbuild/protovalidate-java) and cel-java, and [protovalidate-go](https://github.com/bufbuild/protovalidate-go) and [cel-go](https://github.com/google/cel-go), on the same messages and expressions as [protovalidate-erlang's](https://trev.zip/llc/protovalidate-erlang/src/branch/main/bench) and [protovalidate-swift's](https://trev.zip/llc/protovalidate-swift/src/branch/main/bench), so that they compare directly

```sh
nix run .#bench                    # the three sides, compared in a Markdown table
nix run .#bench -- -quick          # a few short samples of each, to check that they run
nix run .#bench -- -filter validate/
```

on the benchmark host, copy the build there (with `--no-check-sigs` when it was built locally rather than substituted) and run it on a core of its own:

```sh
bench=$(nix build --no-link --print-out-paths .#bench)
nix copy -s --no-check-sigs --to ssh-ng://bench "$bench"
ssh bench "bench-run -- $bench/bin/bench"
```

## what is measured

- `new`: a validator. protovalidate-javalite's (`Validator.fromEncoded`) decodes the compiled rules of `bench.proto`, which its generated rules class (`BenchValidationRules`) holds, and indexes their types. protovalidate-java's and protovalidate-go's take no descriptors, reading their runtimes' generated types as they need them, so their time is only making their CEL environments, and the three are not like for like
- `compile/TYPE`: compiling a message type's rules. protovalidate-javalite's are compiled where its code is generated, by `protoc-gen-protovalidate-javalite`, so its time is what is left at runtime: planning the type's rules on CEL's lite runtime, and those of the types it holds. A validator compiles each type once, so the three sides' times are making a validator and compiling the type with it (`buildWithDescriptors`, `WithMessageDescriptors`), less making one without, clamped at zero. protovalidate-javalite's validator is made of the compiled rules already decoded (`Validator(rules)`), whose decoding `new` times, so that it doesn't hide the planning
- `validate/CASE`: validating a message, valid or not, of a shape of rules ([`proto/bench.proto`](proto/bench.proto)): standard rules on scalars, nested messages, repeated and map fields, custom CEL rules, well-known string formats, and no rules. `validate/no_rules` is what `validate` costs a type without rules, which `hasRules` tells a caller it can skip: it checks only that the message's strings are valid UTF-8
  - protovalidate-javalite validates the message's encoding (`JavaLite`), decoding what the rules read, and a decoded protobuf-javalite message, found by its class (`JavaLite, message`), which it encodes to validate
  - protovalidate-java and protovalidate-go are timed validating the decoded message (`Java`, `Go`), decoding and validating it (`Java, decoding`, `Go, decoding`, which the ratios compare with), and validating it with the standard rules evaluated as CEL rather than natively (`Java, CEL rules`, `Go, CEL rules`)
  - all three check the common standard rules natively, and the rest as CEL
- `cel_compile/NAME`, `cel_plan/NAME`, `cel_eval/NAME`: compiling (parsing, checking and planning) and evaluating the expressions of [`cel.tsv`](cel.tsv). CEL's lite runtime has no parser or checker: the build type-checks the expressions with cel-java, as `protoc-gen-protovalidate-javalite` type-checks rules, so protovalidate-javalite's side has no `cel_compile`, and times planning them instead (`cel_plan`). cel-java runs them on its planner runtime, as protovalidate-java does, and the lite runtime is set up as protovalidate-javalite sets it up. None of the three optimizes them

each side runs on one thread: the Go side with `GOMAXPROCS=1`, and the JVM sides with `-XX:ActiveProcessorCount=1 -XX:+UseSerialGC`, which size the JIT's and the collector's threads for one processor, and a fixed 1 GiB heap. a benchmark is calibrated to 20 ms samples, of which it takes 25, and its median time per operation is shown. on the JVM, each benchmark first warms up, so that the JIT has compiled what it runs: it runs for half a second, and then until five 100 ms windows in a row are no more than 2% faster than the fastest before them, for up to 10 seconds. the baseline that a JVM side's `compile` is measured against is measured just before it, warmed up too. and before each benchmark, a JVM side collects the garbage that the ones before it left the comparison fails, marking the result with `!`, when the sides disagree on what they check (whether a message is valid and how many violations it has, or what an expression gives), or when protovalidate-javalite has no result for a benchmark that it should run. the messages are what Go makes of [`go/cases.go`](go/cases.go), which every side reads from their encodings

these are JVM figures, on JDK 25's HotSpot. Android runs protovalidate-javalite on ART, whose JIT and ahead-of-time compilation differ, so they say how it compares with protovalidate-java and protovalidate-go, not how fast it is on a phone

## the sides

`bench-javalite`, `bench-java` and `bench-go` run one side each, writing a line per benchmark: its name, the implementation, the median and fastest times in nanoseconds, and what it checks

```sh
bench-javalite -filter 'validate/scalars'
```

to see where a JVM side's time goes, run it with a filter under a profiler, such as [async-profiler](https://github.com/async-profiler/async-profiler), on the benchmark host

## files

- [`proto/bench.proto`](proto/bench.proto): the messages and their rules
- [`go/cases.go`](go/cases.go): the messages validated, valid or not
- [`cel.tsv`](cel.tsv): the CEL expressions, and the variables they're evaluated with
- [`src`](src): the JVM sides, the Gradle project `bench`: `javalite` and `protovalidateJava` are the two sides, which hold the same classes, built for protobuf-javalite and protobuf-java, so each runs in a process of its own, `harness` is what they share, and `prepare` type-checks `cel.tsv`'s expressions for the javalite side
- [`go`](go): the Go side, which writes the messages and compares the results
- [`default.nix`](default.nix): the `bench` package. its Go module's dependencies are `go/gomod2nix.toml`'s: after changing `go/go.mod`, update `go/go.sum` and `go/gomod2nix.toml` with `nix run .#update-go-deps`

`proto/bench.proto`, `cel.tsv` and `go/cases.go` are protovalidate-erlang's and protovalidate-swift's: change them there too, so that the results still compare
