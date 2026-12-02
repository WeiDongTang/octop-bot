"""Base images can come from a mirror registry instead of anonymous Docker Hub pulls.

Shared CI builders hit Docker Hub's anonymous rate limit (429). The image build takes
``BASE_REGISTRY`` and ``UV_IMAGE`` build args so a builder can pull mirrored copies,
while local and self-hosted builds keep the public defaults.
"""

from __future__ import annotations

import re
from pathlib import Path

DOCKERFILE = Path(__file__).resolve().parents[2] / "deploy/docker/Dockerfile"


def _lines() -> list[str]:
    return DOCKERFILE.read_text(encoding="utf-8").splitlines()


def _from_lines() -> list[str]:
    return [line for line in _lines() if line.startswith("FROM ")]


def test_base_image_args_default_to_public_registries() -> None:
    lines = _lines()
    first_from = next(i for i, line in enumerate(lines) if line.startswith("FROM "))
    global_args = lines[:first_from]
    assert "ARG BASE_REGISTRY=docker.io/library" in global_args
    assert "ARG UV_IMAGE=ghcr.io/astral-sh/uv:0.7" in global_args


def test_every_external_image_goes_through_a_build_arg() -> None:
    stages: set[str] = set()
    for line in _from_lines():
        match = re.fullmatch(r"FROM (\S+) AS (\S+)", line)
        assert match, f"FROM without a stage name: {line}"
        image, stage = match.groups()
        assert image in stages or image.startswith(("${BASE_REGISTRY}/", "${UV_IMAGE}")), (
            f"{line!r} pulls a fixed registry; use ${{BASE_REGISTRY}} or ${{UV_IMAGE}}"
        )
        stages.add(stage)

    for line in _lines():
        copy_from = re.match(r"COPY --from=(\S+)", line)
        if copy_from:
            assert copy_from.group(1) in stages, f"{line!r} copies from an external image"


def test_base_images_keep_their_tags() -> None:
    images = [line.split()[1] for line in _from_lines()]
    assert images.count("${BASE_REGISTRY}/node:20-slim") == 1
    assert images.count("${BASE_REGISTRY}/python:3.12-slim") == 2
    assert "COPY --from=uv /uv /uvx /bin/" in _lines()


def test_cached_layers_stay_ahead_of_source() -> None:
    """Desktop, then locked dependencies, then source: releases rebuild only the tail."""
    text = DOCKERFILE.read_text(encoding="utf-8")
    desktop = text.index("bash /usr/local/bin/bake-desktop.sh")
    deps = text.index("COPY --from=dependency-manifest /manifest/pyproject.toml")
    source = text.index("COPY src/ ./src/")
    assert desktop < deps < source
