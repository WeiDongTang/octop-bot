"""The scripted model server in tests/support/fake_llm.py answers like an OpenAI endpoint."""

from __future__ import annotations

import json

import httpx
import pytest

from tests.support.fake_llm import FakeLLM, Reply, ToolCall


def _ask(model: str, text: str, *, stream: bool = False) -> dict[str, object]:
    return {"model": model, "stream": stream, "messages": [{"role": "user", "content": text}]}


async def test_non_streaming_reply_carries_tool_calls() -> None:
    async with FakeLLM() as llm, httpx.AsyncClient(base_url=llm.base_url) as http:
        llm.script("m", Reply("thinking", tool_calls=[ToolCall("ls", {"path": "/"})]))
        body = (await http.post("/chat/completions", json=_ask("m", "hi"))).json()

    choice = body["choices"][0]
    assert choice["finish_reason"] == "tool_calls"
    assert choice["message"]["content"] == "thinking"
    call = choice["message"]["tool_calls"][0]["function"]
    assert (call["name"], json.loads(call["arguments"])) == ("ls", {"path": "/"})
    llm.assert_drained()


async def test_unmatched_requests_get_the_fallback_and_keep_the_step() -> None:
    async with (
        FakeLLM(fallback="(fallback)") as llm,
        httpx.AsyncClient(base_url=llm.base_url) as http,
    ):
        llm.script("m", Reply("scripted", match="report"))
        first = await http.post("/chat/completions", json=_ask("m", "title this", stream=True))
        second = await http.post(
            "/chat/completions", json=_ask("m", "write the report", stream=True)
        )

    assert '"(fallback)"' in first.text
    assert '"scripted"' in second.text and second.text.endswith("data: [DONE]\n\n")
    assert [r.last_input for r in llm.unscripted] == ["title this"]
    llm.assert_drained()


async def test_assert_drained_names_unused_steps() -> None:
    async with FakeLLM() as llm:
        llm.script("m", Reply("never asked"))
        with pytest.raises(AssertionError, match="'m': 1"):
            llm.assert_drained()
