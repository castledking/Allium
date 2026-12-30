"""Print the Sugarcane world-router pin for exactly one shaded ServerManager JAR."""
import argparse
import hashlib
import struct
import zipfile


def fingerprint(path):
    digest = hashlib.sha256()
    with zipfile.ZipFile(path) as jar:
        names = set()
        remaining = 128 << 20
        for entry in jar.infolist():
            if entry.is_dir():
                continue
            key = entry.filename.encode("utf-8")
            if key in names or len(names) >= 32768 or entry.file_size > remaining:
                raise ValueError("Duplicate JAR entry or Sugarcane fingerprint limit exceeded")
            names.add(key)
            remaining -= entry.file_size
            digest.update(struct.pack(">I", len(key)))
            digest.update(key)
            digest.update(struct.pack(">Q", entry.file_size))
            digest.update(jar.read(entry))
        if "name: ServerManager" not in jar.read("plugin.yml").decode("utf-8").splitlines():
            raise ValueError("Expected the ServerManager addon JAR")
    return digest.hexdigest()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar")
    print("bridge.world-router=ServerManager:" + fingerprint(parser.parse_args().jar))
