# extensions

Video sources for CloudStream / Cloud3 and Aniyomi. First source: [AnimeBlkom](https://www.animeblkom.com/) (Arabic anime).

## Add to an app

| App | Add this URL |
|---|---|
| CloudStream, Cloud3 | `https://raw.githubusercontent.com/shamsosman1/extensions/main/repo.json` |
| Aniyomi (Settings → Browse → Extension repos) | `https://raw.githubusercontent.com/shamsosman1/extensions/builds/index.min.json` |
| Mihon 0.20.1+ (Arabic manga, see `mihon/README.md`) | `https://raw.githubusercontent.com/shamsosman1/extensions/builds/mihon/index.min.json` |

The repo must be public for these URLs to work.

## Layout

```
cloudstream/<Source>/        one CloudStream plugin per folder → <Source>.cs3
aniyomi/src/<lang>/<name>/   one Aniyomi extension per folder → signed APK
.github/workflows/build.yml  builds both on push to main, force-pushes the output to the `builds` branch
```

## Build locally

Needs JDK 17 and the Android SDK (`ANDROID_HOME`).

```sh
cd cloudstream && ./gradlew make        # AnimeBlkom/build/AnimeBlkom.cs3
cd aniyomi && ./gradlew assembleRelease # src/ar/animeblkom/build/outputs/apk/release/*.apk (debug-signed without a key)
```

On Windows, if Gradle fails with `Unable to establish loopback connection`, your `%TEMP%` path is the problem (for example a `~` short name). Set `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=<some plain folder>` first.

## Signing (Aniyomi)

CI needs these repository secrets, or it skips Aniyomi:

- `SIGNING_KEY`: the keystore, base64-encoded (`base64 -w0 signingkey.jks`)
- `ALIAS`, `KEY_STORE_PASSWORD`, `KEY_PASSWORD`

Keep the same key forever: Aniyomi refuses updates signed with a different one.
