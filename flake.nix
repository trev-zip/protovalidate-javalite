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
  };

  outputs =
    {
      self,
      trevpkgs,
      ...
    }:
    trevpkgs.libs.mkFlake (
      system: pkgs: {

        # nix develop [#...]
        devShells = {
          default = pkgs.mkShell {
            shellHook = pkgs.trev.shellhook.ref;
            packages = with pkgs; [
              # kotlin
              gradle_9
              jdk25
              trev.kotlin-lsp
              ktlint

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
            packages = with pkgs; [
              trev.flake-release
              gradle_9
              jdk25
            ];
          };

          update = pkgs.mkShell {
            packages = with pkgs; [
              gradle_9
              jdk25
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
            ];
            script = ''
              gradle jar test --write-locks
              update_script=$(nix build .#default.mitmCache.updateScript --no-link --print-out-paths)
              USE_BWRAP=0 "$update_script"
            '';
          };
        };

        # nix build [#...]
        packages = {
          default = pkgs.stdenv.mkDerivation (
            final: with pkgs.lib; {
              pname = "protovalidate-javalite";
              version = "0.0.1";

              src = fileset.toSource {
                root = ./.;
                fileset = fileset.unions [
                  ./build.gradle.kts
                  ./deps.json
                  ./gradle.lockfile
                  ./gradle.properties
                  ./settings.gradle.kts
                  ./LICENSE
                  ./src
                ];
              };

              nativeBuildInputs = with pkgs; [
                gradle_9
                jdk25
              ];

              mitmCache = pkgs.gradle_9.fetchDeps {
                pkg = final.finalPackage;
                data = ./deps.json;
              };
              __darwinAllowLocalNetworking = true;

              gradleBuildTask = "jar";
              gradleUpdateTask = "jar test";
              gradleCheckTask = "test";
              doCheck = true;

              installPhase = ''
                runHook preInstall

                mkdir -p "$out/share/java"
                cp build/libs/*.jar "$out/share/java"

                runHook postInstall
              '';

              meta = {
                description = "protovalidate for protobuf-javalite";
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
            ktlint
            nixfmt
            oxfmt
          ];
        };

        # nix flake check
        checks = pkgs.trev.libs.mkChecks {
          kotlin-lint = {
            root = ./.;
            filter = file: file.hasExt "kt" || file.hasExt "kts";
            packages = with pkgs; [
              ktlint
            ];
            script = ''
              ktlint --relative . "src/**/*.kt" "*.gradle.kts"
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
