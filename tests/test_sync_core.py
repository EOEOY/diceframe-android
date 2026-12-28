"""Unit tests for scripts/sync_core.py bundle packing & filtering."""

from __future__ import annotations

import hashlib
from pathlib import Path
import zipfile

import pytest

import sync_core


def _create_fake_core(root: Path) -> None:
    for d in sync_core.REQUIRED_BUNDLE_DIRS:
        (root / d).mkdir(parents=True, exist_ok=True)
    (root / "src" / "version.py").write_text('__version__ = "5.0.8"\n', encoding="utf-8")
    (root / "src" / "__pycache__").mkdir()
    (root / "src" / "__pycache__" / "version.cpython-313.pyc").write_bytes(b"junk")
    (root / "src" / "native.so").write_bytes(b"junk")
    (root / "src" / ".DS_Store").write_bytes(b"junk")
    (root / "static-v3" / "index.html").write_text("<html></html>", encoding="utf-8")
    (root / "legal").mkdir()
    (root / "legal" / "privacy.md").write_text("privacy", encoding="utf-8")


def test_pack_runtime_bundle_filters_junk_and_writes_matching_sha(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    fake_core = tmp_path / "core"
    _create_fake_core(fake_core)

    out_assets = tmp_path / "assets"
    monkeypatch.setattr(sync_core, "LEGACY_PYTHON_SRC", tmp_path / "legacy_src")
    monkeypatch.setattr(sync_core, "TARGET_ASSETS_DIR", out_assets)
    monkeypatch.setattr(sync_core, "TARGET_ASSETS_ZIP", out_assets / "diceframe_assets.zip")
    monkeypatch.setattr(sync_core, "TARGET_ASSETS_SHA", out_assets / "diceframe_assets.sha256")

    count, sha = sync_core.pack_runtime_bundle(fake_core)
    assert count == 3  # src/version.py, static-v3/index.html, legal/privacy.md

    zip_path = out_assets / "diceframe_assets.zip"
    sha_path = out_assets / "diceframe_assets.sha256"
    assert sha_path.read_text(encoding="utf-8").strip() == sha
    assert hashlib.sha256(zip_path.read_bytes()).hexdigest() == sha

    with zipfile.ZipFile(zip_path, "r") as zf:
        names = set(zf.namelist())
    assert names == {"src/version.py", "static-v3/index.html", "legal/privacy.md"}


def test_pack_runtime_bundle_fails_without_built_frontend(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    fake_core = tmp_path / "core"
    for d in sync_core.REQUIRED_BUNDLE_DIRS:
        (fake_core / d).mkdir(parents=True, exist_ok=True)

    monkeypatch.setattr(sync_core, "LEGACY_PYTHON_SRC", tmp_path / "legacy_src")
    with pytest.raises(FileNotFoundError, match="Built frontend missing"):
        sync_core.pack_runtime_bundle(fake_core)
