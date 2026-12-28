#!/usr/bin/env python3
"""Repository hygiene, security invariant, and JS Bridge contract auditor for diceframe-android."""

from __future__ import annotations

from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

from check_i18n import strip_kotlin_comments


REPO_ROOT = Path(__file__).resolve().parent.parent
MANIFEST_PATH = REPO_ROOT / "app" / "src" / "main" / "AndroidManifest.xml"
FILE_PATHS_XML = REPO_ROOT / "app" / "src" / "main" / "res" / "xml" / "file_paths.xml"
APP_GRADLE_PATH = REPO_ROOT / "app" / "build.gradle.kts"
KOTLIN_DIR = REPO_ROOT / "app" / "src" / "main" / "kotlin"
ARCH_DOC_PATH = REPO_ROOT / "docs" / "ARCHITECTURE.md"

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

FORBIDDEN_SUFFIXES = (".apk", ".aab", ".p12", ".jks", ".keystore")
FORBIDDEN_PREFIXES = (
    "dist-apk/",
    "wheels/",
    "app/src/main/python/src/",
)
FORBIDDEN_EXACT = {
    "app/src/main/assets/diceframe_assets.zip",
    "app/src/main/assets/diceframe_assets.sha256",
}

_CAPABILITY_ENTRY_RE = re.compile(r"\b(\w+Capability)::class\.java\.name\b")
_DOC_CAPABILITY_ROW_RE = re.compile(r"^\|\s*`(\w+Capability)`", re.MULTILINE)


def check_tracked_files(repo_root: Path = REPO_ROOT) -> list[str]:
    if not (repo_root / ".git").exists():
        return []
    res = subprocess.run(
        ["git", "-C", str(repo_root), "ls-files"],
        capture_output=True,
        text=True,
        check=True,
    )
    errors: list[str] = []
    for raw_line in res.stdout.splitlines():
        path = raw_line.strip().replace("\\", "/")
        if not path:
            continue
        if path in FORBIDDEN_EXACT or any(path.startswith(p) for p in FORBIDDEN_PREFIXES):
            errors.append(f"Forbidden generated/synced artifact tracked in git: {path}")
        elif path.lower().endswith(FORBIDDEN_SUFFIXES):
            errors.append(f"Forbidden binary/keystore tracked in git: {path}")
    return errors


def check_manifest_security(manifest_path: Path = MANIFEST_PATH) -> list[str]:
    errors: list[str] = []
    if not manifest_path.is_file():
        return [f"Missing AndroidManifest.xml at {manifest_path}"]
    root = ET.parse(manifest_path).getroot()
    app = root.find("application")
    if app is None:
        return ["AndroidManifest.xml missing <application> element"]

    if app.attrib.get(f"{ANDROID_NS}allowBackup") != "false":
        errors.append('AndroidManifest.xml must keep android:allowBackup="false"')
    if app.attrib.get(f"{ANDROID_NS}debuggable") == "true":
        errors.append('AndroidManifest.xml must not hardcode android:debuggable="true"')

    for service in app.findall("service"):
        name = service.attrib.get(f"{ANDROID_NS}name", "")
        exported = service.attrib.get(f"{ANDROID_NS}exported")
        permission = service.attrib.get(f"{ANDROID_NS}permission", "")
        # Android HCE services must be exported=true gated by BIND_NFC_SERVICE.
        if exported == "true" and permission == "android.permission.BIND_NFC_SERVICE":
            continue
        if exported != "false":
            errors.append(f'Service {name} must keep android:exported="false" (unless gated by BIND_NFC_SERVICE)')

    for provider in app.findall("provider"):
        name = provider.attrib.get(f"{ANDROID_NS}name", "")
        if provider.attrib.get(f"{ANDROID_NS}exported") != "false":
            errors.append(f'Provider {name} must keep android:exported="false"')

    return errors


def check_file_provider_paths(file_paths_xml: Path = FILE_PATHS_XML) -> list[str]:
    errors: list[str] = []
    if not file_paths_xml.is_file():
        return [f"Missing file_paths.xml at {file_paths_xml}"]
    root = ET.parse(file_paths_xml).getroot()
    allowed_paths = {"updates/", "exports/", "shared/"}
    for child in root:
        if child.tag != "cache-path":
            errors.append(
                f"file_paths.xml exposes non-cache tag <{child.tag}>; only <cache-path> is permitted"
            )
            continue
        rel_path = child.attrib.get("path", "")
        if rel_path not in allowed_paths:
            errors.append(
                f"file_paths.xml exposes unexpected cache path {rel_path!r} (allowed: {sorted(allowed_paths)})"
            )
    return errors


def extract_registered_capabilities(kotlin_dir: Path = KOTLIN_DIR) -> set[str]:
    catalog = kotlin_dir / "com" / "diceframe" / "app" / "capabilities" / "CapabilityCatalog.kt"
    if not catalog.is_file():
        return set()
    content = strip_kotlin_comments(catalog.read_text(encoding="utf-8"))
    return {match.group(1) for match in _CAPABILITY_ENTRY_RE.finditer(content)}


def extract_documented_capabilities(arch_doc: Path = ARCH_DOC_PATH) -> set[str]:
    text = arch_doc.read_text(encoding="utf-8")
    sec_start = text.find("### 4.1")
    if sec_start == -1:
        return set()
    sec_end = text.find("### 4.2", sec_start)
    section = text[sec_start:] if sec_end == -1 else text[sec_start:sec_end]
    return {m.group(1) for m in _DOC_CAPABILITY_ROW_RE.finditer(section)}


def check_capability_docs(kotlin_dir: Path = KOTLIN_DIR, arch_doc: Path = ARCH_DOC_PATH) -> tuple[list[str], set[str]]:
    modules = extract_registered_capabilities(kotlin_dir)
    errors: list[str] = []
    if not modules:
        return ["No registered capability modules found in CapabilityCatalog.kt"], modules
    if not arch_doc.is_file():
        return [f"Missing architecture doc: {arch_doc}"], modules

    documented = extract_documented_capabilities(arch_doc)
    for mod in sorted(modules - documented):
        errors.append(
            f"Capability module '{mod}' is registered in CapabilityCatalog.kt but missing from docs/ARCHITECTURE.md (§4.1)"
        )
    for stale in sorted(documented - modules):
        errors.append(
            f"docs/ARCHITECTURE.md (§4.1) documents non-existent capability module '{stale}'"
        )
    return errors, modules


def check_gradle_invariants(gradle_path: Path = APP_GRADLE_PATH) -> list[str]:
    errors: list[str] = []
    if not gradle_path.is_file():
        return [f"Missing app/build.gradle.kts at {gradle_path}"]
    text = strip_kotlin_comments(gradle_path.read_text(encoding="utf-8"))
    if 'applicationId = "com.diceframe.app"' not in text:
        errors.append('app/build.gradle.kts must keep applicationId = "com.diceframe.app"')
    if "minSdk = 26" not in text:
        errors.append("app/build.gradle.kts must keep minSdk = 26")
    if '"arm64-v8a"' not in text:
        errors.append('app/build.gradle.kts must keep abiFilters including "arm64-v8a"')
    if "abortOnError = false" in text:
        errors.append("app/build.gradle.kts must not silence Android Lint with abortOnError = false")
    return errors


def run_audit(repo_root: Path = REPO_ROOT) -> list[str]:
    errors: list[str] = []
    errors.extend(check_tracked_files(repo_root))
    errors.extend(check_manifest_security(repo_root / "app" / "src" / "main" / "AndroidManifest.xml"))
    errors.extend(check_file_provider_paths(repo_root / "app" / "src" / "main" / "res" / "xml" / "file_paths.xml"))
    cap_errors, modules = check_capability_docs(
        repo_root / "app" / "src" / "main" / "kotlin",
        repo_root / "docs" / "ARCHITECTURE.md",
    )
    errors.extend(cap_errors)
    errors.extend(check_gradle_invariants(repo_root / "app" / "build.gradle.kts"))
    if not errors:
        print(
            f"[check_repo_hygiene] OK: git hygiene clean, Manifest/FileProvider/Gradle invariants valid, "
            f"{len(modules)} registered capability modules documented."
        )
    return errors


def main() -> int:
    errors = run_audit()
    if errors:
        print("[check_repo_hygiene] FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
