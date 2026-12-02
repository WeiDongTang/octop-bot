"""Per-instance tool policy helpers."""

from __future__ import annotations

from types import SimpleNamespace

from octop.infra.connectors.tool_policy import (
    apply_tool_policy,
    read_off_for_agents,
    read_only_tool_names,
    read_read_only_tools,
    restrict_spec,
    tool_policy_fields,
)


def test_policy_round_trips_through_config() -> None:
    config = apply_tool_policy(
        {"default_open": True},
        off_for_agents=["b", "a", "b"],
        read_only_tools=["search", "list", "search"],
    )
    assert config["default_open"] is True
    assert read_off_for_agents(config) == ["a", "b"]
    assert read_read_only_tools(config) == ["list", "search"]
    assert tool_policy_fields(config) == {
        "off_for_agents": ["a", "b"],
        "read_only": True,
        "read_only_tool_count": 2,
    }
    cleared = apply_tool_policy(config, off_for_agents=[], read_only_tools=None)
    assert cleared == {"default_open": True}
    # ``...`` leaves read-only as it was.
    kept = apply_tool_policy(config, off_for_agents=[])
    assert read_read_only_tools(kept) == ["list", "search"]


def test_read_only_keeps_the_marked_tools_within_any_existing_allow_list() -> None:
    assert restrict_spec({"url": "x"}, None) == {"url": "x"}
    assert restrict_spec({"url": "x"}, ["b", "a"])["allowed_tools"] == ["a", "b"]
    narrowed = restrict_spec({"allowed_tools": ["a", "c"]}, ["a", "b"])
    assert narrowed["allowed_tools"] == ["a"]


def test_read_only_tool_names_strip_the_server_prefix() -> None:
    tools = [
        SimpleNamespace(name="docs_search", metadata={"readOnlyHint": True}),
        SimpleNamespace(name="docs_delete", metadata={"destructiveHint": True}),
        SimpleNamespace(name="docs_create", metadata=None),
    ]
    assert read_only_tool_names(tools, "docs") == ["search"]


def test_people_it_is_shared_with_do_not_see_the_owners_bots() -> None:
    config = apply_tool_policy({}, off_for_agents=["owner-bot"], read_only_tools=["search"])
    assert tool_policy_fields(config, owner=False) == {
        "off_for_agents": [],
        "read_only": True,
        "read_only_tool_count": 1,
    }
