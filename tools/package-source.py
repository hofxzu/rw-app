#!/usr/bin/env python3
"""Create or verify an allowlisted corresponding-source ZIP; never publish files."""
import argparse
import re
import stat
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
# This list is the public tree, not the contents of the working directory.
FILES = (
    ".gitignore", "LICENSE", "README.md", "README.en.md", "SECURITY.md", "THIRD-PARTY-NOTICES.md",
    ".github/workflows/ci.yml", ".github/workflows/release.yml",
    "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradlew",
    "gradle/verification-metadata.xml",
    "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties",
    "app/build.gradle.kts", "app/gradle.lockfile", "app/proguard-optimized.pro", "app/proguard-optimized-test.pro",
    "docs/BUILD.md",
    "screenshots/dashboard.png", "screenshots/users.png", "screenshots/nodes.png", "screenshots/light.png",
    "screenshots/more.png", "screenshots/graphite.png", "screenshots/accent.png", "screenshots/color-picker.png",
    "assets/brand/logo.svg",
    "docs/contract.json", "docs/schema-diff.json",
    "tools/check-build.py", "tools/check-private.py", "tools/demo.py",
    "tools/emulator-tests.sh", "tools/verify-source.py", "tools/package-source.py",
    "tools/web-reference.cjs",
)
# Include standard Android source roots, but review additions to free-form
# assets individually: a working profile is not a build input just because it
# was accidentally saved under app/src.
SOURCE_SETS = {"main", "test", "androidTest", "debug", "release", "optimized", "beta"}
CODE_SUFFIXES = {".kt", ".java", ".aidl"}
RESOURCE_SUFFIXES = {".xml", ".png", ".jpg", ".jpeg", ".webp", ".svg", ".ttf", ".otf"}
ASSETS = {
    "main/assets/demo.json",
    "main/assets/licenses/Apache-2.0.txt",
    "main/assets/licenses/MPL-2.0.txt",
    "main/assets/licenses/Montserrat-OFL.txt",
    "main/assets/licenses/OkHttp-Public-Suffix-NOTICE.txt",
    "main/assets/licenses/RW-App-GPL-3.0.txt",
    "main/assets/licenses/THIRD-PARTY-NOTICES.txt",
    "main/assets/third_party/flclashx-gpl-3.txt",
    "main/assets/third_party/flclashx-notice.txt",
}


def source_allowed(rel):
    if len(rel.parts) < 2 or rel.parts[0] not in SOURCE_SETS:
        return False
    if rel.as_posix() in ASSETS:
        return True
    if len(rel.parts) == 2:
        return rel.name == "AndroidManifest.xml"
    if rel.parts[1] in {"java", "kotlin", "aidl"}:
        return rel.suffix.lower() in CODE_SUFFIXES
    if rel.parts[1] == "res":
        return rel.suffix.lower() in RESOURCE_SUFFIXES
    return False


def public_files(root=ROOT):
    source_dir = root / "app/src"
    files = [root / name for name in FILES]
    for path in source_dir.rglob("*"):
        rel = path.relative_to(source_dir)
        if path.is_symlink() or any(part.startswith(".") for part in rel.parts):
            raise ValueError(f"Unexpected source entry: {rel}")
        if path.is_dir():
            continue
        if not path.is_file() or not source_allowed(rel):
            raise ValueError(f"Unexpected source file: {rel}; review the allowlist")
        files.append(path)
    for path in files:
        relative = path.relative_to(root)
        if any(c in str(relative) for c in ("\n", "\r", "\t")) or any(
            root.joinpath(*relative.parts[:depth]).is_symlink()
            for depth in range(1, len(relative.parts) + 1)
        ) or not path.is_file() or not stat.S_ISREG(path.stat().st_mode):
            raise ValueError(f"Missing, unsafe or non-regular file in allowlist: {relative}")
    if not all(source_dir / name in files for name in ASSETS):
        raise ValueError("Missing allowlisted application assets")
    if not any(path.relative_to(root).parts[:3] == ("app", "src", "main") for path in files):
        raise ValueError("Missing application source")
    return sorted(files, key=lambda p: p.relative_to(root).as_posix())


def archive_prefix(root=ROOT):
    build = (root / "app/build.gradle.kts").read_text()
    versions = re.findall(r'(?m)^\s*versionName\s*=\s*"(\d+\.\d+\.\d+)"\s*$', build)
    if len(versions) != 1:
        raise ValueError("Expected one public versionName in app/build.gradle.kts")
    return f"rw-app-{versions[0]}/"


def expected_members(files, root=ROOT):
    prefix = archive_prefix(root)
    return {prefix + p.relative_to(root).as_posix(): p for p in files}


def verify(archive_path, files, root=ROOT):
    files_by_name = expected_members(files, root)
    with ZipFile(archive_path) as archive:
        members = archive.namelist()
        if len(members) != len(files_by_name) or set(members) != set(files_by_name):
            raise ValueError("Archive members differ from the public allowlist")
        if archive.testzip() is not None:
            raise ValueError("Corrupt archive content")
        for name, path in files_by_name.items():
            if archive.read(name) != path.read_bytes():
                raise ValueError(f"Archive differs from current source: {name}")
    return len(files_by_name)


def package(archive_path, files, root=ROOT):
    if archive_path.suffix.lower() != ".zip":
        raise ValueError("Output must be a ZIP file")
    members = expected_members(files, root)
    # Exclusive creation keeps an older validated release intact on reruns.
    archive = ZipFile(archive_path, "x", compression=ZIP_DEFLATED, compresslevel=8)
    try:
        with archive:
            for name, path in members.items():
                info = ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                info.create_system = 3
                mode = 0o755 if path.stat().st_mode & 0o111 else 0o644
                info.external_attr = (stat.S_IFREG | mode) << 16
                archive.writestr(info, path.read_bytes(), compress_type=ZIP_DEFLATED, compresslevel=8)
        return verify(archive_path, files, root)
    except BaseException:
        archive_path.unlink(missing_ok=True)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument("--list", action="store_true", help="print exact public file paths")
    action.add_argument("--verify", type=Path, metavar="ARCHIVE")
    action.add_argument("archive", nargs="?", type=Path, help="create a new archive; refuses overwrite")
    options = parser.parse_args()
    files = public_files()
    if options.list:
        print("\n".join(p.relative_to(ROOT).as_posix() for p in files))
    elif options.verify:
        print(f"Verified {verify(options.verify, files)} matching public source files")
    else:
        print(f"Packaged and verified {package(options.archive, files)} public source files")


if __name__ == "__main__":
    main()
