# The benchmarks of protovalidate-javalite and CEL's lite runtime, beside protovalidate-java and
# cel-java, and protovalidate-go and cel-go, on the same messages and expressions (see README.md):
# `bench' runs the three and compares them.
{
  lib,
  jdk25_headless,
  makeWrapper,
  protobuf,
  protoc-gen-go,
  runCommand,
  symlinkJoin,
  trev,
  writeShellApplication,
  protovalidate-javalite,
  # protovalidate's source, for buf/validate/validate.proto
  protovalidateSrc,
}:
let
  validateProtos = "${protovalidateSrc}/proto/protovalidate";

  # The messages' Go code, which buf/validate's is protovalidate-go's dependency's, written to
  # go/gen of the benchmarks' directory, the argument. go/gen isn't in the repository, so the
  # update-go-deps app writes it too, as go mod tidy and gomod2nix read the packages' imports.
  generate = writeShellApplication {
    name = "protovalidate-bench-go-generate";
    runtimeInputs = [
      protobuf
      protoc-gen-go
    ];
    text = ''
      protoc -I "$1/proto" -I ${validateProtos} --go_out="$1/go" \
        --go_opt=module=trev.zip/llc/protovalidate-javalite/bench \
        --go_opt='Mbench.proto=trev.zip/llc/protovalidate-javalite/bench/gen/bench/v1;benchv1' \
        --go_opt=Mbuf/validate/validate.proto=buf.build/gen/go/bufbuild/protovalidate/protocolbuffers/go/buf/validate \
        "$1/proto/bench.proto"
    '';
  };

  # protovalidate-go and cel-go's side, which also writes the messages. Its dependencies are
  # go/gomod2nix.toml's, which the update-go-deps app writes.
  go = trev.libs.mkGoModule {
    pname = "protovalidate-bench-go";
    version = "0";

    src = lib.fileset.toSource {
      root = ./.;
      fileset = lib.fileset.unions [
        ./go
        ./proto
      ];
    };
    modRoot = "go";
    modules = ./go/gomod2nix.toml;

    postPatch = ''
      ${lib.getExe generate} .
    '';

    meta.mainProgram = "bench-go";
  };

  # What the sides read: the messages' encodings, and the CEL expressions.
  data = runCommand "protovalidate-bench-data" { } ''
    ${lib.getExe go} cases $out
    cp ${./cel.tsv} $out/cel.tsv
  '';

  # The JVM sides, each with its jars: bench/build.gradle.kts's benchDist, built by the package's
  # Gradle build. Each runs on one processor, with the serial collector, as the Go side runs on one
  # thread, and a heap of a fixed size, which doesn't grow while a benchmark runs.
  jvm = protovalidate-javalite.overrideAttrs (old: {
    pname = "protovalidate-bench-jvm";
    gradleBuildTask = ":bench:benchDist";
    doCheck = false;
    nativeBuildInputs = old.nativeBuildInputs ++ [ makeWrapper ];
    installPhase = ''
      runHook preInstall

      mkdir -p "$out/share"
      cp -r bench/build/bench "$out/share/protovalidate-bench"
      for side in javalite:JavaLiteKt java:JavaKt; do
        name=''${side%%:*}
        makeWrapper ${lib.getExe jdk25_headless} "$out/bin/protovalidate-bench-$name" \
          --add-flags "-XX:ActiveProcessorCount=1 -XX:+UseSerialGC -Xms1g -Xmx1g -XX:+AlwaysPreTouch" \
          --add-flags "-cp '$out/share/protovalidate-bench/$name/*'" \
          --add-flags "zip.trev.llc.protovalidatejavalite.bench.''${side#*:}"
      done

      runHook postInstall
    '';
    meta = old.meta // {
      mainProgram = "protovalidate-bench-javalite";
    };
  });

  # The sides on the benchmarks' data, with the options of the JVM sides' and go/main.go's run.
  benchJavalite = writeShellApplication {
    name = "bench-javalite";
    text = ''
      exec ${jvm}/bin/protovalidate-bench-javalite "$@" ${data}
    '';
  };
  benchJava = writeShellApplication {
    name = "bench-java";
    text = ''
      exec ${jvm}/bin/protovalidate-bench-java "$@" ${data}
    '';
  };
  benchGo = writeShellApplication {
    name = "bench-go";
    text = ''
      GOMAXPROCS=1 exec ${lib.getExe go} run "$@" ${data}
    '';
  };

  # The three sides, compared.
  bench = writeShellApplication {
    name = "bench";
    runtimeInputs = [
      benchJavalite
      benchJava
      benchGo
    ];
    text = ''
      usage() {
        echo "usage: bench [-quick] [-filter RE]" >&2
        exit 2
      }
      args=()
      while [ $# -gt 0 ]; do
        case "$1" in
          -quick) args+=("$1"); shift ;;
          -filter) [ $# -ge 2 ] || usage; args+=("$1" "$2"); shift 2 ;;
          *) usage ;;
        esac
      done

      results=$(mktemp -d)
      trap 'rm -rf "$results"' EXIT
      bench-javalite "''${args[@]}" > "$results/javalite.tsv"
      bench-java "''${args[@]}" > "$results/java.tsv"
      bench-go "''${args[@]}" > "$results/go.tsv"
      # in Go's order of the benchmarks, with JavaLite's cel_plan, which only it runs, last
      ${lib.getExe go} compare "$results/go.tsv" "$results/java.tsv" "$results/javalite.tsv"
    '';
  };
in
symlinkJoin {
  name = "protovalidate-bench";
  paths = [
    bench
    benchJavalite
    benchJava
    benchGo
  ];
  passthru = {
    inherit
      data
      generate
      go
      jvm
      ;
  };
  meta.mainProgram = "bench";
}
