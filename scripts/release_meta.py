#!/usr/bin/env python3
"""Release metadata, versionCode calculation, manifest builder, and upstream sync decider.

Centralizes the release automation logic previously inlined inside GitHub Actions YAML
so it can be unit-tested cleanly under pytest.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from typing import Any
import urllib.request


_VERSION_PATTERN = re.compile(r'__version__\s*=\s*["\']([^"\']+)["\']')
_PYDANTIC_CORE_PATTERN = re.compile(r"^pydantic-core==([^\s]+)", re.MULTILINE)


def parse_core_version(version_file: Path) -> str:
    """Extract ``__version__`` from DiceFrame's ``src/version.py``."""
    if not version_file.is_file():
        return "0.0.0"
    match = _VERSION_PATTERN.search(version_file.read_text(encoding="utf-8"))
    return match.group(1).strip() if match else "0.0.0"


def parse_semver_triple(core_version: str) -> tuple[int, int, int]:
    """Extract ``(major, minor, patch)`` integers from a core semver string."""
    base_part = str(core_version or "0.0.0").strip().lstrip("v").split("-")[0]
    nums = [int(x) for x in re.findall(r"\d+", base_part)[:3]]
    while len(nums) < 3:
        nums.append(0)
    return nums[0], nums[1], nums[2]


def compute_version_code_base(core_version: str) -> int:
    """Return the base Android versionCode bucket ``major*1_000_000 + minor*10_000 + patch*100``."""
    major, minor, patch = parse_semver_triple(core_version)
    return major * 1_000_000 + minor * 10_000 + patch * 100


def compute_version_code(core_version: str, build_rev: int) -> int:
    """Compute monotonic Android versionCode from core semver + per-patch build revision (1..99).

    Formula: ``major * 1_000_000 + minor * 10_000 + patch * 100 + build_rev``
    Example: ``5.0.8`` + rev ``22`` -> ``5000822``.
    """
    rev = int(build_rev)
    if rev < 0 or rev > 99:
        raise ValueError(f"build_rev must be in 0..99, got {rev}")
    return compute_version_code_base(core_version) + rev


def compute_next_build_rev(
    core_version: str,
    existing_tags: list[str] | set[str] | tuple[str, ...],
    existing_version_codes: list[int] | set[int] | tuple[int, ...] = (),
) -> int:
    """Compute the next monotonic per-patch build revision (1..99) independent of CI run_number.

    Considers both existing release/git tags matching the same ``major.minor.patch``
    (including pre-release tags like ``v5.1.0-rc.1-android.1`` so stable upgrades cleanly)
    and any known ``version_code`` values in the same ``[base, base + 99]`` bucket.
    """
    major, minor, patch = parse_semver_triple(core_version)
    base = compute_version_code_base(core_version)
    tag_re = re.compile(rf"^v{major}\.{minor}\.{patch}(?:-[A-Za-z0-9.-]+)?-android\.(\d+)$")

    max_rev = 0
    for tag in existing_tags:
        m = tag_re.match(str(tag or "").strip())
        if m:
            max_rev = max(max_rev, int(m.group(1)))

    for code in existing_version_codes:
        if base <= int(code) <= base + 99:
            max_rev = max(max_rev, int(code) - base)

    if max_rev >= 99:
        raise ValueError(
            f"Exhausted 99 Android build revisions for {major}.{minor}.{patch} (max_rev={max_rev}); "
            "bump core patch version or expand versionCode encoding."
        )
    return max_rev + 1


def is_prerelease_ref(ref: str, explicit_flag: bool = False) -> bool:
    """Return True if explicit prerelease flag is set or ref looks like a semver pre-release tag."""
    if explicit_flag:
        return True
    cleaned = str(ref or "").strip()
    return "-" in cleaned and cleaned.startswith("v")


def resolve_pydantic_core_version(lock_file: Path) -> str:
    """Read pinned ``pydantic-core`` version from DiceFrame's portable lockfile."""
    if not lock_file.is_file():
        return ""
    match = _PYDANTIC_CORE_PATTERN.search(lock_file.read_text(encoding="utf-8"))
    return match.group(1).strip() if match else ""


def compute_sha256(file_path: Path) -> str:
    digest = hashlib.sha256()
    with file_path.open("rb") as fh:
        while chunk := fh.read(65536):
            digest.update(chunk)
    return digest.hexdigest()


def build_android_manifest(
    *,
    apk_path: Path,
    apk_name: str,
    version_code: int,
    version_name: str,
    core_version: str,
    core_sha: str,
    tag: str,
    repo: str,
    is_prerelease: bool,
    min_android_sdk: int = 26,
    abi: str = "arm64-v8a",
) -> dict[str, Any]:
    """Build the ``android-manifest.json`` payload consumed by in-app ``AppUpdater``."""
    channel = "preview" if is_prerelease else "stable"
    return {
        "application_id": "com.diceframe.app",
        "channel": channel,
        "prerelease": bool(is_prerelease),
        "version_code": int(version_code),
        "version_name": str(version_name),
        "core_version": str(core_version),
        "core_sha": str(core_sha),
        "tag": str(tag),
        "apk_name": str(apk_name),
        "apk_url": f"https://github.com/{repo}/releases/download/{tag}/{apk_name}",
        "release_url": f"https://github.com/{repo}/releases/tag/{tag}",
        "sha256": compute_sha256(apk_path),
        "size_bytes": apk_path.stat().st_size,
        "min_android_sdk": int(min_android_sdk),
        "abi": str(abi),
        "notes": f"Synced from diceframe/diceframe @ {core_sha} (core v{core_version})",
    }


def select_upstream_sync_target(
    upstream_releases: list[dict[str, Any]],
    built_stable_versions: set[str],
    built_all_versions: set[str],
) -> tuple[bool, str, bool, bool]:
    """Pick the next upstream release to mirror onto Android.

    Returns ``(should_build, target_ref, publish_release, is_prerelease)``.
    Stable releases take priority over preview releases; ``ui-v*`` tags and drafts are ignored.
    """
    latest_stable: tuple[str, str] | None = None
    latest_preview: tuple[str, str] | None = None
    for rel in upstream_releases:
        if not isinstance(rel, dict) or rel.get("draft"):
            continue
        tag = str(rel.get("tag_name") or "").strip()
        if not tag.startswith("v") or tag.startswith("ui-v"):
            continue
        version = tag.lstrip("v")
        if rel.get("prerelease"):
            if latest_preview is None:
                latest_preview = (tag, version)
        else:
            if latest_stable is None:
                latest_stable = (tag, version)

    if latest_stable and latest_stable[1] not in built_stable_versions:
        return True, latest_stable[0], True, False
    if latest_preview and latest_preview[1] not in built_all_versions:
        return True, latest_preview[0], True, True
    return False, "", False, False


def _write_github_outputs(outputs: dict[str, str], output_file: str | None) -> None:
    if not output_file:
        return
    with open(output_file, "a", encoding="utf-8") as fh:
        for key, value in outputs.items():
            fh.write(f"{key}={value}\n")


def _gh_json(endpoint: str) -> Any:
    res = subprocess.run(["gh", "api", endpoint], capture_output=True, encoding="utf-8")
    if res.returncode != 0:
        return None
    return json.loads(res.stdout)


def _read_manifest_core_version(release_obj: dict[str, Any]) -> str:
    for asset in release_obj.get("assets") or []:
        if asset.get("name") == "android-manifest.json":
            dl_url = asset.get("browser_download_url")
            if dl_url:
                try:
                    with urllib.request.urlopen(dl_url, timeout=15) as resp:
                        data = json.loads(resp.read().decode("utf-8"))
                        return str(data.get("core_version") or "").strip()
                except Exception as exc:
                    print(f"Warning: failed to read manifest: {exc}", file=sys.stderr)
    return ""


def _cmd_decide_sync(args: argparse.Namespace) -> int:
    event = args.event_name
    repo = args.input_repo
    ref = args.input_ref
    publish = str(args.input_publish).lower() == "true"
    prerelease = is_prerelease_ref(ref, str(args.input_prerelease).lower() == "true")

    if event == "repository_dispatch":
        decision = (True, repo, ref, True, prerelease)
    elif event != "schedule":
        decision = (True, repo, ref, publish, prerelease)
    else:
        upstream_list = _gh_json(f"repos/{repo}/releases?per_page=15") or []
        android_list = _gh_json(f"repos/{args.current_repo}/releases?per_page=20") or []
        built_stable: set[str] = set()
        built_all: set[str] = set()
        for rel in android_list:
            if not isinstance(rel, dict) or rel.get("draft"):
                continue
            cv = _read_manifest_core_version(rel)
            if cv:
                built_all.add(cv)
                if not rel.get("prerelease"):
                    built_stable.add(cv)
        should, target_ref, pub, pre = select_upstream_sync_target(
            upstream_list, built_stable, built_all
        )
        decision = (should, repo, target_ref or ref, pub, pre)

    should, target_repo, target_ref, pub, pre = decision
    outputs = {
        "should_build": "true" if should else "false",
        "diceframe_repo": target_repo,
        "diceframe_ref": target_ref,
        "publish_release": "true" if pub else "false",
        "is_prerelease": "true" if pre else "false",
    }
    print(json.dumps(outputs, ensure_ascii=False, indent=2))
    _write_github_outputs(outputs, args.github_output)
    return 0


def _remote_history(repo: str, collection: str) -> list[dict[str, Any]]:
    endpoint = f"repos/{repo}/{collection}?per_page=100"
    try:
        response = subprocess.run(
            ["gh", "api", endpoint, "--paginate", "--slurp"],
            capture_output=True,
            encoding="utf-8",
            timeout=60,
            check=True,
        )
        pages = json.loads(response.stdout)
    except (OSError, subprocess.SubprocessError, ValueError) as exc:
        raise RuntimeError(f"Could not verify Android {collection} history for {repo}; refusing to allocate a revision") from exc
    if not isinstance(pages, list) or not pages or any(not isinstance(page, list) for page in pages):
        raise RuntimeError(f"Invalid Android {collection} history for {repo}")
    rows = [row for page in pages for row in page]
    field = "tag_name" if collection == "releases" else "name"
    if any(not isinstance(row, dict) or not isinstance(row.get(field), str) or not row[field].strip() for row in rows):
        raise RuntimeError(f"Incomplete Android {collection} history for {repo}")
    return rows


def _collect_existing_android_tags(current_repo: str) -> list[str]:
    """Use both complete remote histories, even with a shallow checkout."""
    if not current_repo:
        raise RuntimeError("Cannot verify Android release history without --current-repo")
    tags = {row["name"].strip() for row in _remote_history(current_repo, "tags")}
    tags.update(row["tag_name"].strip() for row in _remote_history(current_repo, "releases"))
    return sorted(tags)


def _cmd_core_meta(args: argparse.Namespace) -> int:
    core_dir = Path(args.core_dir)
    core_ver = parse_core_version(core_dir / "src" / "version.py")
    if args.build_rev is not None:
        build_rev = int(args.build_rev)
    else:
        try:
            existing_tags = _collect_existing_android_tags(args.current_repo)
        except RuntimeError as exc:
            print(str(exc), file=sys.stderr)
            return 1
        build_rev = compute_next_build_rev(core_ver, existing_tags)
    version_code = compute_version_code(core_ver, build_rev)
    sha = subprocess.check_output(
        ["git", "-C", str(core_dir), "rev-parse", "--short", "HEAD"], text=True
    ).strip()
    outputs = {
        "version": core_ver,
        "sha": sha,
        "build_rev": str(build_rev),
        "version_code": str(version_code),
    }
    print(f"DiceFrame core version: {core_ver} ({sha}) -> build_rev={build_rev}, versionCode={version_code}")
    _write_github_outputs(outputs, args.github_output)
    return 0


def _cmd_pydantic_version(args: argparse.Namespace) -> int:
    ver = resolve_pydantic_core_version(Path(args.lock_file))
    print(f"Resolved pydantic-core from lock: {ver or '(latest matching)'}")
    _write_github_outputs({"version": ver}, args.github_output)
    return 0


def _cmd_manifest(args: argparse.Namespace) -> int:
    is_pre = str(args.is_prerelease).lower() == "true" or ("-" in str(args.core_version))
    manifest = build_android_manifest(
        apk_path=Path(args.apk_path),
        apk_name=args.apk_name,
        version_code=args.version_code,
        version_name=args.version_name,
        core_version=args.core_version,
        core_sha=args.core_sha,
        tag=args.tag,
        repo=args.repo,
        is_prerelease=is_pre,
    )
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    rendered = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    out_path.write_text(rendered, encoding="utf-8")
    print(rendered)
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="DiceFrame Android release metadata utilities")
    sub = parser.add_subparsers(dest="command", required=True)

    p_decide = sub.add_parser("decide-sync")
    p_decide.add_argument("--event-name", required=True)
    p_decide.add_argument("--input-repo", default="diceframe/diceframe")
    p_decide.add_argument("--input-ref", default="main")
    p_decide.add_argument("--input-publish", default="false")
    p_decide.add_argument("--input-prerelease", default="false")
    p_decide.add_argument("--current-repo", required=True)
    p_decide.add_argument("--github-output", default=os.environ.get("GITHUB_OUTPUT"))
    p_decide.set_defaults(func=_cmd_decide_sync)

    p_meta = sub.add_parser("core-meta")
    p_meta.add_argument("--core-dir", required=True)
    p_meta.add_argument("--current-repo", default="", help="Android GitHub repo (owner/name) to query existing releases")
    p_meta.add_argument("--build-rev", type=int, default=None, help="Explicit per-patch build revision (1..99)")
    p_meta.add_argument("--github-output", default=os.environ.get("GITHUB_OUTPUT"))
    p_meta.set_defaults(func=_cmd_core_meta)

    p_pyd = sub.add_parser("pydantic-version")
    p_pyd.add_argument("--lock-file", required=True)
    p_pyd.add_argument("--github-output", default=os.environ.get("GITHUB_OUTPUT"))
    p_pyd.set_defaults(func=_cmd_pydantic_version)

    p_man = sub.add_parser("manifest")
    p_man.add_argument("--apk-path", required=True)
    p_man.add_argument("--apk-name", required=True)
    p_man.add_argument("--version-code", type=int, required=True)
    p_man.add_argument("--version-name", required=True)
    p_man.add_argument("--core-version", required=True)
    p_man.add_argument("--core-sha", required=True)
    p_man.add_argument("--tag", required=True)
    p_man.add_argument("--repo", required=True)
    p_man.add_argument("--is-prerelease", default="false")
    p_man.add_argument("--out", required=True)
    p_man.set_defaults(func=_cmd_manifest)

    args = parser.parse_args()
    return int(args.func(args))


if __name__ == "__main__":
    raise SystemExit(main())
