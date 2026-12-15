from unittest.mock import Mock

import pytest

from mooc_deadlines.yanhe import discover_courses, normalize_course


def test_normalize_course_uses_current_api_identifiers() -> None:
    course = normalize_course(
        {
            "Id": 115414,
            "Title": "示例课程",
            "Teacher": "示例教师",
            "information": '{"kcwybm":"2026-CODE","zhiyuan_id":23380}',
            "progress": {"subjectNum": 8},
        }
    )

    assert course["course_id"] == "115414"
    assert course["zhiyuan_id"] == "23380"
    assert course["course_code"] == "2026-CODE"
    assert course["total_lessons"] == 8


def test_normalize_course_accepts_missing_course_code() -> None:
    course = normalize_course(
        {"Id": 116322, "Title": "实验课", "zhiyuan_id": "23492", "information": "{}"}
    )

    assert course["zhiyuan_id"] == "23492"
    assert course["course_code"] is None


def test_discovery_rejects_incomplete_course_pages():
    first = {"data": [{"Id": 1}], "total": 2, "per-page": 1}
    context = Mock()
    context.request.get.side_effect = [
        Mock(ok=True, json=lambda: {"params": {"result": first}}),
        Mock(ok=False),
    ]
    with pytest.raises(RuntimeError, match="第 2 页"):
        discover_courses(context)
