"""Independent source identity codecs and full filesystem verification."""

import hashlib
from pathlib import Path
import re
import struct

FORMAT = "source-manifest-sha256-v2"
EDT_FORMAT = "source-edt-sha256-v1"
ROOTS = ["src", "DT-INF", ".settings", ".project"]
DOMAIN = b"codepilot-source-manifest-sha256-v2\0"
EDT_DOMAIN = b"codepilot-source-edt-sha256-v1\0"


def path_bytes(name):
    if (not isinstance(name, str) or not name or name.startswith("/")
            or any(char in name for char in ("\\", ":", "\0"))
            or any(part in ("", ".", "..") for part in name.split("/"))):
        raise ValueError("A normalized relative source path is required")
    return name.encode("utf-8", errors="strict")


def scope(exclusions=()):
    paths = list(exclusions)
    if len(set(paths)) != len(paths) or paths != sorted(paths, key=path_bytes):
        raise ValueError("Excluded paths must be unique and UTF-8 ordered")
    return {"roots": ROOTS.copy(), "excluded_paths": paths}


def validate(value, *, full=False):
    if (not isinstance(value, dict) or set(value) != {"format", "sha256", "scope"}
            or value["format"] not in (FORMAT, EDT_FORMAT) or not isinstance(value["sha256"], str)
            or not re.fullmatch(r"[a-f0-9]{64}", value["sha256"])):
        raise ValueError("Invalid versioned source identity")
    descriptor = value["scope"]
    if (not isinstance(descriptor, dict) or set(descriptor) != {"roots", "excluded_paths"}
            or descriptor["roots"] != ROOTS or not isinstance(descriptor["excluded_paths"], list)
            or scope(descriptor["excluded_paths"]) != descriptor
            or full and descriptor["excluded_paths"]):
        raise ValueError("Invalid manifest scope")
    return value


def identity(leaves, exclusions=(), *, source_format=FORMAT):
    descriptor = scope(exclusions)
    omitted = set(exclusions)
    if source_format not in (FORMAT, EDT_FORMAT):
        raise ValueError("Unsupported source identity format")
    digest = hashlib.sha256(EDT_DOMAIN if source_format == EDT_FORMAT else DOMAIN)

    def field(encoded):
        digest.update(struct.pack(">I", len(encoded)))
        digest.update(encoded)

    for key in ("roots", "excluded_paths"):
        digest.update(struct.pack(">I", len(descriptor[key])))
        for name in descriptor[key]:
            field(path_bytes(name))
    selected = [(name, leaf) for name, leaf in leaves.items() if name not in omitted]
    selected.sort(key=lambda item: path_bytes(item[0]))
    digest.update(struct.pack(">Q", len(selected)))
    for name, (size, sha256) in selected:
        if (type(size) is not int or size < 0 or size > 2**63 - 1
                or not isinstance(sha256, str) or not re.fullmatch(r"[a-f0-9]{64}", sha256)):
            raise ValueError("Invalid manifest leaf")
        field(path_bytes(name))
        if source_format == FORMAT:
            digest.update(struct.pack(">Q", size))
        digest.update(bytes.fromhex(sha256))
    return {"format": source_format, "sha256": digest.hexdigest(), "scope": descriptor}


def from_files(project, manifest, exclusions=()):
    """Read every selected file independently of the Java content index."""
    root = Path(project).resolve(strict=True)
    leaves = {}
    for name in manifest:
        path_bytes(name)
        path = root / name
        if path.is_symlink() or path.resolve(strict=True) != path or not path.is_file():
            raise ValueError("Unlinked source file required")
        digest = hashlib.sha256()
        size = 0
        with path.open("rb") as stream:
            for data in iter(lambda: stream.read(65536), b""):
                size += len(data)
                digest.update(data)
        leaves[name] = (size, digest.hexdigest())
    return identity(leaves, exclusions)


def receipt_value(receipt):
    """Extract identity from an observation already checked by the native client."""
    if "source_identity" in receipt:
        if "sha256" in receipt or receipt.get("complete") is not True:
            raise ValueError("Mixed or incomplete source receipt")
        return validate(receipt["source_identity"])
    return {"format": "source-stream-sha256-v1", "sha256": receipt.get("sha256"), "scope": {}}


def fields(receipt, *, initial=False):
    value = receipt_value(receipt)
    prefix = "initial_source" if initial else "source"
    if value["format"] in (FORMAT, EDT_FORMAT):
        validate(value, full=True)
        return {prefix + "_identity": value}
    return {prefix + "_sha256": value["sha256"]}
