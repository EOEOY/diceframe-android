#!/usr/bin/env python3
"""Generate a long-lived PKCS#12 (.p12) Android signing keystore without JDK keytool.

Requires only Python + cryptography (already installed in DiceFrame's Python env).
Stores the generated keystore locally (NEVER commit it!) and prints the exact
`gh secret set` commands to wire it into GitHub Actions for stable in-place upgrades.
"""

from __future__ import annotations

import argparse
import base64
from datetime import datetime, timedelta, timezone
from pathlib import Path
import secrets

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.serialization import pkcs12
from cryptography.x509.oid import NameOID


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate a PKCS#12 Android signing keystore")
    parser.add_argument(
        "--out",
        type=Path,
        default=Path.home() / ".diceframe-android-signing" / "diceframe-upload.p12",
        help="Output .p12 path (keep OUTSIDE the git repository!)",
    )
    parser.add_argument("--alias", default="diceframe", help="Key alias (default: diceframe)")
    parser.add_argument("--password", default="", help="Keystore & key password (auto-generated if empty)")
    parser.add_argument("--cn", default="DiceFrame Android", help="Certificate Common Name")
    parser.add_argument("--years", type=int, default=30, help="Validity in years (default: 30)")
    args = parser.parse_args()

    out_path = args.out.expanduser().resolve()
    if out_path.exists():
        raise FileExistsError(f"Refusing to overwrite existing keystore: {out_path}")

    password = args.password or secrets.token_urlsafe(24)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    key = rsa.generate_private_key(public_exponent=65537, key_size=4096)
    subject = issuer = x509.Name(
        [
            x509.NameAttribute(NameOID.COMMON_NAME, args.cn),
            x509.NameAttribute(NameOID.ORGANIZATION_NAME, "DiceFrame"),
        ]
    )
    now = datetime.now(timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(minutes=5))
        .not_valid_after(now + timedelta(days=365 * args.years))
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .sign(key, hashes.SHA256())
    )

    enc = (
        serialization.PrivateFormat.PKCS12.encryption_builder()
        .kdf_rounds(50000)
        .key_cert_algorithm(pkcs12.PBES.PBESv1SHA1And3KeyTripleDESCBC)
        .hmac_hash(hashes.SHA1())
        .build(password.encode("utf-8"))
    )
    p12_bytes = pkcs12.serialize_key_and_certificates(
        name=args.alias.encode("utf-8"),
        key=key,
        cert=cert,
        cas=None,
        encryption_algorithm=enc,
    )
    out_path.write_bytes(p12_bytes)

    b64_path = out_path.with_suffix(".p12.base64.txt")
    b64_path.write_text(base64.b64encode(p12_bytes).decode("ascii"), encoding="utf-8")

    pw_path = out_path.with_suffix(".password.txt")
    pw_path.write_text(
        f"ALIAS={args.alias}\nPASSWORD={password}\nKEYSTORE={out_path}\n",
        encoding="utf-8",
    )

    print(f"Generated keystore : {out_path}")
    print(f"Saved Base64       : {b64_path}")
    print(f"Saved credentials  : {pw_path}")
    print("\nKeep these files backed up securely (e.g. password manager). NEVER commit them!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
