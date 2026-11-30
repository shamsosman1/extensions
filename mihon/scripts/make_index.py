# Builds the Mihon 0.20.1+ repo (index.pb + index.json + repo.json) from the keiyoushi build output.
# Usage: make_index.py <mihon dir> <out dir> <signing key sha256>
# Simplified from keiyoushi's publish-repo.py (Apache-2.0): files live on our `builds` branch, not in releases.
import gzip
import json
import shutil
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import index_pb2  # noqa: E402
from google.protobuf import json_format  # noqa: E402

src, out, fingerprint = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]
BASE = "https://raw.githubusercontent.com/shamsosman1/extensions/builds/mihon"
(out / "apk").mkdir(parents=True, exist_ok=True)
(out / "icon").mkdir(exist_ok=True)

exts = []
for info_file in sorted(src.glob("src/*/*/build/keiyoushi-source-info.json")):
    info = json.loads(info_file.read_text(encoding="utf-8"))
    build = info_file.parent
    apk = next((build / "outputs/apk/release").glob("*.apk"))
    jar = next((build / "outputs/jar/release").glob("*.jar"))
    shutil.copy(apk, out / "apk")
    shutil.copy(jar, out / "apk")
    icon = build.parent / "res/mipmap-xhdpi/ic_launcher.png"
    if not icon.exists() and info.get("theme"):
        icon = src / "lib-multisrc" / info["theme"] / "res/mipmap-xhdpi/ic_launcher.png"
    if not icon.exists():
        icon = src / "core/src/main/res/mipmap-xhdpi/ic_launcher.png"
    pkg = info["packageName"]
    shutil.copy(icon, out / "icon" / f"{pkg}.png")
    exts.append(index_pb2.Extension(
        name=info["name"],
        packageName=pkg,
        resources=index_pb2.Resources(
            apkUrl=f"{BASE}/apk/{apk.name}",
            jarUrl=f"{BASE}/apk/{jar.name}",
            iconUrl=f"{BASE}/icon/{pkg}.png",
        ),
        extensionLib=info["extensionLib"],
        versionCode=info["versionCode"],
        versionName=info["versionName"],
        contentWarning=info["contentWarning"],
        sources=[index_pb2.Source(
            id=int(s["id"]), name=s["name"], language=s["lang"],
            homeUrl=s["baseUrl"], mirrorUrls=s.get("mirrorUrls", []),
        ) for s in info["sources"]],
    ))

assert exts, "no keiyoushi-source-info.json found: run assembleRelease first"
exts.sort(key=lambda e: e.packageName)
index = index_pb2.Index(
    name="shamsosman1 (Arabic)",
    badgeLabel="AR",
    signingKey=fingerprint,
    contact=index_pb2.Contact(website="https://github.com/shamsosman1/extensions"),
    extensionList=index_pb2.ExtensionList(extensions=exts),
)
(out / "index.json").write_text(json_format.MessageToJson(index, preserving_proto_field_name=True), encoding="utf-8")
(out / "index.pb").write_bytes(gzip.compress(index.SerializeToString(deterministic=True), mtime=0))
# Users add the repo by this URL; Mihon 0.20.1+ then reads repo.json's index_v2. Old apps get an empty list.
(out / "index.min.json").write_text("[]", encoding="utf-8")
(out / "repo.json").write_text(json.dumps({
    "index_v2": f"{BASE}/index.pb",
    "meta": {"name": "shamsosman1 (Arabic)", "website": "https://github.com/shamsosman1/extensions",
             "signingKeyFingerprint": fingerprint},
}, indent=2), encoding="utf-8")
print(f"{len(exts)} extensions")
