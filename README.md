# extensions

Arabic sources for CloudStream / Cloud3, Aniyomi (anime) and Mihon (manga).

## Add to an app

| App | Add this URL |
|---|---|
| CloudStream, Cloud3 | `https://raw.githubusercontent.com/shamsosman1/extensions/main/repo.json` |
| Aniyomi (Settings → Browse → Extension repos) | `https://raw.githubusercontent.com/shamsosman1/extensions/builds/index.min.json` |
| Mihon 0.20.1+ (see `mihon/README.md`) | `https://raw.githubusercontent.com/shamsosman1/extensions/builds/mihon/index.min.json` |

## Layout

```
cloudstream/<Source>/        CloudStream plugins → <Source>.cs3
aniyomi/src/<lang>/<name>/   Aniyomi extensions → signed APK
mihon/                       Mihon extensions (keiyoushi build, see mihon/README.md)
.github/workflows/build.yml  builds everything on push to main and publishes it to the `builds` branch
```

## Build locally

```sh
cd cloudstream && ./gradlew make           # JDK 17
cd aniyomi && ./gradlew assembleRelease    # JDK 17+, debug-signed without a key
cd mihon && ./gradlew assembleRelease      # JDK 25
```

All need the Android SDK (`ANDROID_HOME` or `local.properties`).

## Signing

CI signs Aniyomi and Mihon extensions with one key from these repository secrets: `SIGNING_KEY` (base64 keystore),
`ALIAS`, `KEY_STORE_PASSWORD`, `KEY_PASSWORD`. Keep the same key: the apps refuse updates signed with another one.
