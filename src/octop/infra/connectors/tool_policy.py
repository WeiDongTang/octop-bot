"""Per-instance tool policy: which Bots may use a connector, and read-only mode.

Both live in ``connectors.config_json`` beside ``default_open``:

* ``off_for_agents`` — agent ids that do not get this connector's tools.
  Every other agent of the connector's users keeps them (the default).
* ``read_only_tools`` — present only in read-only mode: the base names of the
  tools the MCP server marks ``readOnlyHint``. Agents get just those tools.
"""

from __future__ import annotations

from typing import Any

OFF_FOR_AGENTS_KEY = "off_for_agents"
READ_ONLY_TOOLS_KEY = "read_only_tools"
MAX_OFF_FOR_AGENTS = 500


def read_off_for_agents(config: dict[str, Any] | None) -> list[str]:
    if not isinstance(config, dict):
        return []
    raw = config.get(OFF_FOR_AGENTS_KEY)
    if not isinstance(raw, list):
        return []
    return [str(item) for item in raw if isinstance(item, str) and item]


def read_read_only_tools(config: dict[str, Any] | None) -> list[str] | None:
    """Tool names allowed in read-only mode, or None when read-only is off."""
    if not isinstance(config, dict):
        return None
    raw = config.get(READ_ONLY_TOOLS_KEY)
    if not isinstance(raw, list):
        return None
    return [str(item) for item in raw if isinstance(item, str) and item]


def tool_policy_fields(config: dict[str, Any] | None, *, owner: bool = True) -> dict[str, Any]:
    """API fields for an instance: Bots it is off for, and read-only mode.

    ``owner`` False hides the owner's Bot ids from people it is shared with.
    """
    read_only = read_read_only_tools(config)
    return {
        "off_for_agents": read_off_for_agents(config) if owner else [],
        "read_only": read_only is not None,
        "read_only_tool_count": len(read_only) if read_only is not None else None,
    }


def apply_tool_policy(
    config: dict[str, Any],
    *,
    off_for_agents: list[str] | None = None,
    read_only_tools: list[str] | None | object = ...,
) -> dict[str, Any]:
    """Return ``config`` with the policy keys updated (``...`` leaves read-only alone)."""
    out = dict(config)
    if off_for_agents is not None:
        unique = sorted({a for a in off_for_agents if a})
        if unique:
            out[OFF_FOR_AGENTS_KEY] = unique
        else:
            out.pop(OFF_FOR_AGENTS_KEY, None)
    if read_only_tools is not ...:
        if read_only_tools is None:
            out.pop(READ_ONLY_TOOLS_KEY, None)
        else:
            assert isinstance(read_only_tools, list)
            out[READ_ONLY_TOOLS_KEY] = sorted({str(t) for t in read_only_tools if t})
    return out


def restrict_spec(spec: dict[str, Any], read_only_tools: list[str] | None) -> dict[str, Any]:
    """Limit an MCP spec to the read-only tools (keeping any existing allow list)."""
    if read_only_tools is None:
        return spec
    allowed = set(read_only_tools)
    existing = spec.get("allowed_tools")
    if isinstance(existing, list):
        allowed &= {str(t) for t in existing}
    return {**spec, "allowed_tools": sorted(allowed)}


def read_only_tool_names(tools: list[Any], server_name: str) -> list[str]:
    """Base names of loaded MCP tools whose annotations say ``readOnlyHint``."""
    prefix = f"{server_name}_"
    names: list[str] = []
    for tool in tools:
        metadata = getattr(tool, "metadata", None) or {}
        if metadata.get("readOnlyHint") is not True:
            continue
        name = str(getattr(tool, "name", "") or "")
        names.append(name.removeprefix(prefix))
    return sorted(set(names))


class ToolListUnavailable(RuntimeError):
    """The MCP server listed no tools (unreachable, or the sign-in was refused)."""


async def load_read_only_tools(server_name: str, spec: dict[str, Any]) -> list[str]:
    """Ask the MCP server for its tools and keep those marked read-only.

    The loader skips servers it cannot reach, so an empty list means the
    server could not be asked, not that it has no read-only tools.
    """
    from octop_harness.mcp import aload_mcp_tools

    load_spec = {k: v for k, v in spec.items() if k != "allowed_tools"}
    tools = await aload_mcp_tools({server_name: load_spec})
    if not tools:
        raise ToolListUnavailable(server_name)
    return read_only_tool_names(tools, server_name)
