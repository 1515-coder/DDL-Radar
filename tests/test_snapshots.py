import json
from pathlib import Path

import pytest

from mooc_deadlines import paths
from mooc_deadlines.accounts import AccountStore
from mooc_deadlines.materials import _latest_courses
from mooc_deadlines.snapshots import load_snapshot, publish


def test_legacy_yanhe_skips_incomplete_batches(tmp_path):
    for version in range(3):
        folder = tmp_path / f"yanhe-extract-{version}"
        folder.mkdir()
        (folder / "courses.json").write_text(json.dumps([{"version": version}]))
        if version == 0:
            (folder / "deadlines.json").write_text('[{"title":"old"}]')
            (folder / "announcements.json").write_text('[{"id":1}]')
        if version == 1:
            (folder / "deadlines.json").write_text("[")
    snapshot = load_snapshot(tmp_path, "yanhe")
    assert snapshot.courses == _latest_courses(tmp_path) == [{"version": 0}]
    assert snapshot.deadlines == [{"title": "old"}]
    assert snapshot.announcements == [{"id": 1}]


def test_interrupted_replace_never_exposes_new_courses(tmp_path, monkeypatch):
    publish(tmp_path, "mooc", [{"id": 1}], [{"id": 2}])
    previous = load_snapshot(tmp_path, "mooc")
    replace = Path.replace

    def interrupt(path, target):
        if target.name == "current.json":
            raise OSError("interrupted")
        return replace(path, target)

    monkeypatch.setattr(Path, "replace", interrupt)
    with pytest.raises(OSError, match="interrupted"):
        publish(tmp_path, "mooc", [{"id": 3}], [])
    assert load_snapshot(tmp_path, "mooc") == previous


@pytest.mark.parametrize("damage", ["[", "{}", '{"courses":[null]}'])
def test_empty_success_and_corrupt_current_are_distinct(tmp_path, damage):
    publish(tmp_path, "yanhe", [{"id": 1}], [{"id": 2}])
    previous = load_snapshot(tmp_path, "yanhe")
    publish(tmp_path, "yanhe", [{"id": 3}], [])
    current = load_snapshot(tmp_path, "yanhe")
    assert current.deadlines == []
    assert current.courses == [{"id": 3}]
    assert current.courses_updated_at == current.deadlines_updated_at
    (tmp_path / "yanhe/current.json").write_text(damage)
    assert load_snapshot(tmp_path, "yanhe") == previous
    assert _latest_courses(tmp_path) == previous.courses


def test_dashboard_uses_only_selected_account_and_sources_without_globbing(tmp_path, monkeypatch):
    monkeypatch.setattr(paths, "project_root", lambda: tmp_path)
    from mooc_deadlines import server

    store = AccountStore(tmp_path)
    monkeypatch.setattr(server, "_account_store", store)
    first = store.create("first", ["mooc"])
    second = store.create("second")
    publish(store.artifacts_path(first), "mooc", [{"id": 1}], [])
    publish(store.artifacts_path(first), "yanhe", [{"id": 2}], [])
    publish(store.artifacts_path(second), "mooc", [{"id": 3}], [])
    publish(store.artifacts_path(second), "yanhe", [{"id": 4}], [])

    def unexpected(*args):
        pytest.fail("valid snapshots must not scan historical runs")

    monkeypatch.setattr(Path, "glob", unexpected)
    assert server.dashboard_data(first)["courses"] == [{"id": 1}]
    assert server.dashboard_data(second)["courses"] == [{"id": 3}, {"id": 4}]
