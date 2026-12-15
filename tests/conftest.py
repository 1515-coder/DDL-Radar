import os

import pytest

from mooc_deadlines import accounts, secure_profile, security


@pytest.fixture(autouse=True)
def offline_dpapi(monkeypatch):
    """Exercise storage logic off Windows. Windows always tests the real DPAPI."""
    if os.name == "nt":
        return
    vault = {}

    def protect(data, entropy=None):
        token = os.urandom(32)
        vault[token, entropy] = data
        return token

    def unprotect(data, entropy=None):
        try:
            return vault[data, entropy]
        except KeyError:
            raise OSError("invalid test token or entropy") from None

    for module in (security, accounts, secure_profile):
        monkeypatch.setattr(module, "dpapi_protect", protect)
        monkeypatch.setattr(module, "dpapi_unprotect", unprotect)
