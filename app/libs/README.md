# libbox.aar goes here

Rahgozar does **not** ship the sing-box core in this repository. You (or CI) build it
once and drop the resulting `libbox.aar` in this folder:

```bash
./scripts/build-libbox.sh          # produces app/libs/libbox.aar
```

or download the artifact named `libbox` from the GitHub Actions run of this repository.

Without this file the Gradle build fails with unresolved `io.nekohasekai.libbox.*`
references — that is expected.

The core is [sing-box](https://github.com/SagerNet/sing-box) (GPL-3.0-or-later), built
with `go run ./cmd/internal/build_libbox -target android` and the sagernet gomobile fork.
