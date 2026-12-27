#!/usr/bin/env python3
"""Isolated sandbox smoke test mirroring Android's exact runtime layout.

1. Packs diceframe_assets.zip from the DiceFrame core repo via sync_core.py.
2. Extracts the zip into a brand-new temporary app_root (completely isolated from
   the original repo checkout, exactly like Android's AssetExtractor).
3. Boots android_server.py in a background thread against that isolated app_root
   and verifies /api/config, one-time /__android_bootstrap auth, /api/rules,
   / (static-v3), and clean shutdown with zero missing-file warnings.
"""

from __future__ import annotations

import argparse
import json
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


def _http_request(url: str, *, method: str = "GET", headers: dict[str, str] | None = None) -> tuple[int, str]:
    req = urllib.request.Request(url, method=method, headers=headers or {})
    with urllib.request.urlopen(req, timeout=15) as resp:
        return resp.status, resp.read().decode("utf-8", errors="replace")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--source",
        type=Path,
        default=REPO_ROOT.parent / "diceframe",
        help="Path to DiceFrame repo (default: ../diceframe)",
    )
    args = parser.parse_args()
    source_root = args.source.resolve()

    print(f"[0/6] Packing full Android bundle from {source_root}...")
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
        print(f"[1/6] Extracting {bundle_zip.name} -> {tmp_root} ...")
        with zipfile.ZipFile(bundle_zip, "r") as zf:
            zf.extractall(tmp_root)

        print(f"[2/6] Starting embedded server against isolated app_root (with SELinux os.link EACCES simulation) ...")
        import os as _os

        _real_link = _os.link

        def _deny_link(src, dst, *a, **kw):
            raise PermissionError(13, "Permission denied (simulated Android SELinux)", str(src))

        _os.link = _deny_link  # type: ignore[assignment]
        android_server._OS_LINK_PATCHED = False
        try:
            raw = android_server.start_server(str(tmp_root), str(tmp_data), port=0)
        finally:
            if _os.link is _deny_link:
                _os.link = _real_link
        status = json.loads(raw)
        print(f"      Ready: url={status['url']}, version={status['version']}")
        assert status["ok"] is True
        assert status["port"] > 0

        base = status["url"]
        print(f"[3/6] Probing anonymous {base}/api/config ...")
        code, body = _http_request(f"{base}/api/config")
        assert code == 200
        cfg = json.loads(body)
        assert cfg.get("embedded_mobile") is True
        print(f"      anonymous /api/config OK: version={cfg.get('server_version')}")

        print("[4/6] Verifying one-time /__android_bootstrap + owner auth + server_instance_id + /api/rules ...")
        code, bootstrap_html = _http_request(status["bootstrap_url"])
        assert code == 200
        match = re.search(r"trpg_access_token',\"([^\"]+)\"", bootstrap_html)
        assert match, "expected token injection script"
        token = match.group(1)

        try:
            _http_request(status["bootstrap_url"])
            raise AssertionError("bootstrap ticket should not be reusable")
        except urllib.error.HTTPError as err:
            assert err.code == 403

        auth_headers = {"Authorization": f"Bearer {token}"}
        code, login_body = _http_request(f"{base}/api/login", method="POST", headers=auth_headers)
        assert code == 200 and json.loads(login_body).get("ok") is True

        code, authed_cfg_body = _http_request(f"{base}/api/config", headers=auth_headers)
        assert code == 200
        authed_cfg = json.loads(authed_cfg_body)
        assert str(authed_cfg.get("server_instance_id") or "").startswith("srv-"), (
            f"missing server_instance_id under os.link fallback: {authed_cfg}"
        )
        assert (tmp_data / "server_identity.json").is_file()
        print(f"      owner /api/config OK: server_instance_id={authed_cfg['server_instance_id']}")

        code, rules_body = _http_request(f"{base}/api/rules", headers=auth_headers)
        assert code == 200
        rules_data = json.loads(rules_body)
        print(f"      /api/rules OK: {len(rules_data) if isinstance(rules_data, list) else len(rules_data.get('rules', []))} rule entries")

        print(f"[5/6] Probing {base}/ (static-v3 index.html)...")
        code, html = _http_request(f"{base}/")
        assert code == 200
        assert "<html" in html.lower() and 'id="app"' in html.lower()
        print(f"      / OK ({len(html)} bytes)")

        logs = android_server.get_recent_logs(200)
        if "No such file or directory" in logs:
            raise AssertionError(f"Missing-file warning detected in logs:\n{logs}")

        print("[6/6] Stopping embedded server cleanly...")
        stopped = android_server.stop_server(timeout_sec=10.0)
        assert stopped is True
        print("      Isolated Android sandbox smoke test PASSED!")
        return 0
    finally:
        shutil.rmtree(tmp_base, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
