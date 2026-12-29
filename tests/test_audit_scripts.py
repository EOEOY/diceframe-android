"""Unit tests for scripts/check_i18n.py and scripts/check_repo_hygiene.py."""

from __future__ import annotations

from pathlib import Path

import check_i18n
import check_repo_hygiene


def test_extract_placeholders_skips_escaped_percent() -> None:
    assert check_i18n.extract_placeholders("已下载 %.1f / %.1f MB (%d%%)") == ["%.1f", "%.1f", "%d"]
    assert check_i18n.extract_placeholders("Ready: %1$s") == ["%1$s"]


def test_strip_kotlin_comments_preserves_strings_with_slashes() -> None:
    src = 'val url = "https://example.com" // 注释里的中文\n/* 块注释 */\nval ok = true\n'
    cleaned = check_i18n.strip_kotlin_comments(src)
    assert "https://example.com" in cleaned
    assert "注释" not in cleaned
    assert "块注释" not in cleaned


def test_check_hardcoded_cjk_detects_string_but_ignores_comments(tmp_path: Path) -> None:
    (tmp_path / "Clean.kt").write_text('// 中文注释允许\nval x = "Hello"\n', encoding="utf-8")
    (tmp_path / "Bad.kt").write_text('val msg = "硬编码中文"\n', encoding="utf-8")

    # Monkeypatch REPO_ROOT for clean relative paths in error messages
    orig_root = check_i18n.REPO_ROOT
    check_i18n.REPO_ROOT = tmp_path
    try:
        errors = check_i18n.check_hardcoded_cjk_in_kotlin(tmp_path)
    finally:
        check_i18n.REPO_ROOT = orig_root

    assert len(errors) == 1
    assert "Bad.kt:1" in errors[0]


def test_check_file_provider_paths_blocks_files_path(tmp_path: Path) -> None:
    bad_xml = tmp_path / "file_paths.xml"
    bad_xml.write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<paths><files-path name="bad" path="." /></paths>\n',
        encoding="utf-8",
    )
    errors = check_repo_hygiene.check_file_provider_paths(bad_xml)
    assert any("non-cache tag" in e for e in errors)


def test_check_manifest_security_blocks_allow_backup_true(tmp_path: Path) -> None:
    bad_manifest = tmp_path / "AndroidManifest.xml"
    bad_manifest.write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '  <application android:allowBackup="true" android:debuggable="true">\n'
        '    <service android:name=".S" android:exported="true" />\n'
        '  </application>\n'
        '</manifest>\n',
        encoding="utf-8",
    )
    errors = check_repo_hygiene.check_manifest_security(bad_manifest)
    assert any("allowBackup" in e for e in errors)
    assert any("debuggable" in e for e in errors)
    assert any("exported" in e for e in errors)


def test_check_hardcoded_cjk_handles_char_literals_and_raw_strings(tmp_path: Path) -> None:
    (tmp_path / "Safe.kt").write_text(
        'val q = \'"\'\nval slash = \'/\'\nval raw = """hello // not comment"""\n// 中文注释\n',
        encoding="utf-8",
    )
    (tmp_path / "BadRaw.kt").write_text('val raw = """包含中文"""\n', encoding="utf-8")

    orig_root = check_i18n.REPO_ROOT
    check_i18n.REPO_ROOT = tmp_path
    try:
        errors = check_i18n.check_hardcoded_cjk_in_kotlin(tmp_path)
    finally:
        check_i18n.REPO_ROOT = orig_root

    assert len(errors) == 1
    assert "BadRaw.kt:1" in errors[0]


def test_check_manifest_security_allows_bind_nfc_hce_service(tmp_path: Path) -> None:
    ok_manifest = tmp_path / "AndroidManifest.xml"
    ok_manifest.write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '  <application android:allowBackup="false">\n'
        '    <service android:name=".DiceFrameService" android:exported="false" />\n'
        '    <service android:name=".DiceFrameHceService" android:exported="true" '
        'android:permission="android.permission.BIND_NFC_SERVICE" />\n'
        '    <provider android:name=".FP" android:exported="false" />\n'
        '  </application>\n'
        '</manifest>\n',
        encoding="utf-8",
    )
    assert check_repo_hygiene.check_manifest_security(ok_manifest) == []


def test_check_capability_docs_is_bidirectional_and_ignores_comments(tmp_path: Path) -> None:
    cap_dir = tmp_path / "kt" / "com" / "diceframe" / "app" / "capabilities"
    cap_dir.mkdir(parents=True)
    (cap_dir / "CapabilityCatalog.kt").write_text(
        "// FakeCapability::class.java.name\n"
        "val REGISTERED_MODULES = listOf(\n"
        "    RealCapability::class.java.name,\n"
        ")\n",
        encoding="utf-8",
    )
    arch = tmp_path / "ARCHITECTURE.md"
    arch.write_text(
        "### 4.1 Capabilities\n"
        "| `RealCapability` | ok |\n"
        "| `GhostCapability` | stale |\n"
        "### 4.2 Next\n",
        encoding="utf-8",
    )
    errors, modules = check_repo_hygiene.check_capability_docs(tmp_path / "kt", arch)
    assert modules == {"RealCapability"}
    assert len(errors) == 1
    assert "GhostCapability" in errors[0]


def test_check_gradle_invariants_ignores_comments(tmp_path: Path) -> None:
    gradle_file = tmp_path / "build.gradle.kts"
    gradle_file.write_text(
        '// never use abortOnError = false\n'
        'applicationId = "com.diceframe.app"\n'
        'minSdk = 26\n'
        'abiFilters += listOf("arm64-v8a")\n'
        'abortOnError = true\n',
        encoding="utf-8",
    )
    assert check_repo_hygiene.check_gradle_invariants(gradle_file) == []


def test_cjk_ratchet_blocks_growth_and_reports_debt_reduction() -> None:
    findings = [
        "app/src/main/kotlin/A.kt:10: hardcoded",
        "app/src/main/kotlin/A.kt:12: hardcoded",
        "app/src/main/kotlin/NewFile.kt:5: hardcoded",
    ]
    violations, improvements, total = check_i18n.apply_cjk_ratchet(
        findings,
        {"app/src/main/kotlin/A.kt": 3},
    )
    assert total == 3
    assert any("NewFile.kt" in v and "budget 0" in v for v in violations)
    assert any("A.kt: 3 -> 2" in tip for tip in improvements)


def test_check_host_strings_allows_english_only_and_catches_placeholder_mismatch(tmp_path: Path) -> None:
    kt_dir = tmp_path / "kt"
    kt_dir.mkdir()
    host = kt_dir / "HostStrings.kt"
    host.write_text(
        'object HostStrings {\n'
        '  private val TABLE = mapOf(\n'
        '    "en_only" to tr(en = "Clear %d files"),\n'
        '    "bilingual" to tr("清理 %d 个文件", "Clear %d files"),\n'
        '    "named_pair" to tr(en = "Hello %s", zh = "你好 %s"),\n'
        '  )\n'
        '}\n',
        encoding="utf-8",
    )
    (kt_dir / "Usage.kt").write_text('val a = HostStrings.t("en_only", 2)\n', encoding="utf-8")

    orig_root = check_i18n.REPO_ROOT
    check_i18n.REPO_ROOT = tmp_path
    try:
        errors, count, cov = check_i18n.check_host_strings(host, kt_dir)
    finally:
        check_i18n.REPO_ROOT = orig_root

    assert errors == []
    assert count == 3
    assert cov["en"] == 3
    assert cov["zh-CN"] == 2
    assert cov["ja"] == 0

    # Missing English or mismatched placeholder must still fail.
    bad_host = kt_dir / "BadHost.kt"
    bad_host.write_text(
        'object HostStrings {\n'
        '  private val TABLE = mapOf(\n'
        '    "no_en" to tr(zh = "仅中文"),\n'
        '    "bad_ph" to tr(en = "Hello %s", ja = "こんにちは %d"),\n'
        '  )\n'
        '}\n',
        encoding="utf-8",
    )
    orig_root = check_i18n.REPO_ROOT
    check_i18n.REPO_ROOT = tmp_path
    try:
        bad_errors, _, _ = check_i18n.check_host_strings(bad_host, kt_dir)
    finally:
        check_i18n.REPO_ROOT = orig_root

    assert any("no_en" in e and "English" in e for e in bad_errors)
    assert any("bad_ph" in e and "placeholder mismatch" in e for e in bad_errors)


def test_check_xml_strings_allows_partial_overrides_but_blocks_orphans_and_bad_placeholders(tmp_path: Path) -> None:
    res = tmp_path / "res"
    (res / "values").mkdir(parents=True)
    (res / "values-zh").mkdir(parents=True)
    (res / "values" / "strings.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<resources>\n'
        '  <string name="app_name">DiceFrame</string>\n'
        '  <string name="ready">Ready: %1$s</string>\n'
        '</resources>\n',
        encoding="utf-8",
    )
    # Partial translation (only translates "ready", omits "app_name") should pass.
    (res / "values-zh" / "strings.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<resources>\n'
        '  <string name="ready">就绪：%1$s</string>\n'
        '</resources>\n',
        encoding="utf-8",
    )

    orig_root = check_i18n.REPO_ROOT
    check_i18n.REPO_ROOT = tmp_path
    try:
        ok_errors, locale_count = check_i18n.check_xml_strings(res)
    finally:
        check_i18n.REPO_ROOT = orig_root

    assert ok_errors == []
    assert locale_count == 2

    # Extra orphan key and placeholder mismatch must fail.
    (res / "values-zh" / "strings.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<resources>\n'
        '  <string name="ready">就绪：%1$d</string>\n'
        '  <string name="ghost_key">幽灵</string>\n'
        '</resources>\n',
        encoding="utf-8",
    )
    orig_root = check_i18n.REPO_ROOT
    check_i18n.REPO_ROOT = tmp_path
    try:
        bad_errors, _ = check_i18n.check_xml_strings(res)
    finally:
        check_i18n.REPO_ROOT = orig_root

    assert any("ghost_key" in e for e in bad_errors)
    assert any("placeholder mismatch" in e for e in bad_errors)
