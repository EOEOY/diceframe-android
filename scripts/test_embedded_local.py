#!/usr/bin/env python3
"""Isolated sandbox smoke test mirroring Android's exact runtime layout.

Verifies:
1. Full bundle sync + extraction into an isolated directory (zero core repo refs).
2. Android SELinux os.link EACCES fallback for ServerIdentityStore.
3. Stable preferred loopback port binding (18765) for WebView localStorage persistence.
4. Synchronous ES2024 polyfill injection (Promise.withResolvers) into served HTML.
5. PC updater & SIGINT restart route isolation (platform_channel="android-apk").
6. One-time /__android_bootstrap auto-auth, /api/rules, and clean thread shutdown.
"""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import zipfile


REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "app" / "src" / "main" / "python"))

import android_server  # noqa: E402


def _http_request(
    url: str,
    *,
    method: str = "GET",
    headers: dict[str, str] | None = None,
) -> tuple[int, str]:
    req = urllib.request.Request(url, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as err:
        return err.code, err.read().decode("utf-8", errors="replace")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--source",
        type=Path,
        default=REPO_ROOT.parent / "diceframe",
        help="Path to DiceFrame repo (default: ../diceframe)",
    )
    parser.add_argument(
        "--skip-sync",
        action="store_true",
        help="Reuse already-packed app/src/main/assets/diceframe_assets.zip",
    )
    args = parser.parse_args()
    source_root = args.source.resolve()

    if not args.skip_sync:
        print(f"[0/7] Packing full Android bundle from {source_root}...")
        subprocess.run(
            [sys.executable, str(REPO_ROOT / "scripts" / "sync_core.py"), "--source", str(source_root)],
            check=True,
        )

    tmp_base = Path(tempfile.mkdtemp(prefix="df-android-sandbox-"))
    tmp_root = tmp_base / "app_root"
    tmp_data = tmp_base / "diceframe_data"
    tmp_root.mkdir()
    tmp_data.mkdir()

    try:
        bundle_zip = REPO_ROOT / "app" / "src" / "main" / "assets" / "diceframe_assets.zip"
        print(f"[1/7] Extracting {bundle_zip.name} -> {tmp_root} ...")
        with zipfile.ZipFile(bundle_zip, "r") as zf:
            zf.extractall(tmp_root)

        print("[2/7] Starting embedded server (preferred port 18765 + SELinux os.link denial) ...")
        real_link = os.link

        def _deny_link(src, dst, *a, **kw):
            raise PermissionError(13, "Permission denied (simulated Android SELinux)", str(src))

        os.link = _deny_link  # type: ignore[assignment]
        android_server._OS_LINK_PATCHED = False
        try:
            raw = android_server.start_server(
                str(tmp_root),
                str(tmp_data),
                port=-1,
                android_version_code=5000801,
                android_version_name="5.0.8-android.1",
                update_repo="diceframe/diceframe-android",
            )
        finally:
            if os.link is _deny_link:
                os.link = real_link

        status = json.loads(raw)
        print(f"      Ready: url={status['url']}, port={status['port']}, version={status['version']}")
        assert status["ok"] is True
        assert android_server.PREFERRED_PORT_START <= status["port"] <= android_server.PREFERRED_PORT_END

        base = status["url"]
        print(f"[3/7] Probing {base}/api/config & Android updater isolation ...")
        code, body = _http_request(f"{base}/api/config")
        assert code == 200
        cfg = json.loads(body)
        assert cfg.get("embedded_mobile") is True
        assert cfg.get("platform_channel") == "android-apk"
        assert cfg.get("android_version_code") == 5000801

        code, upd_body = _http_request(f"{base}/api/system/update/status")
        assert code == 200
        upd = json.loads(upd_body)
        assert upd.get("platform_channel") == "android-apk"
        assert upd.get("can_self_update") is False

        code, dl_body = _http_request(f"{base}/api/system/update/download", method="POST")
        assert code == 400
        assert json.loads(dl_body).get("error_code") == "android_managed_update"

        code, rst_body = _http_request(f"{base}/api/system/restart", method="POST")
        assert code == 200 and json.loads(rst_body).get("managed_by_host") is True
        print("      PC updater & SIGINT restart properly isolated!")

        print("[4/7] Verifying one-time /__android_bootstrap + owner auth + server_instance_id ...")
        code, bootstrap_html = _http_request(status["bootstrap_url"])
        assert code == 200
        match = re.search(r"trpg_access_token',\"([^\"]+)\"", bootstrap_html)
        assert match, "expected token injection script"
        token = match.group(1)

        code, _ = _http_request(status["bootstrap_url"])
        assert code == 403, f"expected 403 on ticket replay, got {code}"

        auth_headers = {"Authorization": f"Bearer {token}"}
        code, login_body = _http_request(f"{base}/api/login", method="POST", headers=auth_headers)
        assert code == 200 and json.loads(login_body).get("ok") is True

        code, authed_cfg_body = _http_request(f"{base}/api/config", headers=auth_headers)
        assert code == 200
        authed_cfg = json.loads(authed_cfg_body)
        assert str(authed_cfg.get("server_instance_id") or "").startswith("srv-")
        assert (tmp_data / "server_identity.json").is_file()
        print(f"      server_instance_id={authed_cfg['server_instance_id']} OK")

        print("[5/7] Probing /api/rules ...")
        code, rules_body = _http_request(f"{base}/api/rules", headers=auth_headers)
        assert code == 200
        rules_data = json.loads(rules_body)
        rule_count = len(rules_data) if isinstance(rules_data, list) else len(rules_data.get("rules", []))
        assert rule_count > 0
        print(f"      /api/rules OK ({rule_count} rules)")

        print("[6/8] Probing / (static-v3 HTML + ES2024 Promise.withResolvers polyfill) ...")
        code, html = _http_request(f"{base}/")
        assert code == 200
        assert "<html" in html.lower() and 'id="app"' in html.lower()
        assert "Promise.withResolvers" in html, "ES2024 polyfill missing from served index.html"
        assert "syncSystemBars" in html, "Immersive system bar theme bridge missing from served index.html"
        assert "syncLocale" in html, "Live locale sync bridge missing from served index.html"
        assert 'data-df-android-polyfill="1"' in html
        print(f"      / OK ({len(html)} bytes, ES2024 polyfill verified)")

        print("[7/8] Probing /api/sync/handoff/* (cross-device handoff routes) ...")
        code, unauth_body = _http_request(f"{base}/api/sync/handoff/catalog")
        assert code in (401, 403), f"expected 401/403 without owner token, got {code}"
        code, cat_body = _http_request(f"{base}/api/sync/handoff/catalog", headers=auth_headers)
        assert code == 200, f"expected 200 on handoff catalog, got {code}: {cat_body}"
        cat = json.loads(cat_body)
        assert cat.get("ok") is True and isinstance(cat.get("games"), list)
        code, dav_body = _http_request(f"{base}/api/sync/handoff/webdav/config", headers=auth_headers)
        assert code == 200 and json.loads(dav_body).get("ok") is True
        assert android_server.get_local_auth_token() == token
        print(f"      /api/sync/handoff/* OK (games={len(cat['games'])}, owner-auth enforced)")

        logs = android_server.get_recent_logs(200)
        if "No such file or directory" in logs:
            raise AssertionError(f"Missing-file warning detected in logs:\n{logs}")

        print("[8/8] Stopping embedded server cleanly...")
        stopped = android_server.stop_server(timeout_sec=10.0)
        assert stopped is True
        print("      All 8 sandbox checks PASSED!")
        return 0
    finally:
        shutil.rmtree(tmp_base, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
