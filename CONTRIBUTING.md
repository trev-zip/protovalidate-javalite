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

with [gradle](https://gradle.org/) and [ktlint](https://pinterest.github.io/ktlint/):

```sh
gradle test
ktlint
```

### build

```sh
nix build
```

with [gradle](https://gradle.org/):

```sh
gradle jar
```

### release

with [bumper](https://trev.zip/llc/bumper):

```sh
bumper
```

releases are automatically created for [significant](https://www.conventionalcommits.org/en/v1.0.0/#summary) changes
