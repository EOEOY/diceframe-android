#!/usr/bin/env python3
"""One-command local & CI verification gate for Python code, i18n, and repo hygiene."""

from __future__ import annotations

from pathlib import Path
import subprocess
import sys


REPO_ROOT = Path(__file__).resolve().parent.parent

CHECKS: list[tuple[str, list[str]]] = [
    ("Ruff lint", [sys.executable, "-m", "ruff", "check", "app/src/main/python", "scripts", "tests"]),
    ("Localization audit (English-first)", [sys.executable, "scripts/check_i18n.py"]),
    ("Repo hygiene & contract audit", [sys.executable, "scripts/check_repo_hygiene.py"]),
    ("Python unit tests", [sys.executable, "-m", "pytest", "-q", "tests"]),
]


def main() -> int:
    failed: list[str] = []
    for name, cmd in CHECKS:
        print(f"\n==> {name}")
        res = subprocess.run(cmd, cwd=REPO_ROOT)
        if res.returncode != 0:
            failed.append(name)

    print("\n" + "=" * 60)
    if failed:
        print(f"CHECK GATE FAILED ({len(failed)}/{len(CHECKS)}): {', '.join(failed)}", file=sys.stderr)
        return 1
    print(f"ALL {len(CHECKS)} PYTHON & REPO CHECKS PASSED!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
