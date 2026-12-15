from __future__ import annotations

import argparse
import base64
import json
import os
import time
from pathlib import Path
from typing import Any

from playwright.sync_api import Error, sync_playwright

from .accounts import AccountStore
from .browser import (
    _launch_context,
    discover_courses,
    login_until_authenticated,
    probe_deadlines,
    validate_login,
)
from .paths import project_root
from .sections import SECTION_ENDPOINTS, extract_course_sections
from .secure_profile import open_secure_profile
from .security import MasterPassword
from .snapshots import Rows, load_snapshot, publish, read_rows
from .yanhe import ECLASS_API, YANHE_WORKBENCH_URL
from .yanhe import discover_courses as discover_yanhe_courses
from .yanhe import extract_announcements as extract_yanhe_announcements
from .yanhe import extract_deadlines as extract_yanhe_deadlines
from .yanhe import save_snapshot as save_yanhe_snapshot

PROJECT_ROOT = project_root()
STATUS_FILE = PROJECT_ROOT / ".data" / "worker-status.json"
LOGIN_CONFIRM_FILE = PROJECT_ROOT / ".data" / "login-confirm.json"


def write_status(state: str, message: str, **details: Any) -> None:
    STATUS_FILE.parent.mkdir(parents=True, exist_ok=True)
    temporary = STATUS_FILE.with_suffix(".tmp")
    temporary.write_text(
        json.dumps({"state": state, "message": message, **details}, ensure_ascii=False),
        encoding="utf-8",
    )
    temporary.replace(STATUS_FILE)


def wait_for_login_confirmation(stage: str, message: str) -> None:
    """Pause authentication until the user confirms it in the desktop UI."""
    LOGIN_CONFIRM_FILE.unlink(missing_ok=True)
    write_status("login", message, login_stage=stage, requires_confirmation=True)
    while True:
        try:
            payload = json.loads(LOGIN_CONFIRM_FILE.read_text(encoding="utf-8"))
            if payload.get("stage") == stage:
                LOGIN_CONFIRM_FILE.unlink(missing_ok=True)
                write_status("validating", "正在验证认证状态…")
                return
        except (FileNotFoundError, json.JSONDecodeError, OSError):
            pass
        # Keep the browser open without repeatedly requesting a platform endpoint.
        time.sleep(0.25)


def friendly_error(exc: Exception) -> str:
    text = str(exc)
    if "Expecting value" in text or "JSON" in text:
        return "平台接口暂时返回了空数据，请稍后重试；若仍失败，请重新认证"
    if "ERR_NETWORK_ACCESS_DENIED" in text:
        return "浏览器进程无法访问网络，请在普通 CMD 或 PowerShell 中重新启动本程序"
    if "Target page, context or browser has been closed" in text:
        return "登录窗口被关闭，请重新选择账号"
    return text.split("Call log:", maxsplit=1)[0].strip()


def _keep_failed(previous: Rows, fresh: Rows, report: Rows, field: str | None = None) -> Rows:
    """An empty successful response clears its scope; a failure does not."""

    def scope(row: dict[str, Any]) -> tuple:
        return row.get("course_id"), row.get(field) if field else None

    failed = {scope(item) for item in report if not item["ok"]}
    return fresh + [row for row in previous if scope(row) in failed]


def _read_yanhe(
    profile_dir: Path, artifacts_dir: Path, extras: set[str]
) -> tuple[int, int, int, int, int, int]:
    """Read Yanhe data, opening the correct login pages only when required."""
    with sync_playwright() as playwright:
        context = _launch_context(playwright, profile_dir)
        try:
            try:
                courses = discover_yanhe_courses(context)
            except PermissionError:
                context.close()
                context = _launch_context(playwright, profile_dir, headless=False)
                page = context.pages[0] if context.pages else context.new_page()
                page.goto(YANHE_WORKBENCH_URL, wait_until="domcontentloaded", timeout=30_000)
                wait_for_login_confirmation("yanhe", "请在 Edge 中完成延河课堂认证")
                try:
                    courses = discover_yanhe_courses(context)
                except PermissionError:
                    raise PermissionError("延河课堂认证未通过，请确认登录完成后重试") from None

            active_courses = [course for course in courses if course.get("is_active")]
            report: list[dict[str, Any]] = []
            deadlines = extract_yanhe_deadlines(context, active_courses, report)
            if report and not any(item["ok"] for item in report):
                mapped = next((course for course in courses if course.get("learn_url")), None)
                if mapped is None:
                    raise PermissionError("没有可用于智园认证的课程")
                context.close()
                context = _launch_context(playwright, profile_dir, headless=False)
                page = context.pages[0] if context.pages else context.new_page()
                page.goto(mapped["learn_url"], wait_until="domcontentloaded", timeout=30_000)
                modules_url = f"{ECLASS_API}/{mapped['zhiyuan_id']}/modules"
                wait_for_login_confirmation("zhiyuan", "请在 Edge 中完成智园课堂认证")
                if not context.request.get(modules_url).ok:
                    raise PermissionError("智园课堂认证未通过，请确认登录完成后重试")
                report = []
                deadlines = extract_yanhe_deadlines(context, active_courses, report)
                if not report or not any(item["ok"] for item in report):
                    raise RuntimeError("智园课堂任务接口均未返回有效数据")

            announcement_report: list[dict[str, Any]] = []
            announcements = None
            if "bulletins" in extras:
                announcements = extract_yanhe_announcements(
                    context, active_courses, announcement_report
                )
            section_report: list[dict[str, Any]] = []
            section_extras = extras & SECTION_ENDPOINTS
            course_content = None
            if section_extras:
                course_content = extract_course_sections(
                    context, active_courses, section_report, section_extras
                )
            save_yanhe_snapshot(
                courses,
                deadlines,
                artifacts_dir / "yanhe",
                announcements,
                report + announcement_report + section_report,
                course_content,
            )
            previous = load_snapshot(artifacts_dir, "yanhe")
            merged_tasks = _keep_failed(previous.deadlines, deadlines, report, "task_type")
            merged_announcements = previous.announcements
            if announcements is not None:
                merged_announcements = _keep_failed(
                    previous.announcements, announcements, announcement_report
                )
            # Keep unchecked sections, even when another section was refreshed.
            refreshed = {(r["course_id"], r["category"]) for r in section_report if r["ok"]}
            merged_content = (course_content or []) + [
                row
                for row in previous.course_content
                if (row.get("course_id"), row.get("category")) not in refreshed
            ]
            publish(
                artifacts_dir, "yanhe", courses, merged_tasks, merged_announcements, merged_content
            )
            failed = sum(not item["ok"] for item in report + announcement_report + section_report)
            return (
                len(courses),
                len(active_courses),
                len(deadlines),
                failed,
                len(announcements or []),
                len(course_content or []),
            )
        finally:
            try:
                context.close()
            except Error:
                pass


def _read_mooc(profile_dir: Path, artifacts_dir: Path, force_login: bool) -> int:
    if not force_login:
        write_status("validating", "正在验证中国大学 MOOC 登录状态…")
    if force_login or not validate_login(profile_dir):
        prompt = (
            "请在 Edge 中完成中国大学 MOOC 登录"
            if force_login
            else "请在 Edge 中重新登录中国大学 MOOC"
        )
        if not login_until_authenticated(
            profile_dir, lambda: wait_for_login_confirmation("mooc", prompt)
        ):
            raise PermissionError("登录未通过，请确认登录完成后重试")

    write_status("running", "正在读取中国大学 MOOC 课程…")
    output = artifacts_dir / "mooc"
    discovery = discover_courses(profile_dir=profile_dir, output_root=output, diagnostics=False)
    courses_file = discovery / "courses.json"
    courses = read_rows(courses_file) if courses_file.is_file() else []
    if not courses:
        raise RuntimeError("未读取到课程，请重新登录")
    write_status("running", "正在提取中国大学 MOOC 作业和测验…")
    probe = probe_deadlines(
        courses_file=courses_file,
        profile_dir=profile_dir,
        output_root=output,
        diagnostics_enabled=False,
        require_complete=True,
    )
    publish(artifacts_dir, "mooc", courses, read_rows(probe / "deadlines.json"))
    return len(courses)


def _master_key() -> bytes | None:
    security = MasterPassword(PROJECT_ROOT / ".data")
    if not security.configured:
        return None
    encoded = os.environ.pop("DDL_RADAR_SESSION_KEY", None)
    if encoded:
        return security.unlock_with_key(base64.b64decode(encoded))
    if security.unlock_from_cache():
        return security.key
    raise PermissionError("软件加密密码已过期，请重新打开程序解锁")


def run(account_id: str, force_login: bool = False, extras: set[str] | None = None) -> None:
    try:
        master_key = _master_key()
        store = AccountStore(PROJECT_ROOT, master_key)
        account = store.get(account_id)
        root = store.artifacts_path(account)
        with open_secure_profile(store.profile_path(account), master_key) as profile_dir:
            messages, failures = _run_sources(
                account.sources, profile_dir, root, force_login, extras or set()
            )
    except Exception as exc:  # noqa: BLE001 - 独立进程必须把错误写回前端
        write_status("error", friendly_error(exc))
        return

    if not messages:
        write_status("error", "；".join(failures) or "没有可更新的平台")
    elif failures:
        write_status("complete", "部分更新：" + "；".join(messages + failures), partial=True)
    else:
        write_status("complete", "数据已更新：" + "；".join(messages))


def _run_sources(
    sources: list[str], profile_dir: Path, artifacts_dir: Path, force_login: bool, extras: set[str]
) -> tuple[list[str], list[str]]:
    messages: list[str] = []
    failures: list[str] = []
    if "mooc" in sources:
        try:
            count = _read_mooc(profile_dir, artifacts_dir, force_login)
            messages.append(f"MOOC {count} 门课程")
        except Exception as exc:  # noqa: BLE001 - 平台失败不应中断其他平台
            failures.append("中国大学 MOOC 更新失败：" + friendly_error(exc))

    if "yanhe" in sources:
        write_status("running", "正在读取延河课堂课程和待办…")
        try:
            (
                course_count,
                active_count,
                deadline_count,
                failed_count,
                announcement_count,
                content_count,
            ) = _read_yanhe(profile_dir, artifacts_dir, extras)
            message = (
                f"延河识别 {course_count} 门课程，"
                f"当前学期 {active_count} 门、{deadline_count} 项待办"
            )
            if "bulletins" in extras:
                message += f"、{announcement_count} 条公告"
            if extras & SECTION_ENDPOINTS:
                message += f"、{content_count} 项课程内容"
            if failed_count:
                failures.append(f"延河课堂 {failed_count} 个接口读取失败")
            messages.append(message)
        except Exception as exc:  # noqa: BLE001 - 保留其他平台成功的结果
            failures.append("延河课堂更新失败：" + friendly_error(exc))
    return messages, failures


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--account", required=True)
    parser.add_argument("--force-login", action="store_true")
    parser.add_argument("--extra", action="append", default=[])
    args = parser.parse_args()
    run(args.account, args.force_login, set(args.extra))


if __name__ == "__main__":
    main()
