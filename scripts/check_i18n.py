#!/usr/bin/env python3
"""5-language localization audit for diceframe-android.

Verifies:
1. All 5 Android resource files (values, values-zh, values-ja, values-de, values-ru)
   exist, parse cleanly, share identical string keys, have non-empty values, and use
   consistent format placeholders.
2. ``HostStrings.kt`` has zero duplicate keys, exactly 5 non-empty locales per entry,
   and matching printf-style placeholders across all 5 languages.
3. Every ``HostStrings.t("...")`` call site across Kotlin sources references a defined key.
4. No hardcoded CJK UI strings exist in Kotlin string literals outside ``HostStrings.kt``.
"""

from __future__ import annotations

from collections import Counter
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


REPO_ROOT = Path(__file__).resolve().parent.parent
RES_DIR = REPO_ROOT / "app" / "src" / "main" / "res"
KOTLIN_DIR = REPO_ROOT / "app" / "src" / "main" / "kotlin"
HOST_STRINGS_PATH = KOTLIN_DIR / "com" / "diceframe" / "app" / "HostStrings.kt"
RATCHET_PATH = REPO_ROOT / "config" / "i18n_ratchet.json"

REQUIRED_XML_LOCALES = ("values", "values-zh", "values-ja", "values-de", "values-ru")
LANG_NAMES = ("zh-CN", "en", "ja", "de", "ru")

# Matches printf placeholders like %s, %d, %.1f, %1$s while skipping literal %%
_FORMAT_SPEC_RE = re.compile(r"%(?:%|\d+\$)?[-+# 0,(]*(?:\d+)?(?:\.\d+)?[a-zA-Z]")
_HOST_CALL_RE = re.compile(r'\bHostStrings\.t\(\s*"([^"]+)"')
_CJK_RE = re.compile(r"[\u4e00-\u9fff]")


def extract_placeholders(text: str) -> list[str]:
    specs: list[str] = []
    idx = 0
    while idx < len(text):
        if text[idx] == "%":
            if idx + 1 < len(text) and text[idx + 1] == "%":
                idx += 2
                continue
            m = _FORMAT_SPEC_RE.match(text, idx)
            if m:
                specs.append(m.group(0))
                idx = m.end()
                continue
        idx += 1
    return specs


def strip_kotlin_comments(source: str) -> str:
    """Remove // and /* ... */ comments while preserving normal, raw (\"\"\"), and char literals."""
    out: list[str] = []
    i = 0
    n = len(source)
    while i < n:
        ch = source[i]
        # Raw triple-quoted string literal """..."""
        if source.startswith('"""', i):
            end = source.find('"""', i + 3)
            if end == -1:
                out.append(source[i:])
                break
            out.append(source[i : end + 3])
            i = end + 3
            continue
        # Regular double-quoted string literal
        if ch == '"':
            out.append(ch)
            i += 1
            while i < n:
                c = source[i]
                out.append(c)
                if c == "\\" and i + 1 < n:
                    out.append(source[i + 1])
                    i += 2
                    continue
                i += 1
                if c == '"':
                    break
            continue
        # Character literal (e.g. '"', '/', '\'')
        if ch == "'":
            out.append(ch)
            i += 1
            while i < n:
                c = source[i]
                out.append(c)
                if c == "\\" and i + 1 < n:
                    out.append(source[i + 1])
                    i += 2
                    continue
                i += 1
                if c == "'" or c == "\n":
                    break
            continue
        if ch == "/" and i + 1 < n and source[i + 1] == "/":
            i += 2
            while i < n and source[i] != "\n":
                i += 1
            continue
        if ch == "/" and i + 1 < n and source[i + 1] == "*":
            depth = 1
            i += 2
            while i < n and depth > 0:
                if source[i] == "/" and i + 1 < n and source[i + 1] == "*":
                    depth += 1
                    i += 2
                elif source[i] == "*" and i + 1 < n and source[i + 1] == "/":
                    depth -= 1
                    i += 2
                else:
                    if source[i] == "\n":
                        out.append("\n")
                    i += 1
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def _read_quoted_string(source: str, start: int) -> tuple[str, int]:
    """Read a double-quoted Kotlin string starting at ``source[start] == '"'``."""
    assert source[start] == '"'
    buf: list[str] = []
    i = start + 1
    n = len(source)
    while i < n:
        ch = source[i]
        if ch == "\\" and i + 1 < n:
            nxt = source[i + 1]
            escape_map = {"n": "\n", "t": "\t", "r": "\r", '"': '"', "\\": "\\"}
            buf.append(escape_map.get(nxt, nxt))
            i += 2
            continue
        if ch == '"':
            return "".join(buf), i + 1
        buf.append(ch)
        i += 1
    raise ValueError(f"Unterminated string literal at offset {start}")


def parse_host_strings_entries(source: str) -> tuple[list[tuple[str, list[str]]], list[str]]:
    """Parse ``"key" to tr("zh", "en", "ja", "de", "ru")`` entries from ``HostStrings.kt``."""
    cleaned = strip_kotlin_comments(source)
    entries: list[tuple[str, list[str]]] = []
    errors: list[str] = []
    pattern = re.compile(r'"([^"]+)"\s+to\s+tr\s*\(')
    pos = 0
    while True:
        m = pattern.search(cleaned, pos)
        if not m:
            break
        key = m.group(1)
        i = m.end()
        args: list[str] = []
        n = len(cleaned)
        while i < n:
            while i < n and cleaned[i] in " \t\r\n,":
                i += 1
            if i < n and cleaned[i] == ")":
                i += 1
                break
            if i < n and cleaned[i] == '"':
                val, i = _read_quoted_string(cleaned, i)
                args.append(val)
            else:
                errors.append(f"HostStrings.kt: unexpected token inside tr(...) for key '{key}'")
                break
        entries.append((key, args))
        pos = i
    return entries, errors


def check_xml_strings(res_dir: Path) -> list[str]:
    errors: list[str] = []
    locale_maps: dict[str, dict[str, str]] = {}

    for folder in REQUIRED_XML_LOCALES:
        xml_path = res_dir / folder / "strings.xml"
        if not xml_path.is_file():
            errors.append(f"Missing Android strings resource: {xml_path.relative_to(REPO_ROOT)}")
            continue
        try:
            root = ET.parse(xml_path).getroot()
        except ET.ParseError as exc:
            errors.append(f"Malformed XML in {xml_path.relative_to(REPO_ROOT)}: {exc}")
            continue
        entries: dict[str, str] = {}
        for elem in root.findall("string"):
            name = elem.attrib.get("name", "").strip()
            value = (elem.text or "").strip()
            if not name:
                errors.append(f"Empty <string name> in {xml_path.relative_to(REPO_ROOT)}")
                continue
            if name in entries:
                errors.append(f"Duplicate XML string key '{name}' in {folder}/strings.xml")
            if not value:
                errors.append(f"Empty XML string value for '{name}' in {folder}/strings.xml")
            entries[name] = value
        locale_maps[folder] = entries

    base = locale_maps.get("values")
    if base is None:
        return errors

    base_keys = set(base.keys())
    for folder, entries in locale_maps.items():
        if folder == "values":
            continue
        keys = set(entries.keys())
        missing = sorted(base_keys - keys)
        extra = sorted(keys - base_keys)
        if missing:
            errors.append(f"{folder}/strings.xml missing keys: {', '.join(missing)}")
        if extra:
            errors.append(f"{folder}/strings.xml has extra keys not in values/strings.xml: {', '.join(extra)}")
        for key in sorted(base_keys & keys):
            base_ph = Counter(extract_placeholders(base[key]))
            loc_ph = Counter(extract_placeholders(entries[key]))
            if base_ph != loc_ph:
                errors.append(
                    f"{folder}/strings.xml placeholder mismatch for '{key}': "
                    f"expected {dict(base_ph)}, got {dict(loc_ph)}"
                )
    return errors


def check_host_strings(host_strings_path: Path, kotlin_dir: Path) -> tuple[list[str], int]:
    errors: list[str] = []
    if not host_strings_path.is_file():
        return [f"Missing HostStrings.kt at {host_strings_path}"], 0

    source = host_strings_path.read_text(encoding="utf-8")
    entries, parse_errors = parse_host_strings_entries(source)
    errors.extend(parse_errors)

    if not entries:
        errors.append("HostStrings.kt: failed to parse any localization entries")
        return errors, 0

    seen: set[str] = set()
    for key, values in entries:
        if key in seen:
            errors.append(f"HostStrings.kt: duplicate key '{key}'")
        seen.add(key)
        if len(values) != len(LANG_NAMES):
            errors.append(
                f"HostStrings.kt: key '{key}' has {len(values)} translations (expected {len(LANG_NAMES)})"
            )
            continue
        for lang_name, val in zip(LANG_NAMES, values, strict=True):
            if not val.strip():
                errors.append(f"HostStrings.kt: key '{key}' has empty translation for {lang_name}")
        ref_ph = extract_placeholders(values[0])
        for lang_name, val in zip(LANG_NAMES[1:], values[1:], strict=True):
            cur_ph = extract_placeholders(val)
            if cur_ph != ref_ph:
                errors.append(
                    f"HostStrings.kt: placeholder mismatch for '{key}' ({lang_name}): "
                    f"zh-CN has {ref_ph}, {lang_name} has {cur_ph}"
                )

    # Check all HostStrings.t("...") call sites across Kotlin files
    for kt_file in sorted(kotlin_dir.rglob("*.kt")):
        cleaned = strip_kotlin_comments(kt_file.read_text(encoding="utf-8"))
        for match in _HOST_CALL_RE.finditer(cleaned):
            key = match.group(1)
            if key not in seen:
                rel = kt_file.relative_to(REPO_ROOT).as_posix()
                errors.append(f"{rel}: unknown HostStrings.t key '{key}'")

    return errors, len(seen)


def check_hardcoded_cjk_in_kotlin(kotlin_dir: Path) -> list[str]:
    """Fail if any Kotlin string literal outside HostStrings.kt contains CJK characters."""
    errors: list[str] = []
    for kt_file in sorted(kotlin_dir.rglob("*.kt")):
        if kt_file.name == "HostStrings.kt":
            continue
        cleaned = strip_kotlin_comments(kt_file.read_text(encoding="utf-8"))
        i = 0
        n = len(cleaned)
        line_no = 1
        while i < n:
            ch = cleaned[i]
            if ch == "\n":
                line_no += 1
                i += 1
                continue
            if cleaned.startswith('"""', i):
                end = cleaned.find('"""', i + 3)
                next_i = n if end == -1 else end + 3
                val = cleaned[i + 3 : next_i - 3] if end != -1 else cleaned[i + 3 :]
                if _CJK_RE.search(val):
                    rel = kt_file.relative_to(REPO_ROOT).as_posix()
                    errors.append(f"{rel}:{line_no}: hardcoded CJK raw string literal outside HostStrings.kt")
                line_no += cleaned[i:next_i].count("\n")
                i = next_i
                continue
            if ch == "'":
                i += 1
                while i < n:
                    if cleaned[i] == "\\" and i + 1 < n:
                        i += 2
                        continue
                    if cleaned[i] == "\n":
                        line_no += 1
                        i += 1
                        break
                    if cleaned[i] == "'":
                        i += 1
                        break
                    i += 1
                continue
            if ch == '"':
                val, next_i = _read_quoted_string(cleaned, i)
                if _CJK_RE.search(val):
                    rel = kt_file.relative_to(REPO_ROOT).as_posix()
                    errors.append(f"{rel}:{line_no}: hardcoded CJK string literal outside HostStrings.kt: {val!r}")
                line_no += cleaned[i:next_i].count("\n")
                i = next_i
                continue
            i += 1
    return errors


def load_ratchet_budgets(ratchet_path: Path = RATCHET_PATH) -> dict[str, int]:
    if not ratchet_path.is_file():
        return {}
    data = json.loads(ratchet_path.read_text(encoding="utf-8"))
    raw = data.get("files") if isinstance(data, dict) else {}
    if not isinstance(raw, dict):
        return {}
    return {str(k).replace("\\", "/"): int(v) for k, v in raw.items()}


def apply_cjk_ratchet(
    raw_findings: list[str],
    budgets: dict[str, int],
) -> tuple[list[str], list[str], int]:
    """Enforce per-file ratchet budgets on hardcoded CJK findings.

    Returns ``(violations, improvements, total_debt)``.
    Any file not in ``budgets`` has an implicit budget of 0.
    """
    by_file: dict[str, list[str]] = {}
    for finding in raw_findings:
        rel_path = finding.split(":", 1)[0].replace("\\", "/")
        by_file.setdefault(rel_path, []).append(finding)

    violations: list[str] = []
    improvements: list[str] = []
    total_debt = sum(len(items) for items in by_file.values())

    for rel_path in sorted(by_file):
        items = by_file[rel_path]
        budget = budgets.get(rel_path, 0)
        if len(items) > budget:
            violations.append(
                f"{rel_path}: {len(items)} hardcoded CJK literals exceeds ratchet budget {budget} "
                "(move new user-facing strings to HostStrings.kt)"
            )
            violations.extend(items[:5])
            if len(items) > 5:
                violations.append(f"  ... ({len(items) - 5} more in {rel_path})")

    for rel_path, budget in sorted(budgets.items()):
        actual = len(by_file.get(rel_path, []))
        if actual < budget:
            improvements.append(f"{rel_path}: {budget} -> {actual} (you can tighten config/i18n_ratchet.json)")

    return violations, improvements, total_debt


def run_audit(
    res_dir: Path = RES_DIR,
    kotlin_dir: Path = KOTLIN_DIR,
    host_strings_path: Path = HOST_STRINGS_PATH,
    ratchet_path: Path = RATCHET_PATH,
) -> list[str]:
    errors: list[str] = []
    errors.extend(check_xml_strings(res_dir))
    host_errors, host_count = check_host_strings(host_strings_path, kotlin_dir)
    errors.extend(host_errors)

    raw_cjk = check_hardcoded_cjk_in_kotlin(kotlin_dir)
    budgets = load_ratchet_budgets(ratchet_path)
    ratchet_violations, improvements, total_debt = apply_cjk_ratchet(raw_cjk, budgets)
    errors.extend(ratchet_violations)

    if not errors:
        print(
            f"[check_i18n] OK: 5 XML locales synced, {host_count} HostStrings keys x 5 locales verified, "
            f"hardcoded CJK ratchet within budget ({total_debt}/{sum(budgets.values())})."
        )
        for tip in improvements:
            print(f"[check_i18n] TIP (debt reduced): {tip}")
    return errors


def main() -> int:
    errors = run_audit()
    if errors:
        print("[check_i18n] FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
