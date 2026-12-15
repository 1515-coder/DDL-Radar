import json
from contextlib import nullcontext
from types import SimpleNamespace
from unittest.mock import Mock

import pytest

from mooc_deadlines import worker
from mooc_deadlines.accounts import AccountStore
from mooc_deadlines.browser import ResponseCollector, _write_deadline_summary
from mooc_deadlines.snapshots import load_snapshot, publish


@pytest.fixture
def sync(tmp_path, monkeypatch):
    monkeypatch.setattr(worker, "PROJECT_ROOT", tmp_path)
    monkeypatch.delenv("DDL_RADAR_SESSION_KEY", raising=False)
    log = []
    monkeypatch.setattr(
        worker, "write_status", lambda state, message, **kw: log.append((state, message, kw))
    )
    store = AccountStore(tmp_path)

    def start(sources, **kwargs):
        account = store.create("test", sources)
        worker.run(account.id, **kwargs)
        terminal = [entry for entry in log if entry[0] in ("complete", "error")]
        assert terminal == [log[-1]]
        return log[-1]

    return start


@pytest.mark.parametrize("failure", ["login", "empty", "probe"])
def test_mooc_failure_keeps_previous_batch(sync, tmp_path, monkeypatch, failure):
    store = AccountStore(tmp_path)
    root = store.artifacts_path(store.create("test"))
    publish(root, "mooc", [{"term_id": 1}], [{"title": "old"}])
    previous = load_snapshot(root, "mooc")
    monkeypatch.setattr(worker, "login_until_authenticated", lambda *_: failure != "login")

    def discover(output_root, **kwargs):
        folder = output_root / "course-discovery-1"
        folder.mkdir()
        rows = [] if failure == "empty" else [{"term_id": 2}]
        (folder / "courses.json").write_text(json.dumps(rows))
        return folder

    monkeypatch.setattr(worker, "discover_courses", discover)
    probe = Mock(side_effect=RuntimeError("timeout"))
    monkeypatch.setattr(worker, "probe_deadlines", probe)
    state, message, _ = sync(["mooc"], force_login=True)
    assert state == "error" and "MOOC" in message
    assert probe.called == (failure == "probe")
    assert load_snapshot(root, "mooc") == previous


@pytest.mark.parametrize(
    "mooc_ok,yanhe_ok", [(False, True), (True, False), (True, True), (False, False)]
)
def test_sources_finish_independently(sync, monkeypatch, mooc_ok, yanhe_ok):
    mooc = Mock(return_value=1, side_effect=None if mooc_ok else RuntimeError("timeout"))
    yanhe = Mock(
        return_value=(1, 1, 0, 0, 0, 0),
        side_effect=None if yanhe_ok else PermissionError("认证失败"),
    )
    monkeypatch.setattr(worker, "_read_mooc", mooc)
    monkeypatch.setattr(worker, "_read_yanhe", yanhe)
    state, message, details = sync(["mooc", "yanhe"])
    mooc.assert_called_once()
    yanhe.assert_called_once()
    assert state == ("complete" if mooc_ok or yanhe_ok else "error")
    assert details.get("partial", False) == (mooc_ok != yanhe_ok)
    assert ("timeout" in message) != mooc_ok
    assert ("认证失败" in message) != yanhe_ok


def test_unlock_failure_has_one_terminal_status(sync, monkeypatch):
    monkeypatch.setattr(worker, "_master_key", Mock(side_effect=PermissionError("locked")))
    assert sync(["mooc"]) == ("error", "locked", {})


def test_mooc_requires_each_term_but_accepts_empty_collections(tmp_path):
    collector = ResponseCollector(tmp_path / "responses")
    courses = [{"term_id": 1}, {"term_id": 2}]
    (collector.output_dir / "response.json").write_text(
        '{"result":{"mocTermDto":{"homeworks":[]}}}'
    )
    item = {"url": "courseBean.getLastLearnedMocTermDto", "status": 200, "file": "response.json"}
    collector.items = [dict(item, post_data="termId=1")] * 2
    with pytest.raises(RuntimeError, match="未更新"):
        _write_deadline_summary(collector, courses, tmp_path, require_complete=True)
    assert not (tmp_path / "deadlines.json").exists()
    collector.items.append(dict(item, post_data="termId=2"))
    assert _write_deadline_summary(collector, courses, tmp_path, require_complete=True) == 0
    assert json.loads((tmp_path / "deadlines.json").read_text()) == []


def test_partial_yanhe_refresh_replaces_only_successful_scopes(sync, tmp_path, monkeypatch):
    store = AccountStore(tmp_path)
    root = store.artifacts_path(store.create("test"))
    old_exam = {"course_id": "1", "task_type": "exam"}
    old_notice = {"course_id": "1", "title": "notice"}
    old_notes = {"course_id": "1", "category": "笔记"}
    publish(
        root,
        "yanhe",
        [],
        [old_exam, {"course_id": "1", "task_type": "assignment"}],
        [old_notice],
        [old_notes, {"course_id": "1", "category": "章节"}],
    )

    def get(url, params):
        # Missing exams is an invalid response, not a successful empty list.
        return SimpleNamespace(
            ok=True,
            status=200,
            json=lambda: {"homework_activities": [], "questionnaires": [], "activities": []},
        )

    context = SimpleNamespace(request=SimpleNamespace(get=get), close=Mock())
    monkeypatch.setattr(worker, "sync_playwright", nullcontext)
    monkeypatch.setattr(worker, "_launch_context", lambda *_: context)
    monkeypatch.setattr(
        worker,
        "discover_yanhe_courses",
        lambda _: [{"is_active": True, "zhiyuan_id": "1", "name": "course"}],
    )
    state, _, details = sync(["yanhe"], extras={"activities"})
    assert state == "complete" and details["partial"]
    current = load_snapshot(root, "yanhe")
    assert current.deadlines == [old_exam]
    assert current.announcements == [old_notice]
    assert current.course_content == [old_notes]


def test_yanhe_reauthentication_without_task_results_is_not_success(sync, tmp_path, monkeypatch):
    store = AccountStore(tmp_path)
    root = store.artifacts_path(store.create("test"))
    publish(root, "yanhe", [{"id": 1}], [{"id": 2}])
    previous = load_snapshot(root, "yanhe")
    context = Mock()
    context.pages = [Mock()]
    context.request.get.return_value = SimpleNamespace(ok=True, status=200, json=dict)
    monkeypatch.setattr(worker, "sync_playwright", nullcontext)
    monkeypatch.setattr(worker, "_launch_context", Mock(return_value=context))
    monkeypatch.setattr(worker, "wait_for_login_confirmation", Mock())
    monkeypatch.setattr(
        worker,
        "discover_yanhe_courses",
        lambda _: [{"is_active": True, "zhiyuan_id": "1", "learn_url": "https://example.invalid"}],
    )
    state, message, _ = sync(["yanhe"])
    assert state == "error" and "任务接口" in message
    assert load_snapshot(root, "yanhe") == previous


def test_mooc_task_identity_includes_course_and_type(tmp_path):
    collector = ResponseCollector(tmp_path / "responses")
    task = {"id": 3, "name": "练习", "deadline": 1800000000000, "userScore": 0}
    term = {"homeworks": [task, task], "quizs": [task]}
    (collector.output_dir / "response.json").write_text(
        json.dumps({"result": {"mocTermDto": term}})
    )
    courses = []
    for number in (1, 2):
        courses.append({"term_id": number, "course_id": number, "name": "同名课", "learn_url": ""})
        collector.items.append(
            {
                "url": "courseBean.getLastLearnedMocTermDto",
                "post_data": f"termId={number}",
                "status": 200,
                "file": "response.json",
            }
        )
    assert _write_deadline_summary(collector, courses, tmp_path, require_complete=True) == 4
    rows = json.loads((tmp_path / "deadlines.json").read_text(encoding="utf-8"))
    assert all(row["completed"] and row["score"] == 0 for row in rows)
    assert {(row["course_id"], row["task_type"]) for row in rows} == {
        (1, "assignment"),
        (2, "assignment"),
        (1, "quiz"),
        (2, "quiz"),
    }
