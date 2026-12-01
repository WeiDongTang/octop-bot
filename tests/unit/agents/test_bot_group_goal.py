"""Goal v2 plans: draft validation, program checks on deliveries and the budget."""

from __future__ import annotations

import io
from typing import Any

import pytest
from docx import Document
from openpyxl import Workbook
from pydantic import ValidationError

from octop.infra.bot_groups.checks import header_row, headings, run_checks
from octop.infra.bot_groups.goal import (
    Goal,
    GoalTask,
    draft_issues,
    member_turn_budget,
    model_call_estimate,
)


def plan(**task: Any) -> Goal:
    body = {
        "id": "t1",
        "assignee_id": "a",
        "task": "Write it",
        "deliverables": [{"id": "f", "path": "out/report.md", "kind": "md", "sections": ["Intro"]}],
        "checks": [{"id": "c1", "kind": "exists", "deliverable": "f"}],
        **task,
    }
    return Goal.model_validate(
        {"title": "G", "criteria": "done", "stages": [{"id": "s1", "title": "S", "tasks": [body]}]}
    )


def codes(goal: Goal, members: list[str] = ["a", "b"]) -> list[str]:  # noqa: B006
    return [issue.split(" ", 1)[0] for issue in draft_issues(goal, members)]


def test_a_sound_plan_has_no_issues():
    assert codes(plan()) == []


@pytest.mark.parametrize(
    ("task", "expected"),
    [
        ({"assignee_id": "z"}, "assignee_not_member"),
        (
            {"checks": [{"id": "c1", "kind": "manual", "text": "Looks right"}]},
            "automatic_check_required",
        ),
        (
            {"deliverables": [{"id": "f", "path": "../escape.md", "kind": "md"}]},
            "deliverable_path_invalid",
        ),
        (
            {
                "deliverables": [
                    {"id": "f", "path": "Report.md", "kind": "md"},
                    {"id": "g", "path": "report.md", "kind": "md"},
                ],
                "checks": [
                    {"id": "c1", "kind": "exists", "deliverable": "f"},
                    {"id": "c2", "kind": "exists", "deliverable": "g"},
                ],
            },
            "deliverable_path_collision",
        ),
        (
            {"checks": [{"id": "c1", "kind": "exists", "deliverable": "nope"}]},
            "check_target_missing",
        ),
        (
            {
                "deliverables": [{"id": "f", "path": "deck.pptx", "kind": "pptx"}],
                "checks": [
                    {"id": "c1", "kind": "table_columns", "deliverable": "f", "columns": ["A"]}
                ],
            },
            "check_kind_mismatch",
        ),
        (
            {
                "deliverables": [{"id": "f", "path": "a.md", "kind": "md"}],
                "checks": [{"id": "c1", "kind": "sections", "deliverable": "f"}],
            },
            "sections_missing",
        ),
        (
            {
                "checks": [
                    {"id": "c1", "kind": "exists", "deliverable": "f"},
                    {"id": "c2", "kind": "review", "reviewer_id": "a"},
                ]
            },
            "reviewer_is_assignee",
        ),
    ],
)
def test_each_problem_comes_back_as_a_fixed_code(task, expected):
    assert expected in codes(plan(**task))


def test_tasks_need_a_check_and_reviews_widen_the_budget():
    with pytest.raises(ValidationError):
        GoalTask(id="t", task="x", checks=[])
    reviewed = plan(
        checks=[
            {"id": "c1", "kind": "exists", "deliverable": "f"},
            {"id": "c2", "kind": "review", "reviewer_id": "b"},
        ]
    )
    assert member_turn_budget(plan()) == 3
    assert member_turn_budget(reviewed) == 6
    assert model_call_estimate(reviewed) == 6 + 2 + 1


def _docx(*titles: tuple[str, str]) -> bytes:
    document = Document()
    for style, text in titles:
        if style == "h":
            document.add_heading(text, level=1)
        else:
            document.add_paragraph(text)
    buffer = io.BytesIO()
    document.save(buffer)
    return buffer.getvalue()


def _xlsx(*rows: list[str]) -> bytes:
    book = Workbook()
    for row in rows:
        book.active.append(row)
    buffer = io.BytesIO()
    book.save(buffer)
    return buffer.getvalue()


def test_headings_and_tables_read_from_each_file_kind():
    assert headings("md", b"# Intro\ntext\n## Risks ##\n") == ["Intro", "Risks"]
    assert headings("docx", _docx(("h", "概述"), ("p", "正文"), ("h", "风险"))) == ["概述", "风险"]
    assert headings("docx", b"not a zip") is None
    assert header_row("csv", "名称,价格\nA,1\n".encode()) == ["名称", "价格"]
    assert header_row("md", b"intro\n\n| Name | Price |\n|---|---:|\n| A | 1 |\n") == [
        "Name",
        "Price",
    ]
    assert header_row("xlsx", _xlsx([], ["Name", "Price"], ["A", "1"])) == ["Name", "Price"]
    assert header_row("md", b"no table here") is None


def test_run_checks_reports_what_is_missing_and_leaves_judgement_pending():
    task = (
        plan(
            deliverables=[
                {"id": "doc", "path": "r.md", "kind": "md", "sections": ["Intro", "Risks"]},
                {"id": "sheet", "path": "t.csv", "kind": "csv"},
                {"id": "gone", "path": "missing.md", "kind": "md"},
            ],
            checks=[
                {"id": "sec", "kind": "sections", "deliverable": "doc"},
                {
                    "id": "cols",
                    "kind": "table_columns",
                    "deliverable": "sheet",
                    "columns": ["名称", "价格"],
                },
                {"id": "open", "kind": "opens", "deliverable": "sheet"},
                {"id": "there", "kind": "exists", "deliverable": "gone"},
                {"id": "eye", "kind": "manual", "text": "Tone fits"},
            ],
        )
        .stages[0]
        .tasks[0]
    )
    files = {
        "goal/x/r.md": b"# Intro\nhello\n",
        "goal/x/t.csv": "名称,价格\nA,1\n".encode(),
    }
    results = {r.check_id: r for r in run_checks(task, "goal/x", files.get)}
    assert results["sec"].passed is False and "Risks" in results["sec"].detail
    assert results["cols"].passed is True
    assert results["open"].passed is True
    assert results["there"].passed is False and "not found" in results["there"].detail
    assert results["eye"].passed is None


def test_v1_goal_upgrades_and_keeps_its_evidence():
    goal = Goal.model_validate(
        {
            "title": "Old",
            "criteria": "c",
            "status": "active",
            "stages": [
                {"title": "Done one", "assignee_id": "a", "status": "done", "evidence": "m1"},
                {"title": "Next", "assignee_id": None},
            ],
        }
    )
    first, second = goal.stages
    assert (first.status, first.tasks[0].status, first.tasks[0].result_message_ids) == (
        "passed",
        "passed",
        ["m1"],
    )
    assert (second.id, second.status, second.tasks[0].assignee_id) == ("s2", "pending", None)
    assert goal.current() is second
    assert Goal.model_validate_json(goal.model_dump_json()) == goal
