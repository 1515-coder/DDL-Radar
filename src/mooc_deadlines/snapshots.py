"""One atomic dashboard snapshot per account and source; raw runs stay separate."""

from __future__ import annotations

import json
import time
from dataclasses import dataclass
from pathlib import Path
from tempfile import NamedTemporaryFile
from typing import Any, Literal

Rows = list[dict[str, Any]]
Source = Literal["mooc", "yanhe"]


def _rows(value: Any) -> Rows:
    if not isinstance(value, list) or not all(isinstance(row, dict) for row in value):
        raise ValueError("采集结果格式异常")
    return value


def read_rows(path: Path) -> Rows:
    return _rows(json.loads(path.read_text(encoding="utf-8")))


@dataclass
class Snapshot:
    courses: Rows
    deadlines: Rows
    announcements: Rows
    course_content: Rows
    courses_updated_at: float | None
    deadlines_updated_at: float | None

    def __post_init__(self) -> None:
        for rows in (self.courses, self.deadlines, self.announcements, self.course_content):
            _rows(rows)
        for stamp in (self.courses_updated_at, self.deadlines_updated_at):
            if stamp is not None and not isinstance(stamp, (float, int)):
                raise ValueError("采集时间格式异常")


def _legacy(root: Path, source: Source) -> Snapshot:
    # Historical MOOC files have no shared run ID. Ignore course discoveries
    # newer than the last valid probe when a probe exists.
    def latest(
        pattern: str, before: float | None = None, through: Path | None = None
    ) -> tuple[Rows, float | None]:
        for path in sorted(root.glob(pattern), reverse=True):
            try:
                if through and path.parent > through:
                    continue
                stamp = path.stat().st_mtime
                if before is None or stamp <= before:
                    return read_rows(path), stamp
            except (OSError, ValueError):
                continue
        return [], None

    if source == "mooc":
        deadlines, dt = latest("deadline-probe-*/deadlines.json")
        courses, ct = latest("course-discovery-*/courses.json", dt)
        return Snapshot(courses, deadlines, [], [], ct, dt)

    for folder in sorted(root.glob("yanhe-extract-*"), reverse=True):
        try:
            courses_path = folder / "courses.json"
            deadlines_path = folder / "deadlines.json"
            courses = read_rows(courses_path)
            deadlines = read_rows(deadlines_path)
            ct, dt = courses_path.stat().st_mtime, deadlines_path.stat().st_mtime
        except (OSError, ValueError):
            continue
        announcements, _ = latest("yanhe-extract-*/announcements.json", through=folder)
        content, _ = latest("yanhe-extract-*/course-content.json", through=folder)
        return Snapshot(courses, deadlines, announcements, content, ct, dt)
    return Snapshot([], [], [], [], None, None)


def _read(path: Path) -> Snapshot | None:
    try:
        return Snapshot(**json.loads(path.read_text(encoding="utf-8")))
    except (OSError, TypeError, ValueError):
        return None


def load_snapshot(root: Path, source: Source) -> Snapshot:
    for name in ("current.json", "previous.json"):
        snapshot = _read(root / source / name)
        if snapshot is not None:
            return snapshot
    return _legacy(root, source)


def _write(path: Path, snapshot: Snapshot) -> None:
    with NamedTemporaryFile(dir=path.parent, delete=False) as file:
        temp = Path(file.name)
    try:
        temp.write_text(json.dumps(vars(snapshot), ensure_ascii=False), encoding="utf-8")
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


def publish(
    root: Path,
    source: Source,
    courses: Rows,
    deadlines: Rows,
    announcements: Rows | None = None,
    course_content: Rows | None = None,
) -> None:
    stamp = time.time()
    snapshot = Snapshot(
        courses,
        deadlines,
        announcements if announcements is not None else [],
        course_content if course_content is not None else [],
        stamp,
        stamp,
    )
    folder = root / source
    folder.mkdir(parents=True, exist_ok=True)
    current = folder / "current.json"
    previous = _read(current)
    if previous is not None:
        _write(folder / "previous.json", previous)
    _write(current, snapshot)
