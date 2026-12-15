"""Offline regression tests without a personal Keychain or real account."""

import base64
import os
import tempfile
from pathlib import Path
from unittest.mock import patch

import pytest

with tempfile.TemporaryDirectory() as home:
    os.environ["HOME"] = home
    from mooc_deadlines import mac_security

    key = os.urandom(32)
    mac_security._device_key = lambda: key
    from mooc_deadlines.desktop import DesktopApi

    api = DesktopApi()
    assert api.request("POST", "/api/security/unlock", {"password": "temporary"})["ok"]
    account = api._store().create("课程测试", ["yanhe"])
    assert api.request("POST", "/api/account/select", {"id": account.id})["ok"]
    assert api.request("GET", "/api/data")["payload"]["account"]["name"] == "课程测试"
    for fmt in ("csv", "json", "xlsx"):
        assert Path(api.export_data(fmt)["payload"]["path"]).stat().st_size > 0
    from mooc_deadlines import secure_profile, worker

    profile = Path(home) / "browser-profile"
    with secure_profile.open_secure_profile(profile, b"a" * 32) as runtime:
        (runtime / "sample").write_text("test")
    with pytest.raises(OSError), secure_profile.open_secure_profile(profile, b"b" * 32):
        raise AssertionError("unexpected decryption")
    with secure_profile.open_secure_profile(profile, b"a" * 32) as runtime:
        assert (runtime / "sample").read_text() == "test"

    mooc = api._store().create("示例", ["mooc"])
    with (
        patch.object(worker, "login_until_authenticated", return_value=False),
        patch.object(worker, "write_status") as report,
        patch.object(worker.MasterPassword, "unlock_from_cache", return_value=False),
    ):
        os.environ["DDL_RADAR_SESSION_KEY"] = base64.b64encode(api._security.key).decode()
        worker.run(mooc.id, True)
        assert [entry.args[0] for entry in report.call_args_list] == ["error"]
        assert "登录未通过" in report.call_args.args[1]
    print("macOS: unlock, account, exports, profile recovery and failure status passed")
