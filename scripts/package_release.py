"""Build a public download manifest from real, verified release artifacts."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--windows", type=Path)
    parser.add_argument("--windows-version", default="1.0.0")
    parser.add_argument("--android", type=Path)
    parser.add_argument("--android-signed", action="store_true")
    args = parser.parse_args()
    target = ROOT / "artifacts" / "public"
    target.mkdir(parents=True, exist_ok=True)
    artifacts = []
    for platform, path, signed in [("windows", args.windows, False), ("android", args.android, args.android_signed)]:
        if path is None:
            continue
        if not path.is_file():
            raise SystemExit(f"Missing {platform} artifact: {path}")
        destination = target / path.name
        if destination.resolve() != path.resolve():
            shutil.copy2(path, destination)
        with destination.open("rb") as source:
            digest = hashlib.file_digest(source, "sha256").hexdigest()
        version = args.windows_version if platform == "windows" else "1.0.0"
        artifacts.append({"platform": platform, "filename": destination.name, "version": version, "signed": signed, "sha256": digest,
                          "channel": "pilot", "signing": "development-certificate" if platform == "android" else "unsigned",
                          "label": "APK piloto con certificado de desarrollo" if platform == "android" else "Instalador sin firma Authenticode"})
    if not artifacts:
        raise SystemExit("No artifacts supplied; refusing an empty release")
    (target / "manifest.json").write_text(json.dumps({"version": "1.0.0", "artifacts": artifacts}, indent=2) + "\n", encoding="utf-8")
    (target / "SHA256SUMS.txt").write_text("".join(f"{a['sha256']}  {a['filename']}\n" for a in artifacts), encoding="utf-8")
    print(json.dumps({"directory": str(target), "artifacts": artifacts}, indent=2))


if __name__ == "__main__":
    main()
