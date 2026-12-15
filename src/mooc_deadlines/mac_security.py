"""macOS counterpart to the two DPAPI operations used by the desktop client."""

import os
from functools import lru_cache

import Security as sec
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.hashes import SHA256
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

HEADER = b"DDLRadar.mac.v1:"


@lru_cache(maxsize=1)
def _device_key() -> bytes:
    query = {
        sec.kSecClass: sec.kSecClassGenericPassword,
        sec.kSecAttrService: "cn.ddlradar.desktop",
        sec.kSecAttrAccount: "local-v1",
    }
    status, item = sec.SecItemCopyMatching({**query, sec.kSecReturnData: True}, None)
    if status == sec.errSecItemNotFound:
        key = os.urandom(32)
        status, _ = sec.SecItemAdd({**query, sec.kSecValueData: key}, None)
        if status == sec.errSecSuccess:
            return key
        if status == sec.errSecDuplicateItem:
            status, item = sec.SecItemCopyMatching({**query, sec.kSecReturnData: True}, None)
    if status != sec.errSecSuccess or item is None or len(item) != 32:
        raise RuntimeError(f"无法访问 DDL Radar 登录钥匙串（{status}）")
    return bytes(item)


def _cipher(entropy: bytes | None) -> AESGCM:
    key = HKDF(algorithm=SHA256(), length=32, salt=entropy, info=HEADER).derive(_device_key())
    return AESGCM(key)


def protect(data: bytes, entropy: bytes | None) -> bytes:
    nonce = os.urandom(12)
    return HEADER + nonce + _cipher(entropy).encrypt(nonce, data, HEADER)


def unprotect(data: bytes, entropy: bytes | None) -> bytes:
    if not data.startswith(HEADER) or len(data) < len(HEADER) + 28:
        raise OSError("本地数据格式错误")
    start = len(HEADER)
    try:
        return _cipher(entropy).decrypt(data[start : start + 12], data[start + 12 :], HEADER)
    except InvalidTag:
        raise OSError("本地数据验证失败") from None
