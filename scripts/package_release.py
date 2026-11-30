"""Build a public download manifest from real, verified release artifacts."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--windows", type=Path)
    parser.add_argument("--windows-version")
    parser.add_argument("--android", type=Path)
    parser.add_argument("--android-version")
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
        version = args.windows_version if platform == "windows" else args.android_version
        match = re.search(r"(?<=-)\d+\.\d+\.\d+(?=-)", path.name)
        if version is None:
            if match is None:
                parser.error(f"Supply --{platform}-version for {path.name}")
            version = match.group()
        if not re.fullmatch(r"\d+\.\d+\.\d+", version) or (match and match.group() != version):
            parser.error(f"Version does not match {path.name}")
        if platform == "windows":
            suffix = ".exe"
            filename = f"Faro-Setup-{version}-win-x64{suffix}"
        else:
            suffix = ".apk"
            variant = "pilot" if signed else "unsigned"
            filename = f"Faro-{version}-android-{variant}{suffix}"
        if path.suffix.lower() != suffix:
            parser.error(f"Expected {suffix} for {platform}: {path.name}")
        destination = target / filename
        if destination.resolve() != path.resolve():
            shutil.copy2(path, destination)
        with destination.open("rb") as source:
            digest = hashlib.file_digest(source, "sha256").hexdigest()
        signing = "development-certificate" if signed else "unsigned"
        label = "Instalador sin firma Authenticode"
        if platform == "android":
            label = "APK piloto con certificado de desarrollo" if signed else "APK sin firma"
        artifacts.append({"platform": platform, "filename": destination.name, "version": version, "signed": signed, "sha256": digest,
                          "channel": "pilot", "signing": signing, "label": label})
    if not artifacts:
        raise SystemExit("No artifacts supplied; refusing an empty release")
    product_version = (ROOT / "VERSION").read_text(encoding="utf-8").strip()
    (target / "manifest.json").write_text(json.dumps({"version": product_version, "artifacts": artifacts}, indent=2) + "\n", encoding="utf-8")
    (target / "SHA256SUMS.txt").write_text("".join(f"{a['sha256']}  {a['filename']}\n" for a in artifacts), encoding="utf-8")
    print(json.dumps({"directory": str(target), "artifacts": artifacts}, indent=2))


if __name__ == "__main__":
    main()
