"""Standalone unit tests for app/src/main/python/android_server.py (no core-src required)."""

from __future__ import annotations

import json
import logging
import os
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import pytest

import android_server


def test_inject_polyfill_into_html_is_idempotent() -> None:
    raw = '<!doctype html><html><head lang="en"><title>DF</title></head><body></body></html>'
    injected = android_server._inject_polyfill_into_html(raw)
    assert 'data-df-android-polyfill="1"' in injected
    assert "Promise.withResolvers" in injected
    assert "syncSystemBars" in injected
    assert "syncLocale" in injected
    assert injected.index("data-df-android-polyfill") < injected.index("<title>")
    # Running a second time must not double-inject
    assert android_server._inject_polyfill_into_html(injected) == injected


def test_inject_polyfill_without_head_prepends() -> None:
    injected = android_server._inject_polyfill_into_html("<div>hi</div>")
    assert injected.startswith('<script data-df-android-polyfill="1">')


def test_ensure_local_owner_token_persists_across_calls(tmp_path: Path) -> None:
    first = android_server._ensure_local_owner_token(tmp_path)
    second = android_server._ensure_local_owner_token(tmp_path)
    assert len(first) >= 16
    assert first == second
    assert (tmp_path / android_server._LOCAL_TOKEN_FILENAME).read_text(encoding="utf-8").strip() == first


def test_candidate_ports_prefer_stable_loopback_range() -> None:
    srv = android_server.EmbeddedDiceFrameServer()
    ports = srv._candidate_ports(-1)
    assert ports[0] == android_server.PREFERRED_PORT_START
    assert ports[-2] == android_server.PREFERRED_PORT_END
    assert ports[-1] == 0
    assert srv._candidate_ports(0) == [0]
    custom = srv._candidate_ports(19000)
    assert custom[0] == 19000
    assert custom[1] == android_server.PREFERRED_PORT_START
    assert custom[-1] == 0


def test_bootstrap_ticket_is_single_use() -> None:
    srv = android_server.EmbeddedDiceFrameServer()
    with srv._lock:
        srv._state = "ready"
        srv._url = "http://127.0.0.1:18765"
        status = srv._mint_ready_status_locked()

    parsed = urlparse(status["bootstrap_url"])
    assert parsed.path == android_server._BOOTSTRAP_PATH
    ticket = parse_qs(parsed.query)["ticket"][0]

    assert srv._consume_ticket(ticket) is True
    assert srv._consume_ticket(ticket) is False
    assert srv._consume_ticket("") is False
    assert srv._consume_ticket("invalid-ticket") is False


def test_selinux_os_link_fallback_preserves_exclusive_semantics(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    def _deny_link(src, dst, *a, **kw):  # type: ignore[no-untyped-def]
        raise PermissionError(13, "SELinux denied", str(src))

    monkeypatch.setattr(os, "link", _deny_link)
    monkeypatch.setattr(android_server, "_OS_LINK_PATCHED", False)

    android_server._install_android_os_link_fallback(logging.getLogger("test.android"))

    src1 = tmp_path / "a.tmp"
    dst = tmp_path / "server_identity.json"
    src1.write_text('{"id":"srv-1"}', encoding="utf-8")
    os.link(src1, dst)
    assert dst.read_text(encoding="utf-8") == '{"id":"srv-1"}'

    src2 = tmp_path / "b.tmp"
    src2.write_text('{"id":"srv-2"}', encoding="utf-8")
    with pytest.raises(FileExistsError):
        os.link(src2, dst)
    # Original destination must remain untouched
    assert dst.read_text(encoding="utf-8") == '{"id":"srv-1"}'


def test_reset_ui_bundle_only_removes_bundle_pointers(tmp_path: Path) -> None:
    bundles = tmp_path / "ui_bundles"
    bundles.mkdir()
    (bundles / "active.json").write_text("{}", encoding="utf-8")
    (bundles / ".remote_cache.json").write_text("{}", encoding="utf-8")
    (bundles / "v3-snapshot.zip").write_bytes(b"keep-archive")
    save_file = tmp_path / "saves.db"
    save_file.write_bytes(b"precious-user-save")

    res = json.loads(android_server.reset_ui_bundle(str(tmp_path)))
    assert res["ok"] is True
    assert set(res["removed"]) == {"active.json", ".remote_cache.json"}
    assert not (bundles / "active.json").exists()
    assert not (bundles / ".remote_cache.json").exists()
    assert (bundles / "v3-snapshot.zip").is_file()
    assert save_file.read_bytes() == b"precious-user-save"
