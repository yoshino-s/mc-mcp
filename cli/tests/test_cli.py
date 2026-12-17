"""Tests for mcmcp Click CLI: auto-discovery, dynamic reconnect, and full MCP tool coverage."""

from __future__ import annotations

import base64
import json
import os
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from typing import Any

import pytest
from click.testing import CliRunner

from mcmcp_cli import discovery
from mcmcp_cli.cli import main


TINY_PNG = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
)


class MockMcpServer:
    """In-process mock of MC MCP Bridge HTTP server."""

    def __init__(self, auth_token: str | None = None, in_world: bool = True) -> None:
        self.auth_token = auth_token
        self.in_world = in_world
        self.calls: list[tuple[str, dict[str, Any]]] = []
        parent = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
                pass

            def _send_json(self, status: int, data: Any) -> None:
                raw = json.dumps(data).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def _check_auth(self) -> bool:
                if not parent.auth_token:
                    return True
                return self.headers.get("Authorization") == f"Bearer {parent.auth_token}"

            def do_GET(self) -> None:  # noqa: N802
                if self.path == "/health":
                    self._send_json(
                        200,
                        {
                            "ok": True,
                            "loader": "neoforge",
                            "minecraft_version": "1.21.1",
                            "side": "client",
                            "in_world": parent.in_world,
                            "tool_count": 48,
                            "integrations": [{"id": "ae2", "enabled": True}],
                        },
                    )
                    return
                if not self._check_auth():
                    self._send_json(401, {"error": "Unauthorized"})
                    return
                if self.path == "/tools":
                    self._send_json(
                        200,
                        {
                            "tools": [
                                {"name": "mc_get_capabilities", "description": "Capabilities"},
                                {"name": "mc_get_ui_info", "description": "UI Info"},
                                {"name": "ae2_plan_crafting", "description": "AE2 Plan"},
                            ],
                            "integrations": [{"id": "ae2", "enabled": True}],
                        },
                    )
                    return
                self._send_json(404, {"error": "Not found"})

            def do_POST(self) -> None:  # noqa: N802
                if not self._check_auth():
                    self._send_json(401, {"error": "Unauthorized"})
                    return
                length = int(self.headers.get("Content-Length", "0"))
                body = json.loads(self.rfile.read(length).decode("utf-8"))
                params = body.get("params", {})
                tool_name = params.get("name", "")
                args = params.get("arguments", {})
                parent.calls.append((tool_name, args))

                content: list[dict[str, Any]] = [
                    {
                        "type": "text",
                        "text": json.dumps({"tool": tool_name, "args": args, "ok": True}),
                    }
                ]
                if tool_name in ("mc_take_screenshot", "mc_get_ui_info") and (
                    tool_name == "mc_take_screenshot" or args.get("include_screenshot")
                ):
                    content.append(
                        {
                            "type": "image",
                            "mimeType": "image/png",
                            "data": base64.b64encode(TINY_PNG).decode("ascii"),
                        }
                    )

                self._send_json(
                    200,
                    {
                        "jsonrpc": "2.0",
                        "id": body.get("id"),
                        "result": {"content": content, "isError": False},
                    },
                )

        self.httpd = HTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.httpd.server_address[1]
        self.url = f"http://127.0.0.1:{self.port}"
        self._thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)

    def start(self) -> "MockMcpServer":
        self._thread.start()
        return self

    def stop(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()


def test_beacon_discovery_and_stale_pruning(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    beacon_dir = tmp_path / "instances"
    beacon_dir.mkdir()
    monkeypatch.setattr(discovery, "BEACON_DIR", beacon_dir)

    # Stale beacon with dead PID should be pruned
    stale = beacon_dir / "99999999-25599.json"
    stale.write_text(json.dumps({"pid": 99999999, "host": "127.0.0.1", "port": 25599}), encoding="utf-8")

    server = MockMcpServer().start()
    try:
        live = beacon_dir / f"{os.getpid()}-{server.port}.json"
        live.write_text(
            json.dumps({"pid": os.getpid(), "host": "127.0.0.1", "port": server.port, "url": server.url}),
            encoding="utf-8",
        )

        found = discovery.discover_instances(scan_range=(25580, 25580))
        assert len(found) == 1
        assert found[0].port == server.port
        assert found[0].source == "beacon"
        assert found[0].loader == "neoforge"
        assert not stale.exists()
    finally:
        server.stop()


def test_cli_commands_and_screenshot_save(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    beacon_dir = tmp_path / "instances"
    beacon_dir.mkdir()
    monkeypatch.setattr(discovery, "BEACON_DIR", beacon_dir)

    server = MockMcpServer(auth_token="secret-xyz").start()
    runner = CliRunner()
    try:
        # Write beacon so CLI finds server without --url/--port
        (beacon_dir / f"{os.getpid()}-{server.port}.json").write_text(
            json.dumps({"pid": os.getpid(), "host": "127.0.0.1", "port": server.port, "url": server.url}),
            encoding="utf-8",
        )

        # status
        res = runner.invoke(main, ["--token", "secret-xyz", "status"])
        assert res.exit_code == 0, res.output
        data = json.loads(res.output)
        assert data["tool"] == "mc_get_capabilities"
        assert data["endpoint"] == server.url

        # ui info with screenshot save
        shot = tmp_path / "gui.png"
        res = runner.invoke(main, ["--token", "secret-xyz", "ui", "info", "--include-empty", "--screenshot", str(shot)])
        assert res.exit_code == 0, res.output
        data = json.loads(res.output)
        assert data["tool"] == "mc_get_ui_info"
        assert data["args"]["include_empty_slots"] is True
        assert data["args"]["include_screenshot"] is True
        assert data["args"]["crop_to_gui"] is True
        assert shot.exists() and shot.read_bytes() == TINY_PNG

        # ui hover & drag & click
        res = runner.invoke(main, ["--token", "secret-xyz", "ui", "hover", "--slot", "4"])
        assert res.exit_code == 0, res.output
        assert json.loads(res.output)["args"] == {"slot_index": 4}

        res = runner.invoke(main, ["--token", "secret-xyz", "ui", "drag", "--from-slot", "0", "--to-slot", "8", "--steps", "12"])
        assert res.exit_code == 0, res.output
        assert json.loads(res.output)["args"]["steps"] == 12

        # machine inspect + mod-specific machine commands
        res = runner.invoke(main, ["--token", "secret-xyz", "machine", "inspect", "--side", "north"])
        assert res.exit_code == 0, res.output
        assert json.loads(res.output)["tool"] == "mc_inspect_machine"

        res = runner.invoke(main, ["--token", "secret-xyz", "machine", "mek", "-x", "1", "-y", "64", "-z", "2"])
        assert res.exit_code == 0, res.output
        assert json.loads(res.output)["tool"] == "mek_get_machine_info"

        for subcmd, expected_tool in [
            ("enderio", "enderio_get_block_info"),
            ("pipez", "pipez_get_pipe_info"),
            ("pipez-network", "pipez_scan_network"),
            ("extcraft", "extcraft_get_block_info"),
            ("create", "create_get_block_info"),
            ("oritech", "oritech_get_machine_info"),
            ("botania", "botania_get_block_info"),
            ("mm", "mm_get_machine_info"),
            ("de", "de_get_block_info"),
            ("mi", "mi_get_machine_info"),
            ("mi-scan", "mi_scan_machines"),
            ("ie", "ie_get_block_info"),
            ("ie-wires", "ie_get_wire_network"),
            ("fs", "fs_inspect_drawer"),
            ("fs-controller", "fs_controller_inventory"),
            ("astral", "astral_get_block_info"),
            ("astral-progress", "astral_get_player_progress"),
            ("if", "if_get_machine_info"),
            ("if-mycelial", "if_get_mycelial_network"),
            ("useless", "useless_inspect_machine"),
            ("stretcher", "stretcher_inspect_machine"),
            ("ars", "ars_get_block_info"),
            ("ars-magic", "ars_get_player_magic"),
            ("irons", "irons_get_block_info"),
            ("irons-magic", "irons_get_player_magic"),
            ("sophstorage", "sophstorage_inspect"),
            ("sbp", "sbp_inspect_backpacks"),
            ("pnc", "pnc_get_block_info"),
            ("reactor", "reactor_get_info"),
            ("flux", "flux_get_info"),
            ("bees", "bees_get_hive_info"),
            ("jdt", "jdt_inspect"),
            ("eae", "eae_inspect_machine"),
            ("ae2cs", "ae2cs_inspect"),
            ("ae2lt", "ae2lt_inspect"),
            ("omni", "omni_inspect"),
            ("neoeco", "neoeco_inspect"),
        ]:
            res = runner.invoke(main, ["--token", "secret-xyz", "machine", subcmd])
            assert res.exit_code == 0, res.output
            assert json.loads(res.output)["tool"] == expected_tool

        # world dimensions, locate-biome, locate-structure & enhanced cmd run
        res = runner.invoke(main, ["--token", "secret-xyz", "world", "dimensions", "--filter", "nether"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_list_dimensions"
        assert payload["args"]["filter"] == "nether"

        res = runner.invoke(
            main,
            [
                "--token", "secret-xyz", "world", "locate-biome", "cherry_grove",
                "--dimension", "minecraft:overworld", "-x", "100", "-y", "64", "-z", "-50", "--radius", "4000",
            ],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_locate_biome"
        assert payload["args"]["biome"] == "cherry_grove"
        assert payload["args"]["dimension"] == "minecraft:overworld"
        assert payload["args"]["radius"] == 4000

        res = runner.invoke(
            main,
            [
                "--token", "secret-xyz", "world", "locate-structure", "#minecraft:village",
                "--radius-chunks", "80", "--skip-explored",
            ],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_locate_structure"
        assert payload["args"]["structure"] == "#minecraft:village"
        assert payload["args"]["radius_chunks"] == 80
        assert payload["args"]["skip_explored"] is True

        res = runner.invoke(
            main,
            [
                "--token", "secret-xyz", "cmd", "run", "time query daytime",
                "--dimension", "minecraft:the_nether", "--as-console",
            ],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_execute_command"
        assert payload["args"]["command"] == "time query daytime"
        assert payload["args"]["dimension"] == "minecraft:the_nether"
        assert payload["args"]["as_console"] is True

        res = runner.invoke(
            main,
            ["--token", "secret-xyz", "machine", "sbp", "--search", "diamond", "--placed-only"],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "sbp_inspect_backpacks"
        assert payload["args"]["search"] == "diamond"
        assert payload["args"]["include_carried"] is False

        res = runner.invoke(main, ["--token", "secret-xyz", "rs", "submit", "--target", "minecraft:iron_ingot", "--amount", "32"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "rs_submit_crafting"
        assert payload["args"]["target"] == "minecraft:iron_ingot"
        assert payload["args"]["amount"] == 32

        # ae2 planners + multi-planner plan + cached execute + stall + patterns + addon overviews
        res = runner.invoke(main, ["--token", "secret-xyz", "ae2", "planners"])
        assert res.exit_code == 0, res.output
        assert json.loads(res.output)["tool"] == "ae2_list_planners"

        res = runner.invoke(
            main,
            [
                "--token", "secret-xyz", "ae2", "plan",
                "--target", "ae2:logic_processor",
                "--amount", "16",
                "--planner", "neoeco",
                "--cycle-planning",
                "--no-ignore-substitutions",
            ],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "ae2_plan_crafting"
        assert payload["args"]["target"] == "ae2:logic_processor"
        assert payload["args"]["amount"] == 16
        assert payload["args"]["planner"] == "neoeco"
        assert payload["args"]["cycle_planning"] is True
        assert payload["args"]["ignore_substitutions"] is False

        res = runner.invoke(main, ["--token", "secret-xyz", "ae2", "execute", "--plan-id", "plan_1", "--cpu-name", "Main"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "ae2_submit_crafting"
        assert payload["args"]["action"] == "execute_plan"
        assert payload["args"]["plan_id"] == "plan_1"
        assert payload["args"]["cpu_name"] == "Main"

        res = runner.invoke(main, ["--token", "secret-xyz", "ae2", "submit", "--action", "cancel_all"])
        assert res.exit_code == 0, res.output
        assert json.loads(res.output)["args"]["action"] == "cancel_all"

        res = runner.invoke(main, ["--token", "secret-xyz", "ae2", "stall", "--cpu-index", "0", "--no-inspect-machines"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "ae2_analyze_stall"
        assert payload["args"]["cpu_index"] == 0
        assert payload["args"]["inspect_machines"] is False

        res = runner.invoke(main, ["--token", "secret-xyz", "ae2", "patterns", "--target", "ae2:cell_component_64k", "--max-depth", "8"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "ae2_analyze_patterns"
        assert payload["args"]["target"] == "ae2:cell_component_64k"
        assert payload["args"]["max_depth"] == 8

        for subcmd, expected_tool in [
            ("eae-scan", "eae_scan_network"),
            ("ae2lt-overview", "ae2lt_network_overview"),
            ("omni-overview", "omni_network_overview"),
            ("neoeco-overview", "neoeco_network_overview"),
        ]:
            res = runner.invoke(main, ["--token", "secret-xyz", "ae2", subcmd])
            assert res.exit_code == 0, res.output
            assert json.loads(res.output)["tool"] == expected_tool

        # config commands
        res = runner.invoke(main, ["--token", "secret-xyz", "config", "list", "--scope", "common", "--format", "toml"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_config_list"
        assert payload["args"]["scope"] == "common"
        assert payload["args"]["format"] == "toml"

        res = runner.invoke(main, ["--token", "secret-xyz", "config", "form", "useless_mod-common.toml", "--section", "general"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_config_form"
        assert payload["args"]["file"] == "useless_mod-common.toml"
        assert payload["args"]["section"] == "general"

        res = runner.invoke(
            main,
            [
                "--token", "secret-xyz", "config", "set", "useless_mod-common.toml",
                "--path", "general.maxSpeed", "--value", "64", "--dry-run",
            ],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_config_set"
        assert payload["args"]["path"] == "general.maxSpeed"
        assert payload["args"]["value"] == 64
        assert payload["args"]["dry_run"] is True

        # expanded player & ui open commands
        res = runner.invoke(main, ["--token", "secret-xyz", "player", "look", "--delta-yaw", "90", "--delta-pitch", "-15"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_player_look"
        assert payload["args"]["delta_yaw"] == 90.0
        assert payload["args"]["delta_pitch"] == -15.0

        res = runner.invoke(
            main,
            ["--token", "secret-xyz", "player", "click-block", "-x", "1", "-y", "64", "-z", "2", "--button", "left", "--sneak"],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_click_block"
        assert payload["args"]["button"] == "left"
        assert payload["args"]["sneak"] is True

        res = runner.invoke(
            main,
            ["--token", "secret-xyz", "player", "use", "--button", "right", "--sneak", "--target", "block", "-x", "1", "-y", "64", "-z", "2"],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_use_item"
        assert payload["args"]["sneak"] is True
        assert payload["args"]["target_type"] == "block"

        res = runner.invoke(main, ["--token", "secret-xyz", "ui", "open", "--type", "inventory"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "mc_ui_open"
        assert payload["args"]["type"] == "inventory"

        # useless mod & useless stretcher wand/staff commands
        res = runner.invoke(main, ["--token", "secret-xyz", "useless", "wand-inspect", "--slot", "mainhand"])
        assert res.exit_code == 0, res.output
        assert json.loads(res.output)["tool"] == "useless_wand_inspect"

        res = runner.invoke(
            main,
            ["--token", "secret-xyz", "useless", "wand-config", "--mode", "time_acceleration", "--enabled", "--enchant", "fortune"],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "useless_wand_configure"
        assert payload["args"]["mode"] == "time_acceleration"
        assert payload["args"]["enabled"] is True
        assert payload["args"]["enchant_mode"] == "fortune"

        res = runner.invoke(main, ["--token", "secret-xyz", "useless", "wand-action", "use_on_block", "-x", "5", "-y", "64", "-z", "5", "--sneak"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "useless_wand_action"
        assert payload["args"]["action"] == "use_on_block"
        assert payload["args"]["sneak"] is True

        res = runner.invoke(main, ["--token", "secret-xyz", "stretcher", "staff-inspect", "--no-range-fields"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "stretcher_staff_inspect"
        assert payload["args"]["include_range_fields"] is False

        res = runner.invoke(
            main,
            ["--token", "secret-xyz", "stretcher", "staff-config", "--speed", "64", "--mode", "permanent", "apotheosis_eterna=50"],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "stretcher_staff_configure"
        assert payload["args"]["speed"] == 64
        assert payload["args"]["mode"] == "permanent"
        assert payload["args"]["apotheosis_eterna"] == 50

        res = runner.invoke(
            main,
            ["--token", "secret-xyz", "stretcher", "staff-action", "accelerate_block", "-x", "10", "-y", "65", "-z", "-3", "--speed", "32"],
        )
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "stretcher_staff_action"
        assert payload["args"]["action"] == "accelerate_block"
        assert payload["args"]["speed"] == 32

        # generic dynamic call
        res = runner.invoke(main, ["--token", "secret-xyz", "call", "ftbquests_list_quests", "status=available", "limit=20"])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        assert payload["tool"] == "ftbquests_list_quests"
        assert payload["args"] == {"status": "available", "limit": 20}

        # auth failure returns exit code 3
        res = runner.invoke(main, ["--token", "wrong", "status"])
        assert res.exit_code == 3
    finally:
        server.stop()


def test_wait_returns_nonzero_when_no_game_running(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    beacon_dir = tmp_path / "empty"
    beacon_dir.mkdir()
    monkeypatch.setattr(discovery, "BEACON_DIR", beacon_dir)
    runner = CliRunner()
    res = runner.invoke(main, ["--port", "25598", "wait", "--timeout", "0.2"])
    assert res.exit_code == 2
