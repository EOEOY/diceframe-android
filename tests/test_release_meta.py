"""Unit tests for scripts/release_meta.py."""

from __future__ import annotations

import hashlib
from pathlib import Path

import pytest

import release_meta


def test_parse_core_version(tmp_path: Path) -> None:
    ver_file = tmp_path / "version.py"
    ver_file.write_text('__version__ = "5.1.2-rc.1"\n', encoding="utf-8")
    assert release_meta.parse_core_version(ver_file) == "5.1.2-rc.1"
    assert release_meta.parse_core_version(tmp_path / "missing.py") == "0.0.0"


def test_compute_version_code_monotonic_and_bounds() -> None:
    assert release_meta.compute_version_code("5.0.8", 22) == 5000822
    assert release_meta.compute_version_code("v5.0.8-rc.1", 1) == 5000801
    assert release_meta.compute_version_code("5.1.0", 1) > release_meta.compute_version_code("5.0.99", 99)
    with pytest.raises(ValueError):
        release_meta.compute_version_code("5.0.8", 100)
    with pytest.raises(ValueError):
        release_meta.compute_version_code("5.0.8", -1)


def test_compute_next_build_rev_is_independent_of_ci_run_number() -> None:
    existing = ["v5.0.8-android.17", "v5.0.8-android.19", "v5.0.8-android.21"]
    assert release_meta.compute_next_build_rev("5.0.8", existing) == 22
    assert release_meta.compute_next_build_rev("5.0.9", existing) == 1
    # Preview -> stable in the same patch bucket stays strictly monotonic
    assert release_meta.compute_next_build_rev("5.1.0", ["v5.1.0-rc.1-android.1"]) == 2
    # Respects existing_version_codes in the same bucket too
    assert release_meta.compute_next_build_rev("5.2.0", [], existing_version_codes=[5020005]) == 6
    # Fails closed when 99 revisions in a single patch are exhausted
    with pytest.raises(ValueError, match="Exhausted 99"):
        release_meta.compute_next_build_rev("5.0.8", ["v5.0.8-android.99"])


def test_is_prerelease_ref() -> None:
    assert release_meta.is_prerelease_ref("v5.1.0-rc.1") is True
    assert release_meta.is_prerelease_ref("v5.1.0", explicit_flag=True) is True
    assert release_meta.is_prerelease_ref("v5.1.0") is False
    assert release_meta.is_prerelease_ref("main") is False


def test_resolve_pydantic_core_version(tmp_path: Path) -> None:
    lock = tmp_path / "requirements-portable.lock"
    lock.write_text("aiohttp==3.11.0\npydantic-core==2.33.2 \\\n    --hash=sha256:abc\n", encoding="utf-8")
    assert release_meta.resolve_pydantic_core_version(lock) == "2.33.2"
    assert release_meta.resolve_pydantic_core_version(tmp_path / "missing.lock") == ""


def test_build_android_manifest(tmp_path: Path) -> None:
    apk = tmp_path / "app.apk"
    payload = b"fake-apk-bytes-for-sha256"
    apk.write_bytes(payload)

    manifest = release_meta.build_android_manifest(
        apk_path=apk,
        apk_name="diceframe-android-5.0.8-b19-ac55a20.apk",
        version_code=5000819,
        version_name="5.0.8-android.19",
        core_version="5.0.8",
        core_sha="ac55a20",
        tag="v5.0.8-android.19",
        repo="diceframe/diceframe-android",
        is_prerelease=False,
    )
    assert manifest["application_id"] == "com.diceframe.app"
    assert manifest["channel"] == "stable"
    assert manifest["prerelease"] is False
    assert manifest["sha256"] == hashlib.sha256(payload).hexdigest()
    assert manifest["size_bytes"] == len(payload)
    assert manifest["min_android_sdk"] == 26
    assert manifest["abi"] == "arm64-v8a"
    assert manifest["apk_url"].endswith("/v5.0.8-android.19/diceframe-android-5.0.8-b19-ac55a20.apk")


def test_select_upstream_sync_target_priority_and_filtering() -> None:
    upstream = [
        {"tag_name": "ui-v5.2.0", "draft": False, "prerelease": False},
        {"tag_name": "v5.2.0-draft", "draft": True, "prerelease": False},
        {"tag_name": "v5.2.0-rc.1", "draft": False, "prerelease": True},
        {"tag_name": "v5.1.0", "draft": False, "prerelease": False},
    ]

    # 1. Stable takes priority over preview
    assert release_meta.select_upstream_sync_target(upstream, set(), set()) == (True, "v5.1.0", True, False)

    # 2. Once stable is built, preview is mirrored as pre-release
    assert release_meta.select_upstream_sync_target(upstream, {"5.1.0"}, {"5.1.0"}) == (
        True,
        "v5.2.0-rc.1",
        True,
        True,
    )

    # 3. When both are already built, nothing to do
    assert release_meta.select_upstream_sync_target(upstream, {"5.1.0"}, {"5.1.0", "5.2.0-rc.1"}) == (
        False,
        "",
        False,
        False,
    )


def test_release_revision_requires_complete_remote_history(monkeypatch):
    import json
    from subprocess import CompletedProcess

    releases = [[{"tag_name": "v5.0.8-android.17"}], [{"tag_name": "v5.0.8-android.21"}]]
    tags = [[{"name": "v5.0.8-rc-test.1-android.22"}]]

    def run(command, **kwargs):
        assert "--paginate" in command and "--slurp" in command
        assert kwargs["encoding"] == "utf-8"
        return CompletedProcess(command, 0, json.dumps(tags if "/tags?" in command[2] else releases), "")

    monkeypatch.setattr(release_meta.subprocess, "run", run)
    history = release_meta._collect_existing_android_tags("diceframe/diceframe-android")
    assert release_meta.compute_next_build_rev("5.0.8", history) == 23

    from subprocess import CalledProcessError

    def unavailable(command, **kwargs):
        raise CalledProcessError(1, command, stderr="unavailable")

    monkeypatch.setattr(release_meta.subprocess, "run", unavailable)
    with pytest.raises(RuntimeError, match="history"):
        release_meta._collect_existing_android_tags("diceframe/diceframe-android")


def test_publishing_workflow_serializes_all_publish_triggers():
    config = (Path(__file__).resolve().parents[1] / ".github/workflows/build-android.yml").read_text()
    import re

    assert re.search(
        r"^concurrency:\n(?: +#[^\n]*\n)*  group: diceframe-android-release\n  cancel-in-progress: false$",
        config,
        re.MULTILINE,
    )
