#!/usr/bin/env python3
"""Write the Aniyomi repo files (index.min.json, repo.json, apk/, icon/) into the builds folder.

Usage: make_index.py <aniyomi_dir> <out_dir> <signing_key_sha256>
Run after `./gradlew assembleRelease` in <aniyomi_dir>.
"""
import glob
import hashlib
import json
import os
import re
import shutil
import sys

REPO = "https://github.com/shamsosman1/extensions"


def source_id(name: str, lang: str, version_id: int = 1) -> int:
    # Same formula as AnimeHttpSource.id: first 8 bytes of md5("name/lang/versionId"), sign bit cleared.
    digest = hashlib.md5(f"{name.lower()}/{lang}/{version_id}".encode()).digest()
    return int.from_bytes(digest[:8], "big") & 0x7FFF_FFFF_FFFF_FFFF


def field(text: str, key: str, path: str) -> str:
    m = re.search(rf"{key} = '?([^'\n]+)'?", text)
    if not m:
        sys.exit(f"{path}: missing {key}")
    return m.group(1).strip()


def main() -> None:
    root, out, fingerprint = sys.argv[1:4]
    if not re.fullmatch(r"[0-9a-f]{64}", fingerprint):
        sys.exit(f"bad signing key fingerprint: {fingerprint!r}")

    common = os.path.join(root, "common.gradle")
    with open(common, encoding="utf-8") as f:
        lib = field(f.read(), "def extLib", common)

    os.makedirs(os.path.join(out, "apk"), exist_ok=True)
    os.makedirs(os.path.join(out, "icon"), exist_ok=True)
    entries = []
    for gradle in sorted(glob.glob(os.path.join(root, "src", "*", "*", "build.gradle"))):
        ext_dir = os.path.dirname(gradle)
        lang, folder = os.path.basename(os.path.dirname(ext_dir)), os.path.basename(ext_dir)
        with open(gradle, encoding="utf-8") as f:
            text = f.read()
        name = field(text, "extName", gradle)
        code = int(field(text, "extVersionCode", gradle))
        module = f"{lang}.{folder}"
        version = f"{lib}.{code}"
        pkg = f"eu.kanade.tachiyomi.animeextension.{module}"
        apk = f"aniyomi-{module}-v{version}.apk"

        # AGP names the file <archivesName>-release.apk; a missing file fails the build here.
        shutil.copyfile(
            os.path.join(ext_dir, "build", "outputs", "apk", "release", f"aniyomi-{module}-v{version}-release.apk"),
            os.path.join(out, "apk", apk),
        )
        shutil.copyfile(
            os.path.join(ext_dir, "src", "main", "res", "mipmap-xhdpi", "ic_launcher.png"),
            os.path.join(out, "icon", f"{pkg}.png"),
        )
        entries.append({
            "name": f"Aniyomi: {name}",
            "pkg": pkg,
            "apk": apk,
            "lang": lang,
            "code": code,
            "version": version,
            "nsfw": 0,  # shortcut: every extension so far is SFW; read it from the manifest once one isn't.
            "sources": [{"name": name, "lang": lang, "id": str(source_id(name, lang)), "baseUrl": ""}],
        })

    with open(os.path.join(out, "index.min.json"), "w", encoding="utf-8") as f:
        json.dump(entries, f, ensure_ascii=False, separators=(",", ":"))
    with open(os.path.join(out, "repo.json"), "w", encoding="utf-8") as f:
        json.dump({"meta": {
            "name": "shamsosman1 extensions",
            "shortName": "shams",
            "website": REPO,
            "signingKeyFingerprint": fingerprint,
        }}, f, separators=(",", ":"))
    print(f"index.min.json: {len(entries)} extension(s)")


if __name__ == "__main__":
    main()
