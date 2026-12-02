"""``OCTOP_ACCESS_LOG`` switches uvicorn's per-request access log."""

from __future__ import annotations

import pytest

from octop import launch


@pytest.mark.parametrize(
    ("value", "enabled"),
    [
        (None, True),
        ("", True),
        ("1", True),
        ("on", True),
        ("0", False),
        ("off", False),
        ("OFF ", False),
    ],
)
def test_access_log_switch(
    monkeypatch: pytest.MonkeyPatch, value: str | None, enabled: bool
) -> None:
    if value is None:
        monkeypatch.delenv("OCTOP_ACCESS_LOG", raising=False)
    else:
        monkeypatch.setenv("OCTOP_ACCESS_LOG", value)
    assert launch._access_log() is enabled


def test_every_listener_gets_the_switch() -> None:
    import inspect

    source = inspect.getsource(launch.run_foreground)
    assert source.count("uvicorn.Config(") == source.count("access_log=access_log")


def test_request_log_hides_query_credentials() -> None:
    import logging

    from octop.infra.utils.log_redact import QuerySecretFilter, redact_query_secrets

    assert (
        redact_query_secrets("/api/agents/A1/chat/ws?token=eyJ.abc.def&lang=zh")
        == "/api/agents/A1/chat/ws?token=REDACTED&lang=zh"
    )
    assert redact_query_secrets("/dl?x=1&ticket=t1&Access_Token=a") == (
        "/dl?x=1&ticket=REDACTED&Access_Token=REDACTED"
    )
    assert redact_query_secrets("/api/health?tokens=1") == "/api/health?tokens=1"

    record = logging.LogRecord(
        "uvicorn.error",
        logging.INFO,
        "",
        0,
        '%s - "WebSocket %s" [accepted]',
        ("1.2.3.4:0", "/ws?token=secret"),
        None,
    )
    assert QuerySecretFilter().filter(record)
    assert "secret" not in record.getMessage()
    assert "token=REDACTED" in record.getMessage()


def test_filter_is_installed_after_uvicorn_logging_config() -> None:
    import inspect

    source = inspect.getsource(launch.run_foreground)
    assert source.index("install_query_secret_filter()") > source.rindex("uvicorn.Config(")
