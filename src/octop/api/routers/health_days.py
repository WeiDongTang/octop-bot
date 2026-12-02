"""Phone health sharing: daily totals for Chief's check-ins, and proactive messages to notify.

Wire contract: ``mobile/PROTOCOL.md`` → "D. Health check-ins". Every route acts on the
signed-in user's own rows only.
"""

from __future__ import annotations

import asyncio
from datetime import UTC, datetime
from typing import Any, Literal

from fastapi import APIRouter, Depends, Query, Response
from pydantic import BaseModel, Field

from octop.api.deps import current_user, get_server
from octop.infra.health.daily import store_days

router = APIRouter()


class HealthDayBody(BaseModel):
    """One local calendar day; any metric may be missing (no data)."""

    date: str = Field(..., max_length=10, description="The phone's local date, YYYY-MM-DD.")
    steps: float | None = Field(None, description="Step count.")
    active_energy: float | None = Field(None, description="Active energy, kcal.")
    exercise_minutes: float | None = Field(None, description="Exercise time, minutes.")
    sleep_hours: float | None = Field(None, description="Sleep, hours.")
    heart_rate: float | None = Field(None, description="Average heart rate, bpm.")
    resting_heart_rate: float | None = Field(None, description="Resting heart rate, bpm.")
    weight: float | None = Field(None, description="Body weight, kg.")


class HealthUploadBody(BaseModel):
    """Daily totals from the phone, newest days replacing stored ones."""

    timezone: str = Field("UTC", max_length=64, description="The phone's IANA time zone.")
    source: Literal["ios", "android"] = Field(..., description="Which health store they came from.")
    days: list[HealthDayBody] = Field(..., max_length=31, description="At most 31 days.")


class HealthUploadResult(BaseModel):
    stored: int = Field(..., description="Days kept after dropping invalid dates and values.")


class HealthDaysResult(BaseModel):
    days: list[dict[str, Any]] = Field(
        ..., description="Stored days, oldest first: {date, <metric>: value}."
    )
    updated_at: int | None = Field(None, description="Unix seconds of the latest upload.")


class CareMessageItem(BaseModel):
    agent_id: str
    thread_id: str
    message_id: str
    text: str
    pushed_at: int = Field(..., description="Unix seconds.")


class CareMessagesResult(BaseModel):
    messages: list[CareMessageItem]


@router.put(
    "/me/health/days",
    summary="Share daily health totals",
    response_model=HealthUploadResult,
    description="Stores the user's daily health totals (last 31 days kept) so their Chief can "
    "send health check-ins. Invalid dates and out-of-range values are dropped. Limited to "
    "30 uploads an hour (429).",
)
async def put_health_days(
    body: HealthUploadBody,
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> HealthUploadResult:
    raw = [day.model_dump(exclude_none=True) for day in body.days]
    stored = await asyncio.to_thread(
        store_days,
        server.services,
        user.id,
        raw,
        source=body.source,
        timezone=body.timezone,
        today=datetime.now(UTC).date(),
    )
    return HealthUploadResult(stored=stored)


@router.get(
    "/me/health/days",
    summary="Read shared health totals",
    response_model=HealthDaysResult,
)
async def get_health_days(
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> HealthDaysResult:
    days = await asyncio.to_thread(server.services.health_day_repo.list_days, user.id)
    return HealthDaysResult(
        days=[{"date": d.day, **d.metrics} for d in days],
        updated_at=max((d.updated_at for d in days), default=None),
    )


@router.delete(
    "/me/health/days",
    status_code=204,
    summary="Delete shared health totals",
    description="Removes every health day the user shared. Chief stops health check-ins.",
)
async def delete_health_days(
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> Response:
    await asyncio.to_thread(server.services.health_day_repo.delete_all, user.id)
    return Response(status_code=204)


@router.get(
    "/me/care-messages",
    summary="Proactive messages since a time",
    response_model=CareMessagesResult,
    description="Proactive messages any of the user's Bots pushed after `after`, oldest first, "
    "at most 20. Phones turn them into local notifications.",
)
async def get_care_messages(
    after: int = Query(0, ge=0, description="Unix seconds; only messages pushed after it."),
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> CareMessagesResult:
    rows = await asyncio.to_thread(
        server.services.care_push_repo.list_messages_for_user, user.id, after=after
    )
    return CareMessagesResult(
        messages=[
            CareMessageItem(
                agent_id=r.agent_id,
                thread_id=r.thread_id,
                message_id=r.message_id,
                text=r.text,
                pushed_at=r.pushed_at,
            )
            for r in rows
        ]
    )
