"""Output formatting helpers for mcmcp CLI."""

from __future__ import annotations

import json
import sys
from typing import Any

import click


def emit_json(data: Any, compact: bool = False) -> None:
    if compact:
        click.echo(json.dumps(data, ensure_ascii=False, separators=(",", ":")))
    else:
        click.echo(json.dumps(data, ensure_ascii=False, indent=2))


def emit_error(code: str, message: str, as_json: bool = False, details: Any = None) -> None:
    if as_json:
        payload: dict[str, Any] = {"ok": False, "error_code": code, "error": message}
        if details is not None:
            payload["details"] = details
        click.echo(json.dumps(payload, ensure_ascii=False, indent=2), err=True)
    else:
        click.secho(f"[{code}] {message}", fg="red", err=True)


def parse_kv_args(pairs: tuple[str, ...], raw_json: str | None = None) -> dict[str, Any]:
    """Parse --args JSON object and/or key=value pairs (with automatic JSON scalar typing)."""
    result: dict[str, Any] = {}
    if raw_json:
        parsed = json.loads(raw_json)
        if not isinstance(parsed, dict):
            raise click.BadParameter("--args must be a JSON object")
        result.update(parsed)
    for item in pairs:
        if "=" not in item:
            raise click.BadParameter(f"Expected key=value, got: {item}")
        k, v = item.split("=", 1)
        k = k.strip()
        try:
            result[k] = json.loads(v)
        except json.JSONDecodeError:
            result[k] = v
    return result


def handle_exit(code: int) -> None:
    sys.exit(code)
