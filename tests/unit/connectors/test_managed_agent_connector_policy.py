"""Managed (ACP) agents honour a connector's off-for-Bot and read-only settings.

ACP cannot filter a server's tools, so a read-only connector is left out.
"""

from __future__ import annotations

import json

import pytest
from tests.unit.connectors.test_qcc_grant import grant  # noqa: F401  (fixture)

from octop.infra.connectors.tool_policy import apply_tool_policy


@pytest.mark.asyncio
async def test_policy_applies_to_managed_agent_specs(grant) -> None:  # noqa: F811
    _pool, repo, svc = grant
    assert "qcc__grant" in await svc.mcp_configs_for_user(1, agent_id="bot-a")

    repo.update_config_json("grant", json.dumps(apply_tool_policy({}, off_for_agents=["bot-a"])))
    assert await svc.mcp_configs_for_user(1, agent_id="bot-a") == {}
    assert "qcc__grant" in await svc.mcp_configs_for_user(1, agent_id="bot-b")

    repo.update_config_json("grant", json.dumps(apply_tool_policy({}, read_only_tools=["search"])))
    assert await svc.mcp_configs_for_user(1, agent_id="bot-b") == {}
