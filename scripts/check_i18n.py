#!/usr/bin/env python3
"""English-first localization audit for diceframe-android.

Policy:
- English (`en` in `HostStrings.kt` and `values/strings.xml`) is the only required
  source language so international contributors never hit a translation barrier.
- Other locales (`zh-CN`, `ja`, `de`, `ru`) are optional overrides and fall back to
  English automatically when missing or blank.
- Any provided translation MUST match English printf-style placeholders (`%s`, `%d`,
  `%.1f`, `%1$s`, ...) to prevent runtime formatting bugs.

Verifies:
1. `values/strings.xml` exists, parses cleanly, has no duplicate/empty keys. Optional
   locale overrides (`values-zh`, `values-ja`, `values-de`, `values-ru`), when present,
   have no malformed XML, empty values, orphan keys, or placeholder mismatches.
2. `HostStrings.kt` has zero duplicate keys, a non-empty `en` entry per key, and
   matching placeholders across every provided optional translation. Supports both
   positional `tr("zh", "en", ...)` and named `tr(en = "...", zh = "...")` calls.
3. Every `HostStrings.t("...")` call site across Kotlin sources references a defined key.
4. Hardcoded CJK string literals outside `HostStrings.kt` stay within `i18n_ratchet.json`.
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

BASE_XML_LOCALE = "values"
OPTIONAL_XML_LOCALES = ("values-zh", "values-ja", "values-de", "values-ru")
POSITIONAL_LANGS = ("zh-CN", "en", "ja", "de", "ru")
NAMED_ARG_TO_LANG = {
    "zh": "zh-CN",
    "en": "en",
    "ja": "ja",
    "de": "de",
    "ru": "ru",
}

# Matches printf placeholders like %s, %d, %.1f, %1$s while skipping literal %%
_FORMAT_SPEC_RE = re.compile(r"%(?:%|\d+\$)?[-+# 0,(]*(?:\d+)?(?:\.\d+)?[a-zA-Z]")
_HOST_CALL_RE = re.compile(r'\bHostStrings\.t\(\s*"([^"]+)"')
_NAMED_ARG_RE = re.compile(r"([a-zA-Z_][a-zA-Z0-9_]*)\s*=\s*")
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


def parse_host_strings_entries(source: str) -> tuple[list[tuple[str, dict[str, str]]], list[str]]:
    """Parse ``"key" to tr(...)`` entries from ``HostStrings.kt``.

    Supports positional calls (`tr("zh", "en", ...)`) and named calls (`tr(en = "...", zh = "...")`).
    """
    cleaned = strip_kotlin_comments(source)
    entries: list[tuple[str, dict[str, str]]] = []
    errors: list[str] = []
    pattern = re.compile(r'"([^"]+)"\s+to\s+tr\s*\(')
    pos = 0
    while True:
        m = pattern.search(cleaned, pos)
        if not m:
            break
        key = m.group(1)
        i = m.end()
        lang_map: dict[str, str] = {}
        positional_idx = 0
        seen_named = False
        closed = False
        n = len(cleaned)
        while i < n:
            while i < n and cleaned[i] in " \t\r\n,":
                i += 1
            if i < n and cleaned[i] == ")":
                i += 1
                closed = True
                break
            named = _NAMED_ARG_RE.match(cleaned, i)
            if named:
                seen_named = True
                arg_name = named.group(1)
                i = named.end()
                if arg_name not in NAMED_ARG_TO_LANG:
                    errors.append(f"HostStrings.kt: unknown named argument '{arg_name}' in tr(...) for key '{key}'")
                    break
                if i >= n or cleaned[i] != '"':
                    errors.append(f"HostStrings.kt: expected string literal for '{arg_name}' in key '{key}'")
                    break
                val, i = _read_quoted_string(cleaned, i)
                target_lang = NAMED_ARG_TO_LANG[arg_name]
                if target_lang in lang_map:
                    errors.append(f"HostStrings.kt: duplicate locale '{target_lang}' for key '{key}'")
                lang_map[target_lang] = val
            elif i < n and cleaned[i] == '"':
                if seen_named:
                    errors.append(f"HostStrings.kt: positional argument after named argument for key '{key}'")
                    break
                val, i = _read_quoted_string(cleaned, i)
                if positional_idx >= len(POSITIONAL_LANGS):
                    errors.append(f"HostStrings.kt: too many positional arguments in tr(...) for key '{key}'")
                    break
                target_lang = POSITIONAL_LANGS[positional_idx]
                positional_idx += 1
                lang_map[target_lang] = val
            else:
                errors.append(f"HostStrings.kt: unexpected token inside tr(...) for key '{key}'")
                closed = True
                break
        if not closed:
            errors.append(f"HostStrings.kt: unterminated tr(...) call for key '{key}'")
        entries.append((key, lang_map))
        pos = i
    return entries, errors


def check_xml_strings(res_dir: Path) -> tuple[list[str], int]:
    """Verify required English `values/strings.xml` and any optional locale override XMLs."""
    errors: list[str] = []
    locale_maps: dict[str, dict[str, str]] = {}

    base_path = res_dir / BASE_XML_LOCALE / "strings.xml"
    if not base_path.is_file():
        return [f"Missing required English strings resource: {base_path.relative_to(REPO_ROOT)}"], 0

    folders_to_check = [BASE_XML_LOCALE] + [
        folder for folder in OPTIONAL_XML_LOCALES if (res_dir / folder / "strings.xml").is_file()
    ]

    for folder in folders_to_check:
        xml_path = res_dir / folder / "strings.xml"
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

    base = locale_maps.get(BASE_XML_LOCALE)
    if base is None:
        return errors, len(folders_to_check)

    base_keys = set(base.keys())
    for folder, entries in locale_maps.items():
        if folder == BASE_XML_LOCALE:
            continue
        keys = set(entries.keys())
        extra = sorted(keys - base_keys)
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
    return errors, len(folders_to_check)


def check_host_strings(host_strings_path: Path, kotlin_dir: Path) -> tuple[list[str], int, dict[str, int]]:
    errors: list[str] = []
    coverage: dict[str, int] = {lang: 0 for lang in POSITIONAL_LANGS}
    if not host_strings_path.is_file():
        return [f"Missing HostStrings.kt at {host_strings_path}"], 0, coverage

    source = host_strings_path.read_text(encoding="utf-8")
    entries, parse_errors = parse_host_strings_entries(source)
    errors.extend(parse_errors)

    if not entries:
        errors.append("HostStrings.kt: failed to parse any localization entries")
        return errors, 0, coverage

    seen: set[str] = set()
    for key, lang_map in entries:
        if key in seen:
            errors.append(f"HostStrings.kt: duplicate key '{key}'")
        seen.add(key)

        en_val = lang_map.get("en", "").strip()
        if not en_val:
            errors.append(f"HostStrings.kt: key '{key}' is missing required English ('en') text")
            continue

        ref_ph = extract_placeholders(en_val)
        for lang_name in POSITIONAL_LANGS:
            val = lang_map.get(lang_name, "").strip()
            if not val:
                continue
            coverage[lang_name] += 1
            if lang_name == "en":
                continue
            cur_ph = extract_placeholders(val)
            if cur_ph != ref_ph:
                errors.append(
                    f"HostStrings.kt: placeholder mismatch for '{key}' ({lang_name}): "
                    f"en has {ref_ph}, {lang_name} has {cur_ph}"
                )

    # Check all HostStrings.t("...") call sites across Kotlin files
    for kt_file in sorted(kotlin_dir.rglob("*.kt")):
        cleaned = strip_kotlin_comments(kt_file.read_text(encoding="utf-8"))
        for match in _HOST_CALL_RE.finditer(cleaned):
            key = match.group(1)
            if key not in seen:
                rel = kt_file.relative_to(REPO_ROOT).as_posix()
                errors.append(f"{rel}: unknown HostStrings.t key '{key}'")

    return errors, len(seen), coverage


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
    xml_errors, xml_locale_count = check_xml_strings(res_dir)
    errors.extend(xml_errors)
    host_errors, host_count, coverage = check_host_strings(host_strings_path, kotlin_dir)
    errors.extend(host_errors)

    raw_cjk = check_hardcoded_cjk_in_kotlin(kotlin_dir)
    budgets = load_ratchet_budgets(ratchet_path)
    ratchet_violations, improvements, total_debt = apply_cjk_ratchet(raw_cjk, budgets)
    errors.extend(ratchet_violations)

    if not errors:
        cov_summary = ", ".join(f"{lang}={coverage[lang]}/{host_count}" for lang in ("en", "zh-CN", "ja", "de", "ru"))
        print(
            f"[check_i18n] OK: {xml_locale_count} XML locale(s) verified (English baseline), "
            f"{host_count} HostStrings keys ({cov_summary}), "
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
