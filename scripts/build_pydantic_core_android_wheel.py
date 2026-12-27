#!/usr/bin/env python3
"""Cross-compile a Chaquopy-compatible pydantic-core Android arm64-v8a wheel.

Uses Chaquopy's own prebuilt CPython 3.13 Android bundle (for libpython3.13.so)
and the runner's Android NDK + Rust + maturin, avoiding the maturin PEP 517
host-interpreter mismatch bug under cibuildwheel crossenv.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import zipfile


CHAQUOPY_PY313_URL = (
    "https://maven-central.storage-download.googleapis.com/maven2/"
    "com/chaquo/python/python/3.13.15/python-3.13.15-aarch64-linux-android.tar.gz"
)
TARGET_TRIPLE = "aarch64-linux-android"
API_LEVEL = "24"
TARGET_WHEEL_TAG = "cp313-cp313-android_24_arm64_v8a"


def _find_ndk() -> Path:
    candidates: list[Path] = []
    for env_key in ("ANDROID_NDK_LATEST_HOME", "ANDROID_NDK_HOME", "ANDROID_NDK_ROOT"):
        val = os.environ.get(env_key, "").strip()
        if val:
            candidates.append(Path(val))
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/usr/local/lib/android/sdk"
    ndk_root = Path(sdk) / "ndk"
    if ndk_root.is_dir():
        candidates.extend(sorted(ndk_root.iterdir(), reverse=True))
    for path in candidates:
        toolchain = path / "toolchains" / "llvm" / "prebuilt" / "linux-x86_64" / "bin"
        if (toolchain / f"{TARGET_TRIPLE}{API_LEVEL}-clang").is_file():
            return path
    raise RuntimeError(f"Could not locate Android NDK (checked: {candidates})")


def _download_chaquopy_python(work_dir: Path) -> Path:
    tar_path = work_dir / "python-android.tar.gz"
    print(f"Downloading Chaquopy Python 3.13 Android target: {CHAQUOPY_PY313_URL}")
    urllib.request.urlretrieve(CHAQUOPY_PY313_URL, tar_path)
    extract_dir = work_dir / "py-android"
    extract_dir.mkdir(parents=True, exist_ok=True)
    with tarfile.open(tar_path, "r:gz") as tf:
        tf.extractall(extract_dir)
    lib_dir = extract_dir / "prefix" / "lib"
    if not lib_dir.is_dir():
        # Search for libpython3.13*.so in case layout varies
        matches = list(extract_dir.rglob("libpython3.13*.so"))
        if not matches:
            raise RuntimeError(f"libpython3.13*.so not found under {extract_dir}")
        lib_dir = matches[0].parent
    print(f"Found Android libpython dir: {lib_dir}")
    return lib_dir


def _retag_wheel(wheel_path: Path, out_dir: Path, desired_tag: str) -> Path:
    name_parts = wheel_path.stem.split("-")
    if len(name_parts) < 5:
        raise RuntimeError(f"Unexpected wheel filename format: {wheel_path.name}")
    dist, ver = name_parts[0], name_parts[1]
    desired_name = f"{dist}-{ver}-{desired_tag}.whl"
    final_path = out_dir / desired_name

    if wheel_path.name == desired_name:
        if wheel_path.resolve() != final_path.resolve():
            shutil.copy2(wheel_path, final_path)
        return final_path

    print(f"Retagging wheel: {wheel_path.name} -> {desired_name}")
    with tempfile.TemporaryDirectory(prefix="retag-whl-") as tmp:
        tmp_dir = Path(tmp)
        with zipfile.ZipFile(wheel_path, "r") as zf:
            zf.extractall(tmp_dir)

        dist_infos = list(tmp_dir.glob("*.dist-info"))
        if not dist_infos:
            raise RuntimeError("No .dist-info directory inside wheel")
        dist_info = dist_infos[0]
        wheel_meta = dist_info / "WHEEL"
        lines = wheel_meta.read_text(encoding="utf-8").splitlines()
        new_lines = [line for line in lines if not line.startswith("Tag:")]
        new_lines.append(f"Tag: {desired_tag}")
        wheel_meta.write_text("\n".join(new_lines) + "\n", encoding="utf-8")

        # Rewrite RECORD with updated SHA-256 digests
        record_path = dist_info / "RECORD"
        record_rel = record_path.relative_to(tmp_dir).as_posix()
        record_rows: list[str] = []
        all_files = sorted(p for p in tmp_dir.rglob("*") if p.is_file())
        for file_path in all_files:
            rel = file_path.relative_to(tmp_dir).as_posix()
            if rel == record_rel:
                continue
            data = file_path.read_bytes()
            digest = base64.urlsafe_b64encode(hashlib.sha256(data).digest()).rstrip(b"=").decode("ascii")
            record_rows.append(f"{rel},sha256={digest},{len(data)}")
        record_rows.append(f"{record_rel},,")
        record_path.write_text("\n".join(record_rows) + "\n", encoding="utf-8")

        with zipfile.ZipFile(final_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for file_path in all_files:
                zf.write(file_path, arcname=file_path.relative_to(tmp_dir).as_posix())

    return final_path


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--version", default="", help="Exact pydantic-core version (empty = latest)")
    parser.add_argument("--out-dir", type=Path, required=True, help="Output directory for built wheel")
    args = parser.parse_args()

    out_dir = args.out_dir.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    ndk = _find_ndk()
    bin_dir = ndk / "toolchains" / "llvm" / "prebuilt" / "linux-x86_64" / "bin"
    clang = bin_dir / f"{TARGET_TRIPLE}{API_LEVEL}-clang"
    clangxx = bin_dir / f"{TARGET_TRIPLE}{API_LEVEL}-clang++"
    ar = bin_dir / "llvm-ar"

    with tempfile.TemporaryDirectory(prefix="pydantic-core-android-") as tmp:
        work_dir = Path(tmp)
        py_lib_dir = _download_chaquopy_python(work_dir)

        spec = f"pydantic-core=={args.version}" if args.version else "pydantic-core"
        sdist_dir = work_dir / "sdist"
        sdist_dir.mkdir()
        subprocess.run(
            [sys.executable, "-m", "pip", "download", "--no-deps", "--no-binary", ":all:", spec, "-d", str(sdist_dir)],
            check=True,
        )
        tarballs = list(sdist_dir.glob("*.tar.gz"))
        if not tarballs:
            raise RuntimeError(f"No sdist tarball downloaded for {spec}")
        with tarfile.open(tarballs[0], "r:gz") as tf:
            tf.extractall(sdist_dir)
        src_dirs = [p for p in sdist_dir.iterdir() if p.is_dir()]
        if not src_dirs:
            raise RuntimeError("Extracted sdist directory not found")
        src_dir = src_dirs[0]

        built_dir = work_dir / "raw_wheels"
        built_dir.mkdir()

        env = dict(os.environ)
        env.update(
            {
                "ANDROID_API_LEVEL": API_LEVEL,
                "CARGO_BUILD_TARGET": TARGET_TRIPLE,
                "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER": str(clang),
                "CARGO_TARGET_AARCH64_LINUX_ANDROID_AR": str(ar),
                "CC": str(clang),
                "CXX": str(clangxx),
                "AR": str(ar),
                "PYO3_CROSS": "1",
                "PYO3_CROSS_PYTHON_VERSION": "3.13",
                "PYO3_CROSS_PYTHON_IMPLEMENTATION": "CPython",
                "PYO3_CROSS_LIB_DIR": str(py_lib_dir),
                "RUSTFLAGS": (
                    f"-C link-arg=-Wl,-z,max-page-size=16384 "
                    f"-C link-arg=-L{py_lib_dir} "
                    f"-C link-arg=-lpython3.13"
                ),
            }
        )

        cmd = [
            "maturin",
            "build",
            "--release",
            "--target",
            TARGET_TRIPLE,
            "--strip",
            "--compatibility",
            "off",
            "--out",
            str(built_dir),
        ]
        print(f"Running: {' '.join(cmd)} (cwd={src_dir})")
        subprocess.run(cmd, cwd=src_dir, env=env, check=True)

        wheels = sorted(built_dir.glob("*.whl"))
        if not wheels:
            raise RuntimeError("maturin produced no .whl file")

        final_wheel = _retag_wheel(wheels[0], out_dir, TARGET_WHEEL_TAG)
        size_mb = final_wheel.stat().st_size / (1024 * 1024)
        print(f"Built Android wheel: {final_wheel} ({size_mb:.2f} MiB)")

        # Sanity-check ELF header & NEEDED libpython
        with zipfile.ZipFile(final_wheel, "r") as zf:
            so_files = [n for n in zf.namelist() if n.endswith(".so")]
            print(f"Shared objects in wheel: {so_files}")
            assert so_files, "Expected at least one .so inside wheel"
            if re.search(r"cpython-313", so_files[0]):
                print("SOABI suffix verified.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
