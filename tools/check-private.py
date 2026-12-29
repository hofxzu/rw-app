#!/usr/bin/env python3
"""Check an APK or ZIP against explicitly provided private values without printing them.
The input file may contain bare nonempty lines or assignments NAME=value."""
from argparse import ArgumentParser
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit
import hashlib
import io
import json
import os
import re
import zipfile


def values(raw):
    try:
        lines = raw.decode("utf-8").splitlines()
    except UnicodeError:
        raise SystemExit("Private values must be UTF-8.") from None
    result = []
    for line in lines:
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if re.match(r"^[A-Za-z_][A-Za-z0-9_]*=", line):
            line = line.split("=", 1)[1].strip()
        line = line.strip("\042\047")
        if len(line) >= 8:
            result.append(line)
    if not result:
        raise SystemExit("No usable private values provided; refusing an empty check.")
    return result


def variants(value):
    yield value.encode()
    yield value.encode("utf-16le")


def write_evidence(path, private_input, archive_input, value_count, entry_count, matches):
    # This digest links the exact input to a reproducible scan; it is sensitive
    # metadata, not a public release checksum. No filenames or values are recorded.
    if os.name != "posix":
        raise SystemExit("Private evidence requires a POSIX owner-only directory.")
    parent = path.parent.resolve(strict=True)
    root = Path(__file__).resolve().parents[1]
    if parent.is_relative_to(root) and not parent.is_relative_to(root / ".local"):
        raise SystemExit("Private evidence must be outside public source or in ignored .local.")
    directory = parent.stat()
    if directory.st_uid != os.getuid() or directory.st_mode & 0o077:
        raise SystemExit("Private evidence directory must be owner-only (0700).")
    output = dict(
        timestamp_utc=datetime.now(timezone.utc).isoformat(),
        scanner_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
        private_input_sha256=hashlib.sha256(private_input).hexdigest(),
        archive_sha256=hashlib.sha256(archive_input).hexdigest(),
        private_values=value_count,
        archive_entries=entry_count,
        matching_items=matches,
    )
    fd = os.open(parent / path.name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as file:
        json.dump(output, file, indent=2)
        file.write("\n")


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--known-private", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, help="write new owner-only evidence JSON; never publish it")
    parser.add_argument("archive", type=Path)
    args = parser.parse_args()
    private_input = args.known_private.read_bytes()
    private = values(private_input)
    archive_input = args.archive.read_bytes()
    with zipfile.ZipFile(io.BytesIO(archive_input)) as archive:
        blobs = [archive.read(name) for name in archive.namelist()]
    found = []
    for index, value in enumerate(private, 1):
        needles = list(variants(value))
        if "://" in value:
            host = urlsplit(value).hostname
            if host and any(x in blob.lower() for x in variants(host.lower()) for blob in blobs):
                found.append(index)
                continue
        if re.fullmatch(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", value):
            needles.extend(variant for segment in value.split(".")[1:] for variant in variants(segment))
        if any(needle in blob for needle in needles for blob in blobs):
            found.append(index)
    count = len(set(found))
    if args.evidence:
        write_evidence(args.evidence, private_input, archive_input, len(private), len(blobs), count)
    print(f"Checked {len(private)} private values against {len(blobs)} archive entries; {count} matching items.")
    if found:
        raise SystemExit("Private-value match detected; do not distribute the archive.")


if __name__ == "__main__":
    main()
