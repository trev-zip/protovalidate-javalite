{
  description = "protovalidate for protobuf-javalite";

  nixConfig = {
    extra-substituters = [
      "https://nix.trev.zip"
    ];
    extra-trusted-public-keys = [
      "trev:I39N/EsnHkvfmsbx8RUW+ia5dOzojTQNCTzKYij1chU="
    ];
  };

  inputs = {
    systems.url = "github:spotdemo4/systems";
    nixpkgs.url = "github:nixos/nixpkgs/nixpkgs-unstable";
    trevpkgs = {
      url = "github:spotdemo4/trevpkgs";
      inputs.systems.follows = "systems";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    # for the Go modules' dependencies: bench/go's and protovalidate's conformance harness's
    gomod2nix = {
      url = "github:nix-community/gomod2nix";
      inputs.nixpkgs.follows = "nixpkgs";
      inputs.flake-utils.inputs.systems.follows = "systems";
    };
    # protovalidate's rules, whose buf.validate classes the build generates
    protovalidate = {
      url = "github:bufbuild/protovalidate";
      flake = false;
    };
    # CEL's protos, for the cel.expr.CheckedExpr that compiled rules hold
    cel-spec = {
      url = "github:google/cel-spec";
      flake = false;
    };
  };

  outputs =
    {
      self,
      trevpkgs,
      gomod2nix,
      protovalidate,
      cel-spec,
      ...
    }:
    trevpkgs.libs.mkFlake (
      system: pkgs: {

        # nix develop [#...]
        devShells = {
          default = pkgs.mkShell {
            shellHook = pkgs.trev.shellhook.ref;
            # generateProto reads buf/validate/validate.proto and cel/expr/checked.proto from here
            env = {
              PROTOVALIDATE = "${protovalidate}";
              CEL_SPEC = "${cel-spec}";
            };
            packages = with pkgs; [
              # kotlin
              gradle_9
              jdk25
              trev.kotlin-lsp
              ktlint

              # protobuf, for the buf.validate classes
              protobuf
              # protovalidate's conformance harness, which gradle check runs
              self.packages.${system}.protovalidate-conformance

              vscode-json-languageserver # json
              yaml-language-server # yaml
              tombi # toml
              oxfmt # format

              # nix
              nixd
              nixfmt

              # util
              treefmt
              trev.bumper
            ];
          };

          bump = pkgs.mkShell {
            packages = with pkgs; [
              trev.bumper
            ];
          };

          release = pkgs.mkShell {
            env = {
              PROTOVALIDATE = "${protovalidate}";
              CEL_SPEC = "${cel-spec}";
            };
            packages = with pkgs; [
              trev.flake-release
              gradle_9
              jdk25
              protobuf
            ];
          };

          update = pkgs.mkShell {
            env = {
              PROTOVALIDATE = "${protovalidate}";
              CEL_SPEC = "${cel-spec}";
            };
            packages = with pkgs; [
              gradle_9
              jdk25
              protobuf
              trev.renovate
            ];
          };

          vulnerable = pkgs.mkShell {
            packages = with pkgs; [
              osv-scanner # kotlin
              flake-checker # nix
              zizmor # actions
            ];
          };
        };

        # nix run [#...]
        apps = pkgs.trev.libs.mkApps {
          update-deps = {
            packages = with pkgs; [
              gradle_9
              jdk25
              protobuf
            ];
            script = ''
              export PROTOVALIDATE=${protovalidate}
              export CEL_SPEC=${cel-spec}
              # the conformance suite resolves nothing that check doesn't
              gradle jar executableJar javadocJar check :bench:benchDist resolveAndLockAll --write-locks -x :conformance:conformance -x :conformance:shrunkConformance
              update_script=$(nix build .#default.mitmCache.updateScript --no-link --print-out-paths)
              USE_BWRAP=0 "$update_script"
            '';
          };

          # The Go modules' dependencies, after Renovate updates bench/go/go.mod or the protovalidate
          # input: bench/go's go.sum and gomod2nix.toml, and the conformance harness's
          # gomod2nix.toml, from the tools module of the protovalidate input in flake.lock.
          update-go-deps = {
            packages = with pkgs; [
              trev.go
              gomod2nix.packages.${system}.default
            ];
            script = ''
              export GOTOOLCHAIN=local
              tools=$(mktemp -d)
              # the messages' Go code, which isn't in the repository, but which go mod tidy and
              # gomod2nix read the imports of
              trap 'rm -rf bench/go/gen "$tools"' EXIT
              ${pkgs.lib.getExe self.packages.${system}.bench.generate} bench
              (
                cd bench/go
                go mod tidy
                gomod2nix generate --with-deps
              )

              # gomod2nix writes beside go.mod unless told otherwise, so the read-only module is copied
              cp -R ${protovalidate}/tools/. "$tools"
              chmod -R u+w "$tools"
              GOWORK=off gomod2nix generate --with-deps --dir "$tools" --outdir conformance/harness
            '';
          };
        };

        # nix build [#...]
        packages = {
          # protovalidate's conformance harness, which runs the conformance executor
          # (conformance/) against every case
          protovalidate-conformance = pkgs.callPackage ./conformance/harness {
            protovalidateSrc = protovalidate;
          };

          # nix run .#bench: the benchmarks, beside protovalidate-java and protovalidate-go's
          bench = pkgs.callPackage ./bench {
            protovalidate-javalite = self.packages.${system}.default;
            protovalidateSrc = protovalidate;
          };

          default = pkgs.stdenv.mkDerivation (
            final: with pkgs.lib; {
              pname = "protovalidate-javalite";
              version = "0.2.0";

              src = fileset.toSource {
                root = ./.;
                fileset = fileset.unions [
                  ./build.gradle.kts
                  ./deps.json
                  ./gradle.properties
                  ./settings.gradle.kts
                  ./LICENSE
                  ./android
                  # the benchmarks' JVM sides, which bench/default.nix builds
                  ./bench/build.gradle.kts
                  ./bench/cel.tsv
                  ./bench/gradle.lockfile
                  ./bench/proto
                  ./bench/src
                  ./compiler
                  # the conformance harness is a package of its own
                  (fileset.difference ./conformance ./conformance/harness)
                  ./proto
                  ./protoc-plugin
                  ./runtime
                ];
              };

              nativeBuildInputs = with pkgs; [
                gradle_9
                jdk25
                protobuf
                makeWrapper
                # gradle check runs protovalidate's conformance suite with it
                self.packages.${system}.protovalidate-conformance
              ];

              env = {
                PROTOVALIDATE = "${protovalidate}";
                CEL_SPEC = "${cel-spec}";
              };

              mitmCache = pkgs.gradle_9.fetchDeps {
                pkg = final.finalPackage;
                data = ./deps.json;
              };
              __darwinAllowLocalNetworking = true;

              # javadocJar runs Dokka, so that the javadoc jars Maven Central requires build offline too
              gradleBuildTask = "jar executableJar javadocJar";
              # the benchmarks' JVM sides, which bench/default.nix builds with these dependencies too
              gradleUpdateTask = "jar executableJar javadocJar check :bench:benchDist -x :conformance:conformance -x :conformance:shrunkConformance";
              gradleCheckTask = "check";
              doCheck = true;

              installPhase = ''
                runHook preInstall

                mkdir -p "$out/share/java"
                # not the javadoc jars, which are only for Maven Central
                for jar in compiler/build/libs/*.jar protoc-plugin/build/libs/*.jar runtime/build/libs/*.jar; do
                  [[ $jar == *-javadoc.jar ]] || cp "$jar" "$out/share/java"
                done

                # protoc and buf run the plugin from PATH
                makeWrapper ${pkgs.jdk25_headless}/bin/java "$out/bin/protoc-gen-protovalidate-javalite" \
                  --add-flags "-jar $out/share/java/protovalidate-javalite-protoc-plugin-${final.version}-jdk17.jar"

                runHook postInstall
              '';

              meta = {
                description = "protovalidate for protobuf-javalite";
                mainProgram = "protoc-gen-protovalidate-javalite";
                license = licenses.mit;
                platforms = pkgs.jdk25.meta.platforms;
                homepage = "https://trev.zip/llc/protovalidate-javalite";
                changelog = "https://trev.zip/llc/protovalidate-javalite/releases/tag/v${final.version}";
                sourceProvenance = with sourceTypes; [
                  fromSource
                  binaryBytecode
                ];
                maintainers = [ maintainers.spotdemo4 ];
              };
            }
          );
        };

        # nix fmt
        formatter = pkgs.treefmt.withConfig {
          configFile = ./treefmt.toml;
          runtimeInputs = with pkgs; [
            buf
            go
            ktlint
            nixfmt
            oxfmt
          ];
        };

        # nix flake check
        checks = pkgs.trev.libs.mkChecks {
          bench = pkgs.trev.libs.callChecks ./bench { inherit self; };

          kotlin-lint = {
            root = ./.;
            filter = file: file.hasExt "kt" || file.hasExt "kts";
            packages = with pkgs; [
              ktlint
            ];
            script = ''
              ktlint --relative . "**/src/**/*.kt" "**/*.gradle.kts"
            '';
          };

          nix = {
            root = ./.;
            filter = file: file.hasExt "nix";
            packages = with pkgs; [
              nixfmt
            ];
            script = ''
              nixfmt --check "$file"
            '';
          };

          actions-fj = {
            root = ./.forgejo/workflows;
            filter = file: file.hasExt "yaml";
            packages = with pkgs; [
              forgejo-runner
              zizmor
            ];
            script = ''
              forgejo-runner validate --workflow --path "$file"
              zizmor --offline "$file"
            '';
          };

          renovate-fj = {
            root = ./.forgejo;
            files = ./.forgejo/renovate.jsonc;
            packages = with pkgs; [
              trev.renovate
            ];
            script = ''
              renovate-config-validator renovate.jsonc
            '';
          };

          config = {
            root = ./.;
            filter =
              file:
              file.hasExt "json"
              || file.hasExt "jsonc"
              || file.hasExt "yaml"
              || file.hasExt "toml"
              || file.hasExt "md";
            packages = with pkgs; [
              oxfmt
            ];
            script = ''
              oxfmt --check
            '';
          };
        };
      }
    );
}
