#!/usr/bin/env python3
"""Test public packaging and relative Markdown links without changing the release."""
import importlib.util
import posixpath
import re
import tempfile
from pathlib import Path
from zipfile import ZipFile

spec = importlib.util.spec_from_file_location("package_source", Path(__file__).with_name("package-source.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def check(condition, message):
    if not condition:
        raise RuntimeError(message)


def main():
    files = module.public_files()
    relative = {p.relative_to(module.ROOT).as_posix() for p in files}
    for path in files:
        if path.suffix != ".md":
            continue
        parent = path.parent.relative_to(module.ROOT).as_posix()
        for link in re.findall(r"\]\(([^)]+)\)", path.read_text()):
            if link.startswith(("https://", "http://", "#", "mailto:")):
                continue
            target = posixpath.normpath(posixpath.join(parent, link.split("#", 1)[0]))
            check(target in relative, f"Unpublished relative link: {path.name}: {link}")
    with tempfile.TemporaryDirectory() as temporary:
        archive = Path(temporary) / "source.zip"
        count = module.package(archive, files)
        check(count == len(relative), "Wrong file count")
        prefix = module.archive_prefix()
        with ZipFile(archive) as zipfile:
            names = zipfile.namelist()
            check(all(n.startswith(prefix) for n in names), "Wrong archive prefix")
            check(set(n.removeprefix(prefix) for n in names) == relative, "Wrong archive members")
            check(zipfile.getinfo(prefix + "gradlew").external_attr >> 16 & 0o111,
                  "gradlew must remain executable")
        try:
            module.package(archive, files)
        except FileExistsError:
            pass
        else:
            raise RuntimeError("Packaging overwrote existing ZIP")
        check(module.verify(archive, files) == count, "Archive was changed by failed overwrite")
        with ZipFile(archive, "a") as zipfile:
            zipfile.writestr(prefix + "docs/STAGE-fake.md", "not for release")
        try:
            module.verify(archive, files)
        except ValueError:
            pass
        else:
            raise RuntimeError("Unexpected internal archive file was not rejected")
        # Test fail-closed paths on a synthetic fixture, not the live source.
        fixture = Path(temporary) / "fixture"
        for name in module.FILES:
            parent = fixture / name
            parent.parent.mkdir(parents=True, exist_ok=True)
            parent.write_text("fixture")
        source = fixture / "app/src/main/AndroidManifest.xml"
        source.parent.mkdir(parents=True)
        source.write_text("fixture")
        for name in module.ASSETS:
            asset = fixture / "app/src" / name
            asset.parent.mkdir(parents=True, exist_ok=True)
            asset.write_text("fixture")
        module.public_files(fixture)
        unexpected = fixture / "app/src/main/assets/credentials.json"
        unexpected.write_text("synthetic")
        try:
            module.public_files(fixture)
        except ValueError:
            pass
        else:
            raise RuntimeError("Unknown asset was not rejected")
        unexpected.unlink()
        source.unlink()
        source.symlink_to(fixture / "README.md")
        try:
            module.public_files(fixture)
        except ValueError:
            pass
        else:
            raise RuntimeError("Source symlink was not rejected")
    print(f"Verified allowlist, relative documentation links and archive integrity ({len(relative)} files)")


if __name__ == "__main__":
    main()
