# Mihon extensions (Arabic)

Built from [keiyoushi/extensions-source](https://github.com/keiyoushi/extensions-source) (Apache-2.0, see `LICENSE`):
the build system (`gradle/`, `core/`, `compiler/`, `lint-rules/`, `common/`), the themes in `lib-multisrc/`, the
libraries in `lib/` and every Arabic source in `src/ar/`, copied at the commit in `UPSTREAM_COMMIT`.

Added here (not in keiyoushi):
- `src/ar/mangarabi`: MangaRabi (mangarabi.com), written for this repo.

Needs Mihon 0.20.1 or newer (extension lib 1.6). Add this repo in Mihon:
`https://raw.githubusercontent.com/shamsosman1/extensions/builds/mihon/index.min.json`

Build: JDK 25, `./gradlew assembleRelease` (one module: `./gradlew :src:ar:teamx:assembleRelease`).
