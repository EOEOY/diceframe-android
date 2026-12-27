#!/usr/bin/env python3
"""One-way sync from a DiceFrame core checkout into this Android shell project.

- Copies ``<source>/src`` -> ``app/src/main/python/src`` (preserving .py/.yml/.json data files).
- Packs read-only runtime asset directories (``prompts``, ``templates``, ``legal``,
  ``static-v3``, ``static-shared``) into ``app/src/main/assets/diceframe_assets.zip``
  along with a SHA-256 stamp ``app/src/main/assets/diceframe_assets.sha256`` so Android
  only re-extracts on first launch or after an app upgrade.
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
TARGET_PYTHON_SRC = REPO_ROOT / "app" / "src" / "main" / "python" / "src"
TARGET_ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets"
TARGET_ASSETS_ZIP = TARGET_ASSETS_DIR / "diceframe_assets.zip"
TARGET_ASSETS_SHA = TARGET_ASSETS_DIR / "diceframe_assets.sha256"

ASSET_DIRS = (
    "prompts",
    "templates",
    "legal",
    "static-v3",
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


def sync_python_src(source_root: Path) -> int:
    src_dir = source_root / "src"
    if not src_dir.is_dir():
        raise FileNotFoundError(f"DiceFrame src directory not found: {src_dir}")

    if TARGET_PYTHON_SRC.exists():
        shutil.rmtree(TARGET_PYTHON_SRC)
    TARGET_PYTHON_SRC.mkdir(parents=True, exist_ok=True)

    copied = 0
    for root, dirs, files in os.walk(src_dir):
        dirs[:] = sorted(d for d in dirs if not _should_skip_dir(d))
        rel_root = Path(root).relative_to(src_dir)
        dest_root = TARGET_PYTHON_SRC / rel_root
        dest_root.mkdir(parents=True, exist_ok=True)
        for filename in sorted(files):
            src_file = Path(root) / filename
            if _should_skip_file(src_file):
                continue
            shutil.copy2(src_file, dest_root / filename)
            copied += 1
    return copied


def pack_runtime_assets(source_root: Path) -> tuple[int, str]:
    static_v3_index = source_root / "static-v3" / "index.html"
    if not static_v3_index.is_file():
        raise FileNotFoundError(
            f"Built frontend missing: {static_v3_index}. "
            "Run `cd frontend-v3 && npm ci && npm run build` in the DiceFrame repo first."
        )

    TARGET_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    tmp_zip = TARGET_ASSETS_ZIP.with_suffix(".zip.tmp")

    file_count = 0
    with zipfile.ZipFile(tmp_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for asset_name in ASSET_DIRS:
            asset_dir = source_root / asset_name
            if not asset_dir.is_dir():
                print(f"[warn] optional asset directory missing, skipping: {asset_dir}")
                continue
            for root, dirs, files in os.walk(asset_dir):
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
    parser = argparse.ArgumentParser(description="Sync DiceFrame core into diceframe-android")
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

    py_count = sync_python_src(source_root)
    asset_count, sha256_hex = pack_runtime_assets(source_root)
    zip_mb = TARGET_ASSETS_ZIP.stat().st_size / (1024 * 1024)

    print(f"Synced src/: {py_count} files -> {TARGET_PYTHON_SRC}")
    print(f"Packed assets: {asset_count} files ({zip_mb:.2f} MiB) -> {TARGET_ASSETS_ZIP}")
    print(f"Assets SHA-256: {sha256_hex}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
