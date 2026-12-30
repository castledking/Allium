#!/usr/bin/env python3
"""Check both Allium Fabric artifacts, including the bootstrap's exact game version keys."""
import argparse
import json
from pathlib import Path
from zipfile import ZipFile

ADAPTER = "codes.castled.allium.fabric.AlliumFabric"
API = "fabric-command-api-v2"


def check(modern, combined):
    with ZipFile(modern) as single, ZipFile(combined) as bundle:
        metadata = json.loads(single.read("fabric.mod.json"))
        universal = json.loads(bundle.read("fabric.mod.json"))
        if metadata["version"] != universal["version"]:
            raise ValueError("Fabric artifacts have different versions")
        versions = metadata["depends"]["minecraft"]
        targets = universal["custom"]["allium:adapters"]
        for version in {"26.4", "26.4.1", *versions}:
            if version not in versions or targets.get(version) != [ADAPTER, API]:
                raise ValueError(f"Missing or inconsistent Fabric adapter for {version}")
        for archive in (single, bundle):
            archive.getinfo(ADAPTER.replace(".", "/") + ".class")
            if archive.testzip() is not None:
                raise ValueError(f"Damaged archive {archive.filename}")
        print(f'Allium {metadata["version"]} • Fabric adapter verified for {", ".join(versions)}')


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("modern", type=Path)
    args.add_argument("combined", type=Path)
    options = args.parse_args()
    check(options.modern, options.combined)
