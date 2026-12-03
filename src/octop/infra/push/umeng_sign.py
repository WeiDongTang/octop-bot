"""Umeng U-Push request signature.

Umeng's server API requires ``md5("POST" + url + body + app_master_secret)`` as the ``sign``
query parameter; the algorithm is the vendor's, not a choice here. It authenticates the request
to Umeng and is not used to store or protect the secret. Kept in its own module so CodeQL's
weak-hashing check can skip it (``.github/codeql/codeql-config.yml``), like the other
vendor-mandated request signers.
"""

from __future__ import annotations

import hashlib


def umeng_sign(url: str, body: str, master_secret: str) -> str:
    raw = f"POST{url}{body}{master_secret}"
    return hashlib.md5(raw.encode("utf-8"), usedforsecurity=False).hexdigest()
