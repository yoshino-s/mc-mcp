"""Auto-discovery for dynamically started/stopped MC MCP Bridge instances."""

from __future__ import annotations

import concurrent.futures
import json
import os
import socket
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 25580
DEFAULT_SCAN_START = 25580
DEFAULT_SCAN_END = 25595
BEACON_DIR = Path.home() / ".mcmcp" / "instances"


@dataclass
class DiscoveredInstance:
    url: str
    host: str
    port: int
    source: str
    token: str | None = None
    pid: int | None = None
    cwd: str | None = None
    health: dict[str, Any] = field(default_factory=dict)

    @property
    def in_world(self) -> bool:
        return bool(self.health.get("in_world", False))

    @property
    def side(self) -> str:
        return str(self.health.get("side", "unknown"))

    @property
    def loader(self) -> str:
        return str(self.health.get("loader", "unknown"))

    @property
    def mc_version(self) -> str:
        return str(self.health.get("minecraft_version", "unknown"))

    def to_dict(self) -> dict[str, Any]:
        return {
            "url": self.url,
            "host": self.host,
            "port": self.port,
            "source": self.source,
            "pid": self.pid,
            "cwd": self.cwd,
            "loader": self.loader,
            "minecraft_version": self.mc_version,
            "side": self.side,
            "in_world": self.in_world,
            "tool_count": self.health.get("tool_count"),
            "integrations": self.health.get("integrations", []),
        }


def _pid_alive(pid: int) -> bool:
    if pid <= 0:
        return False
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except OSError:
        return False


def _tcp_open(host: str, port: int, timeout: float = 0.15) -> bool:
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return True
    except OSError:
        return False


def probe_health(url: str, timeout: float = 0.8) -> dict[str, Any] | None:
    """Probe /health on a candidate MC MCP Bridge URL. Returns JSON dict if valid, else None."""
    target = url.rstrip("/") + "/health"
    req = urllib.request.Request(target, method="GET", headers={"Accept": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            if resp.status != 200:
                return None
            data = json.loads(resp.read().decode("utf-8"))
            if isinstance(data, dict) and data.get("ok") is True:
                return data
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, OSError, ValueError):
        return None
    return None


def _parse_url(url: str) -> tuple[str, int]:
    cleaned = url.strip().rstrip("/")
    if "://" not in cleaned:
        cleaned = "http://" + cleaned
    without_scheme = cleaned.split("://", 1)[1].split("/", 1)[0]
    if ":" in without_scheme:
        h, p = without_scheme.rsplit(":", 1)
        return h, int(p)
    return without_scheme, DEFAULT_PORT


def _load_beacons(prune_stale: bool = True) -> list[dict[str, Any]]:
    beacons: list[dict[str, Any]] = []
    if not BEACON_DIR.is_dir():
        return beacons
    for path in sorted(BEACON_DIR.glob("*.json")):
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            pid = data.get("pid")
            if isinstance(pid, int) and not _pid_alive(pid):
                if prune_stale:
                    path.unlink(missing_ok=True)
                continue
            data["_beacon_path"] = str(path)
            beacons.append(data)
        except Exception:
            continue
    return beacons


def _load_local_configs(search_roots: list[Path] | None = None) -> list[dict[str, Any]]:
    """Search nearby config/mcmcp.json files for configured host/port/authToken."""
    configs: list[dict[str, Any]] = []
    roots = list(search_roots or [])
    cwd = Path.cwd()
    roots.extend([cwd, cwd.parent])
    # Also scan immediate children of cwd (e.g. game instance folders)
    try:
        for child in cwd.iterdir():
            if child.is_dir() and not child.name.startswith("."):
                roots.append(child)
    except OSError:
        pass

    seen: set[Path] = set()
    for root in roots:
        for rel in ("config/mcmcp.json", "run/config/mcmcp.json", ".minecraft/config/mcmcp.json"):
            cfg_path = (root / rel).resolve()
            if cfg_path in seen or not cfg_path.is_file():
                continue
            seen.add(cfg_path)
            try:
                data = json.loads(cfg_path.read_text(encoding="utf-8"))
                if isinstance(data, dict):
                    data["_config_path"] = str(cfg_path)
                    configs.append(data)
            except Exception:
                continue
    return configs


def discover_instances(
    explicit_url: str | None = None,
    explicit_host: str | None = None,
    explicit_port: int | None = None,
    explicit_token: str | None = None,
    scan_range: tuple[int, int] = (DEFAULT_SCAN_START, DEFAULT_SCAN_END),
    timeout: float = 0.6,
) -> list[DiscoveredInstance]:
    """Discover all live MC MCP Bridge HTTP servers using beacons, configs, env vars, and port scan."""
    candidates: dict[str, dict[str, Any]] = {}

    def add_candidate(url: str, source: str, token: str | None = None, pid: int | None = None, cwd: str | None = None) -> None:
        norm = url.strip().rstrip("/")
        if "://" not in norm:
            norm = "http://" + norm
        host, port = _parse_url(norm)
        norm = f"http://{host}:{port}"
        if norm not in candidates:
            candidates[norm] = {
                "url": norm,
                "host": host,
                "port": port,
                "source": source,
                "token": token,
                "pid": pid,
                "cwd": cwd,
            }
        else:
            if token and not candidates[norm]["token"]:
                candidates[norm]["token"] = token
            if pid and not candidates[norm]["pid"]:
                candidates[norm]["pid"] = pid
            if cwd and not candidates[norm]["cwd"]:
                candidates[norm]["cwd"] = cwd

    env_token = explicit_token or os.environ.get("MCMCP_TOKEN") or None

    # 1. Explicit flags
    if explicit_url:
        add_candidate(explicit_url, "flag:--url", token=env_token)
    elif explicit_port is not None:
        h = explicit_host or os.environ.get("MCMCP_HOST") or DEFAULT_HOST
        add_candidate(f"http://{h}:{explicit_port}", "flag:--port", token=env_token)

    # 2. Environment variables only when no explicit endpoint was selected.
    elif os.environ.get("MCMCP_URL"):
        add_candidate(os.environ["MCMCP_URL"], "env:MCMCP_URL", token=env_token)
    elif os.environ.get("MCMCP_PORT"):
        try:
            ep = int(os.environ["MCMCP_PORT"])
            eh = os.environ.get("MCMCP_HOST", DEFAULT_HOST)
            add_candidate(f"http://{eh}:{ep}", "env:MCMCP_PORT", token=env_token)
        except ValueError:
            pass

    # If user explicitly specified --url or --port, only probe that target
    if explicit_url or explicit_port is not None:
        found: list[DiscoveredInstance] = []
        for c in candidates.values():
            health = probe_health(c["url"], timeout=timeout)
            if health is not None:
                found.append(
                    DiscoveredInstance(
                        url=c["url"],
                        host=c["host"],
                        port=c["port"],
                        source=c["source"],
                        token=c["token"],
                        pid=c["pid"],
                        cwd=c["cwd"],
                        health=health,
                    )
                )
        return found

    # 3. Runtime discovery beacons (~/.mcmcp/instances/*.json)
    for b in _load_beacons(prune_stale=True):
        url = b.get("url") or f"http://{b.get('host', DEFAULT_HOST)}:{b.get('port', DEFAULT_PORT)}"
        add_candidate(url, "beacon", token=env_token, pid=b.get("pid"), cwd=b.get("cwd"))

    # 4. Local config/mcmcp.json files (also harvests authToken if configured)
    for cfg in _load_local_configs():
        host = str(cfg.get("host") or DEFAULT_HOST)
        port = int(cfg.get("port") or DEFAULT_PORT)
        tok = env_token or (str(cfg.get("authToken")) if cfg.get("authToken") else None)
        add_candidate(f"http://{host}:{port}", f"config:{cfg.get('_config_path', 'mcmcp.json')}", token=tok)

    # 5. Default port range scan on localhost
    scan_host = explicit_host or os.environ.get("MCMCP_HOST") or DEFAULT_HOST
    for p in range(scan_range[0], scan_range[1] + 1):
        add_candidate(f"http://{scan_host}:{p}", "port-scan", token=env_token)

    def _probe_one(c: dict[str, Any]) -> DiscoveredInstance | None:
        if not _tcp_open(c["host"], c["port"], timeout=min(0.15, timeout)):
            return None
        health = probe_health(c["url"], timeout=timeout)
        if health is None:
            return None
        return DiscoveredInstance(
            url=c["url"],
            host=c["host"],
            port=c["port"],
            source=c["source"],
            token=c["token"],
            pid=c["pid"],
            cwd=c["cwd"],
            health=health,
        )

    live: list[DiscoveredInstance] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        for res in pool.map(_probe_one, candidates.values()):
            if res is not None:
                live.append(res)

    # Sort: explicit/env/beacon first, then in_world=True, then client over dedicated_server, then port asc
    def sort_key(inst: DiscoveredInstance) -> tuple[int, int, int, int]:
        src_prio = 0 if inst.source.startswith(("flag:", "env:")) else (1 if inst.source == "beacon" else 2)
        world_prio = 0 if inst.in_world else 1
        side_prio = 0 if inst.side == "client" else 1
        return (src_prio, world_prio, side_prio, inst.port)

    live.sort(key=sort_key)
    return live


def resolve_instance(
    explicit_url: str | None = None,
    explicit_host: str | None = None,
    explicit_port: int | None = None,
    explicit_token: str | None = None,
    wait_seconds: float = 0.0,
    require_in_world: bool = False,
) -> DiscoveredInstance | None:
    """Resolve the active MC MCP Bridge instance, optionally waiting until Minecraft starts."""
    deadline = time.monotonic() + max(0.0, wait_seconds)
    while True:
        instances = discover_instances(
            explicit_url=explicit_url,
            explicit_host=explicit_host,
            explicit_port=explicit_port,
            explicit_token=explicit_token,
        )
        if require_in_world:
            instances = [i for i in instances if i.in_world]
        if instances:
            return instances[0]
        if time.monotonic() >= deadline:
            return None
        time.sleep(0.5)
