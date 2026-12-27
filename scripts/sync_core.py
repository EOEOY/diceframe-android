#!/usr/bin/env python3
"""One-way sync from a DiceFrame core checkout into this Android shell project.

Packs the complete runtime layout (``src``, ``scripts``, ``tools``, ``prompts``,
``templates``, ``legal``, ``static-v3``, ``static-shared``) into a single
``app/src/main/assets/diceframe_assets.zip`` alongside ``diceframe_assets.sha256``.

Keeping Python packages (``src/``, ``scripts/``, ``tools/``) and read-only asset
directories side-by-side inside the same extracted ``filesDir/app_root/`` ensures
that every ``Path(__file__).resolve().parents[N] / "templates"`` (or ``prompts``,
``legal``, ``tools``) lookup behaves identically to desktop/Docker deployments.
"""

from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import sys
import zipfile


REPO_ROOT = Path(__file__).resolve().parent.parent
LEGACY_PYTHON_SRC = REPO_ROOT / "app" / "src" / "main" / "python" / "src"
TARGET_ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets"
TARGET_ASSETS_ZIP = TARGET_ASSETS_DIR / "diceframe_assets.zip"
TARGET_ASSETS_SHA = TARGET_ASSETS_DIR / "diceframe_assets.sha256"

REQUIRED_BUNDLE_DIRS = (
    "src",
    "scripts",
    "tools",
    "prompts",
    "templates",
    "static-v3",
)

OPTIONAL_BUNDLE_DIRS = (
    "legal",
    "static-shared",
)

IGNORED_DIR_NAMES = {
    "__pycache__",
    ".pytest_cache",
    ".mypy_cache",
    ".ruff_cache",
    ".git",
    "node_modules",
}

IGNORED_FILE_SUFFIXES = (".pyc", ".pyo", ".pyd", ".so")


def _should_skip_dir(name: str) -> bool:
    return name in IGNORED_DIR_NAMES


def _should_skip_file(path: Path) -> bool:
    name = path.name
    if name in {".DS_Store", "Thumbs.db"}:
        return True
    return path.suffix.lower() in IGNORED_FILE_SUFFIXES


def pack_runtime_bundle(source_root: Path) -> tuple[int, str]:
    if LEGACY_PYTHON_SRC.exists():
        shutil.rmtree(LEGACY_PYTHON_SRC)

    for req_name in REQUIRED_BUNDLE_DIRS:
        req_dir = source_root / req_name
        if not req_dir.is_dir():
            raise FileNotFoundError(f"Required DiceFrame directory missing: {req_dir}")

    static_v3_index = source_root / "static-v3" / "index.html"
    if not static_v3_index.is_file():
        raise FileNotFoundError(
            f"Built frontend missing: {static_v3_index}. "
            "Run `cd frontend-v3 && npm ci && npm run build` in the DiceFrame repo first."
        )

    TARGET_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    tmp_zip = TARGET_ASSETS_ZIP.with_suffix(".zip.tmp")

    file_count = 0
    all_dirs = (*REQUIRED_BUNDLE_DIRS, *OPTIONAL_BUNDLE_DIRS)
    with zipfile.ZipFile(tmp_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for dir_name in all_dirs:
            bundle_dir = source_root / dir_name
            if not bundle_dir.is_dir():
                print(f"[warn] optional directory missing, skipping: {bundle_dir}")
                continue
            for root, dirs, files in os.walk(bundle_dir):
                dirs[:] = sorted(d for d in dirs if not _should_skip_dir(d))
                for filename in sorted(files):
                    src_file = Path(root) / filename
                    if _should_skip_file(src_file):
                        continue
                    arcname = src_file.relative_to(source_root).as_posix()
                    zf.write(src_file, arcname=arcname)
                    file_count += 1

    os.replace(tmp_zip, TARGET_ASSETS_ZIP)

    digest = hashlib.sha256()
    with TARGET_ASSETS_ZIP.open("rb") as fh:
        while chunk := fh.read(65536):
            digest.update(chunk)
    sha256_hex = digest.hexdigest()
    TARGET_ASSETS_SHA.write_text(sha256_hex + "\n", encoding="utf-8")
    return file_count, sha256_hex


def main() -> int:
    parser = argparse.ArgumentParser(description="Sync DiceFrame core bundle into diceframe-android")
    parser.add_argument(
        "--source",
        type=Path,
        default=REPO_ROOT.parent / "diceframe",
        help="Path to the DiceFrame core repository (default: ../diceframe)",
    )
    args = parser.parse_args()
    source_root = args.source.resolve()

    if not source_root.is_dir():
        print(f"ERROR: source repo not found: {source_root}", file=sys.stderr)
        return 1

    file_count, sha256_hex = pack_runtime_bundle(source_root)
    zip_mb = TARGET_ASSETS_ZIP.stat().st_size / (1024 * 1024)

    print(f"Packed full runtime bundle: {file_count} files ({zip_mb:.2f} MiB) -> {TARGET_ASSETS_ZIP}")
    print(f"Bundle SHA-256: {sha256_hex}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
