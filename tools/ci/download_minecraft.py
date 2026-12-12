#!/usr/bin/env python3
"""Download the pinned Minecraft version into the official-launcher layout.

Used by the resource build: horizon-prepare imports from a normal game directory
(versions/, libraries/, assets/).  Nothing here is bundled in the APK.
"""
import hashlib
import json
import os
import sys
import urllib.request
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
LOCK = os.path.join(ROOT, "horizon", "research-lock.json")


def fetch(url, dest, sha1=None, retries=3):
    if os.path.isfile(dest) and (sha1 is None or sha1_of(dest) == sha1):
        return
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    for attempt in range(retries):
        try:
            with urllib.request.urlopen(url, timeout=120) as response, open(dest, "wb") as out:
                while True:
                    chunk = response.read(1 << 20)
                    if not chunk:
                        break
                    out.write(chunk)
            if sha1 and sha1_of(dest) != sha1:
                raise RuntimeError(f"checksum mismatch: {url}")
            return
        except Exception:
            if attempt + 1 == retries:
                raise
            if os.path.exists(dest):
                os.remove(dest)


def sha1_of(path):
    digest = hashlib.sha1()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main():
    dest = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else "/tmp/minecraft")
    with open(LOCK, encoding="utf-8") as f:
        lock = json.load(f)["minecraft"]
    version = lock["version"]
    manifest_url = (
        f"https://piston-meta.mojang.com/v1/packages/{lock['manifest_sha1']}/{version}.json"
    )
    manifest_path = os.path.join(dest, "versions", version, f"{version}.json")
    fetch(manifest_url, manifest_path)
    with open(manifest_path, encoding="utf-8") as f:
        manifest = json.load(f)

    client = manifest["downloads"]["client"]
    fetch(client["url"], os.path.join(dest, "versions", version, f"{version}.jar"), client["sha1"])
    server = manifest["downloads"]["server"]
    fetch(server["url"], os.path.join(dest, "server.jar"), server["sha1"])

    def library(entry):
        artifact = entry.get("downloads", {}).get("artifact")
        if not artifact:
            return
        fetch(
            artifact["url"],
            os.path.join(dest, "libraries", artifact["path"]),
            artifact.get("sha1"),
        )

    with ThreadPoolExecutor(max_workers=8) as pool:
        list(pool.map(library, manifest.get("libraries", [])))

    index = manifest["assetIndex"]
    index_path = os.path.join(dest, "assets", "indexes", f"{index['id']}.json")
    fetch(index["url"], index_path, index.get("sha1"))
    with open(index_path, encoding="utf-8") as f:
        objects = json.load(f)["objects"]

    def asset(entry):
        obj = entry[1]
        fetch(
            f"https://resources.download.minecraft.net/{obj['hash'][:2]}/{obj['hash']}",
            os.path.join(dest, "assets", "objects", obj["hash"][:2], obj["hash"]),
            obj["hash"],
        )

    with ThreadPoolExecutor(max_workers=16) as pool:
        list(pool.map(asset, objects.items()))
    print(f"pinned Minecraft {version} is in {dest}")


if __name__ == "__main__":
    main()
