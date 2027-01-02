"""Transport the *public* APK signing block between the offline signer and Actions.

The Android SDK signs and verifies both ends. Only an insertion immediately
before the ZIP directory and the corresponding offset change are accepted.
No local app code, resources, certificate private key or entire signed file
is sent to the runner. Min SDK 28 allows v2/v3 only (no JAR resigning).
"""
import argparse
import base64
import hashlib
import os
import struct
from pathlib import Path

MAGIC = b"APK Sig Block 42"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def layout(apk):
    eocd = len(apk) - 22
    require(eocd > 0 and apk[:4] == b"PK\x03\x04" and apk[eocd:eocd+4] == b"PK\x05\x06",
            "Expected a normal Android APK without ZIP comments")
    disk, start, n, total, size, directory, comment = struct.unpack_from("<4H2IH", apk, eocd + 4)
    require(not (disk or start or comment) and 0 < total == n < 65535 and
            directory + size == eocd and apk[directory:directory+4] == b"PK\x01\x02",
            "Unexpected ZIP directory")
    return directory, eocd


def attach(original, insertion):
    start, end = layout(original)
    require(original[start-16:start] != MAGIC, "Input must be unsigned")
    require(32 <= len(insertion) <= 46080 and insertion.endswith(MAGIC),
            "Expected a bounded Android signing block")
    size, = struct.unpack_from("<Q", insertion, len(insertion)-24)
    padding = len(insertion) - size - 8
    require(24 <= size and 0 <= padding < 4096 and not any(insertion[:padding]) and
            struct.unpack_from("<Q", insertion, padding)[0] == size, "Invalid block length or padding")
    offset = struct.pack("<I", start + len(insertion))
    return original[:start] + insertion + original[start:end+16] + offset + original[end+20:]


def extract(original, signed):
    old, _ = layout(original)
    new, _ = layout(signed)
    block = signed[old:new]
    require(attach(original, block) == signed, "Local APK bytes differ outside the public signing block")
    return base64.b64encode(block).decode("ascii")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["extract", "attach"])
    parser.add_argument("unsigned", type=Path)
    parser.add_argument("signed", type=Path)
    args = parser.parse_args()
    original = args.unsigned.read_bytes()
    if args.action == "extract":
        print(extract(original, args.signed.read_bytes()))
        return
    signed = attach(original, base64.b64decode(os.environ["PUBLIC_BLOCK"], validate=True))
    require(hashlib.sha256(signed).hexdigest() == os.environ["SIGNED_SHA256"], "APK checksum mismatch")
    with args.signed.open("xb") as out:
        out.write(signed)


if __name__ == "__main__":
    main()
