"""Publish verified pilot installers using existing Git Credential Manager auth.

No token is written to disk, arguments, logs, or repository configuration.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import urllib.error
import urllib.parse
import urllib.request

REPOSITORY = "jorgeflores-cloudata/niduvia.family.cloudata.solutions"
VERSION_FILE = Path(__file__).resolve().parents[1] / "VERSION"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", default=f"v{VERSION_FILE.read_text(encoding='utf-8').strip()}")
    parser.add_argument("--name")
    parser.add_argument("--body-file", type=Path, required=True)
    parser.add_argument("files", type=Path, nargs="+")
    args = parser.parse_args()
    credentials = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n", capture_output=True, text=True,
                                 env={**os.environ, "GIT_TERMINAL_PROMPT": "0", "GCM_INTERACTIVE": "Never"})
    values = dict(line.split("=", 1) for line in credentials.stdout.splitlines() if "=" in line)
    token = values.get("password")
    if not token:
        raise SystemExit("GitHub authentication is required; no credentials were printed.")

    def call(url, method="GET", data=None, binary=False):
        headers = {"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28", "User-Agent": "Faro-release"}
        if data is not None:
            headers["Content-Type"] = "application/octet-stream" if binary else "application/json"
            if not binary:
                data = json.dumps(data).encode()
        try:
            with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=headers, method=method), timeout=180) as response:
                return json.load(response)
        except urllib.error.HTTPError as error:
            if error.code == 404:
                return None
            raise SystemExit(f"GitHub request failed ({error.code}); credentials omitted.")

    root = f"https://api.github.com/repos/{REPOSITORY}"
    release = call(root + "/releases/tags/" + urllib.parse.quote(args.tag))
    if release is None:
        name = args.name or f"Faro de Cloudata {args.tag.removeprefix('v')} · piloto familiar"
        release = call(root + "/releases", "POST", {"tag_name": args.tag, "target_commitish": "main", "name": name, "body": args.body_file.read_text(encoding="utf-8"), "draft": False, "prerelease": True})
    existing = {a["name"]: a for a in release.get("assets", [])}
    for path in args.files:
        data = path.read_bytes()
        digest = "sha256:" + hashlib.sha256(data).hexdigest()
        if path.name in existing:
            if existing[path.name].get("digest") == digest:
                continue
            raise SystemExit(f"An asset named {path.name} already exists; refusing to replace it silently.")
        upload = release["upload_url"].split("{")[0] + "?name=" + urllib.parse.quote(path.name)
        result = call(upload, "POST", data, binary=True)
        print(json.dumps({"asset": path.name, "bytes": result["size"]}))
    print(json.dumps({"release_url": release["html_url"], "prerelease": release["prerelease"]}))


if __name__ == "__main__":
    main()
