#!/usr/bin/env python3
"""Local desktop smoke test for app/src/main/python/android_server.py.

Verifies that DiceFrame can boot in a background thread with zero edits to the
core repository, bind an ephemeral loopback port, serve /api/config, static-v3,
and the one-time /__android_bootstrap auto-auth route, and shut down cleanly.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import sys
import tempfile
import urllib.error
import urllib.request


REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "app" / "src" / "main" / "python"))

import android_server  # noqa: E402


def _http_request(url: str, *, method: str = "GET", headers: dict[str, str] | None = None) -> tuple[int, str]:
    req = urllib.request.Request(url, method=method, headers=headers or {})
    with urllib.request.urlopen(req, timeout=10) as resp:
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

    tmp_data = Path(tempfile.mkdtemp(prefix="df-android-smoke-"))
    try:
        print(f"[1/5] Starting embedded server (root={source_root}, data={tmp_data})...")
        raw = android_server.start_server(str(source_root), str(tmp_data), port=0)
        status = json.loads(raw)
        print(f"      Ready: url={status['url']}, version={status['version']}")
        assert status["ok"] is True
        assert status["port"] > 0
        assert status["bootstrap_url"].startswith(status["url"])

        base = status["url"]
        print(f"[2/5] Probing {base}/api/config ...")
        code, body = _http_request(f"{base}/api/config")
        assert code == 200
        cfg = json.loads(body)
        assert cfg.get("embedded_mobile") is True
        print(f"      /api/config OK: version={cfg.get('server_version')}")

        print("[3/5] Verifying one-time /__android_bootstrap ticket + owner auth ...")
        code, bootstrap_html = _http_request(status["bootstrap_url"])
        assert code == 200
        match = re.search(r"trpg_access_token',\"([^\"]+)\"", bootstrap_html)
        assert match, "expected token injection script"
        token = match.group(1)

        # Ticket must be single-use
        try:
            _http_request(status["bootstrap_url"])
            raise AssertionError("bootstrap ticket should not be reusable")
        except urllib.error.HTTPError as err:
            assert err.code == 403, f"expected 403 on replay, got {err.code}"

        # Token must authenticate owner POST /api/login
        code, login_body = _http_request(
            f"{base}/api/login",
            method="POST",
            headers={"Authorization": f"Bearer {token}"},
        )
        assert code == 200 and json.loads(login_body).get("ok") is True
        print("      Bootstrap single-use ticket + owner Bearer auth OK")

        print(f"[4/5] Probing {base}/ (static-v3 index.html)...")
        code, html = _http_request(f"{base}/")
        assert code == 200
        assert "<html" in html.lower() and 'id="app"' in html.lower()
        print(f"      / OK ({len(html)} bytes)")

        print("[5/5] Stopping embedded server cleanly...")
        stopped = android_server.stop_server(timeout_sec=10.0)
        assert stopped is True, "server thread did not stop cleanly"
        print("      Stopped cleanly! Smoke test PASSED.")
        return 0
    finally:
        shutil.rmtree(tmp_data, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
