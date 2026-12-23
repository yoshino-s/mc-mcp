"""Tests for mcmcp Click CLI: auto-discovery, dynamic reconnect, and full MCP tool coverage."""

from __future__ import annotations

import base64
import json
import os
import threading
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from typing import Any

import pytest
from click.testing import CliRunner

from mcmcp_cli import discovery
from mcmcp_cli.cli import main
from mcmcp_cli.client import McMcpClient, McMcpError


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

        # Scope the discovery test to the mock, even when a game is running on 25580.
        found = discovery.discover_instances(scan_range=(server.port, server.port))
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


def test_recipe_commands() -> None:
    server = MockMcpServer().start()
    runner = CliRunner()

    def recipe(*args: str) -> tuple[str, dict[str, Any]]:
        res = runner.invoke(main, ["--url", server.url, "recipe", *args])
        assert res.exit_code == 0, res.output
        payload = json.loads(res.output)
        return payload["tool"], payload["args"]

    try:
        assert recipe("types") == ("mc_list_recipe_types", {})
        assert recipe("types", "--mod", "gtceu", "--query", "macerator") == (
            "mc_list_recipe_types", {"mod_id": "gtceu", "query": "macerator"}
        )
        assert recipe("search") == ("mc_search_recipes", {"limit": 20, "offset": 0, "include_details": False})
        assert recipe(
            "search", "stick", "--input", "#minecraft:planks", "--output", "minecraft:stick",
            "--type", "minecraft:crafting", "--mod", "minecraft", "--limit", "5", "--offset", "10", "--details",
        ) == (
            "mc_search_recipes",
            {
                "query": "stick", "input": "#minecraft:planks", "output": "minecraft:stick",
                "type": "minecraft:crafting", "mod_id": "minecraft", "limit": 5, "offset": 10, "include_details": True,
            },
        )
        assert recipe("get", "minecraft:stick") == ("mc_get_recipe", {"recipe_id": "minecraft:stick"})
        assert recipe("types", "--source", "manager") == ("mc_list_recipe_types", {"source": "manager"})
        assert recipe("types", "--source", "jei", "--query", "fuel") == (
            "mc_list_recipe_types", {"source": "jei", "query": "fuel"}
        )
        assert recipe("search", "--source", "jei", "--input", "minecraft:coal") == (
            "mc_search_recipes",
            {"source": "jei", "input": "minecraft:coal", "limit": 20, "offset": 0, "include_details": False},
        )
        assert recipe("get", "--source", "jei", "pack:example") == (
            "mc_get_recipe", {"source": "jei", "recipe_id": "pack:example"}
        )
    finally:
        server.stop()


@pytest.mark.parametrize(
    "args", [["get"], ["search", "--limit", "101"], ["search", "--offset", "-1"], ["types", "--source", "unknown"]]
)
def test_recipe_argument_validation(args: list[str]) -> None:
    assert CliRunner().invoke(main, ["recipe", *args]).exit_code == 2


def test_kubejs_and_java_commands(tmp_path: Path) -> None:
    server = MockMcpServer(auth_token="test-token").start()
    runner = CliRunner()

    def command(*args: str, stdin: str | None = None) -> tuple[str, dict[str, Any]]:
        res = runner.invoke(main, ["--url", server.url, "--token", "test-token", *args], input=stdin)
        assert res.exit_code == 0, res.output
        return server.calls[-1]

    try:
        assert command("kubejs", "eval", "6 * 7") == ("kubejs_eval", {"script": "6 * 7", "side": "server"})
        script = "const name = '铁锭';\nname\n"
        path = tmp_path / "snippet.js"
        path.write_text(script, encoding="utf-8-sig")
        assert command("kubejs", "eval", "--file", str(path), "--side", "client") == (
            "kubejs_eval", {"script": script, "side": "client"}
        )
        assert command("kubejs", "eval", "--file", "-", stdin=script) == (
            "kubejs_eval", {"script": script, "side": "server"}
        )
        assert command("java", "runtime") == ("mc_java_runtime", {})
        assert command("java", "search") == ("mc_java_search_classes", {"limit": 50, "offset": 0})
        assert command("java", "search", "Grid", "--mod", "ae2", "--limit", "8", "--offset", "2") == (
            "mc_java_search_classes", {"query": "Grid", "mod_id": "ae2", "limit": 8, "offset": 2}
        )
        assert command("java", "class", "java.lang.String") == (
            "mc_java_class_info", {"class_name": "java.lang.String", "inherited": False, "limit": 50, "offset": 0}
        )
        assert command("java", "class", "--target", "screen", "--query", "click", "--inherited") == (
            "mc_java_class_info", {"target": "screen", "query": "click", "inherited": True, "limit": 50, "offset": 0}
        )
        assert command("java", "class", "--target", "item", "--item-id", "minecraft:diamond_sword") == (
            "mc_java_class_info",
            {"target": "item", "item_id": "minecraft:diamond_sword", "inherited": False, "limit": 50, "offset": 0},
        )
        block = {"target": "block_entity", "inherited": False, "limit": 50, "offset": 0}
        assert command("java", "class", "--target", "block_entity") == ("mc_java_class_info", block)
        assert command("java", "class", "--target", "block_entity", "-x", "0", "-y", "64", "-z", "-2") == (
            "mc_java_class_info", {**block, "x": 0, "y": 64, "z": -2}
        )
        assert command("java", "threads", "Server", "--stacks", "--max-frames", "12") == (
            "mc_java_threads", {"query": "Server", "stacks": True, "max_frames": 12, "limit": 50, "offset": 0}
        )
    finally:
        server.stop()


@pytest.mark.parametrize(
    "args",
    [
        ["kubejs", "eval"], ["kubejs", "eval", "  "], ["kubejs", "eval", "1", "--file", "-"],
        ["kubejs", "eval", "--file", "-"], ["kubejs", "eval", "1", "--side", "invalid"],
        ["java", "class"], ["java", "class", "A", "--target", "server"], ["java", "class", "--target", "invalid"],
        ["java", "class", "--target", "item"], ["java", "class", "--target", "item", "--item-id", "  "],
        ["java", "class", "--target", "screen", "--item-id", "minecraft:stone"],
        ["java", "class", "--target", "block_entity", "-x", "0", "-z", "0"],
        ["java", "class", "java.lang.String", "-x", "0", "-y", "0", "-z", "0"],
        ["java", "threads", "--max-frames", "65"], ["java", "search", "--limit", "0"],
    ],
)
def test_debug_argument_validation(args: list[str]) -> None:
    assert CliRunner().invoke(main, args, input="").exit_code == 2


def test_kubejs_file_constraints(tmp_path: Path) -> None:
    path = tmp_path / "snippet.js"
    for invalid in (b"\xff", b"a" * 32769, ("😀" * 16385).encode()):
        path.write_bytes(invalid)
        assert CliRunner().invoke(main, ["kubejs", "eval", "--file", str(path)]).exit_code == 2


def test_kubejs_respects_explicit_port_when_unavailable(monkeypatch: pytest.MonkeyPatch) -> None:
    server = MockMcpServer().start()
    try:
        monkeypatch.setenv("MCMCP_URL", server.url)
        monkeypatch.setattr(discovery, "probe_health", lambda url, **kwargs: {"ok": True} if url == server.url else None)
        runner = CliRunner()
        wrong_port = "25590" if server.port != 25590 else "25591"
        for endpoint in (["--port", wrong_port], ["--url", f"http://127.0.0.1:{wrong_port}"]):
            res = runner.invoke(main, [*endpoint, "kubejs", "eval", "1"])
            assert res.exit_code == 2
        assert not server.calls
        assert runner.invoke(main, ["kubejs", "eval", "1"]).exit_code == 0
        assert server.calls == [("kubejs_eval", {"script": "1", "side": "server"})]
    finally:
        server.stop()


def test_profiler_commands() -> None:
    server = MockMcpServer(auth_token="test-token").start()
    runner = CliRunner()

    def command(*args: str) -> tuple[str, dict[str, Any]]:
        res = runner.invoke(main, ["--url", server.url, "--token", "test-token", *args])
        assert res.exit_code == 0, res.output
        return server.calls[-1]

    try:
        assert command("spark", "health") == ("spark_health", {})
        assert command("spark", "start") == ("spark_profiler", {"action": "start", "mode": "execution", "duration": 30})
        assert command(
            "spark", "start", "--duration", "45", "--thread", "Render thread", "--interval", "2",
            "--grouping", "name", "--force-java", "--ignore-sleeping",
        ) == (
            "spark_profiler",
            {
                "action": "start", "mode": "execution", "duration": 45, "interval": 2, "thread": "Render thread",
                "grouping": "name", "force_java": True, "ignore_sleeping": True,
            },
        )
        assert command(
            "spark", "start", "--mode", "allocation", "--thread", "*", "--interval", "524287", "--alloc-live-only",
        ) == (
            "spark_profiler",
            {
                "action": "start", "mode": "allocation", "duration": 30, "interval": 524287, "thread": "*",
                "alloc_live_only": True,
            },
        )
        assert command("spark", "start", "--mode", "ticks", "--only-ticks-over", "70") == (
            "spark_profiler", {"action": "start", "mode": "ticks", "duration": 30, "only_ticks_over": 70},
        )
        for action in ("status", "stop", "cancel"):
            assert command("spark", action) == ("spark_profiler", {"action": action})
        assert command("spark", "reports", "--limit", "2") == ("spark_reports", {"limit": 2})
        assert command("spark", "analyze") == ("spark_analyze", {"limit": 10})
        for report in ("active", "ticks"):
            assert command("spark", "analyze", report) == ("spark_analyze", {"report": report, "limit": 10})
        assert command(
            "spark", "analyze", "test.sparkprofile", "--thread", "Server", "--query", "tick", "--limit", "25",
        ) == (
            "spark_analyze", {"report": "test.sparkprofile", "thread": "Server", "query": "tick", "limit": 25},
        )
        assert command("spark", "heap", "--query", "java", "--limit", "3") == (
            "spark_heap_summary", {"query": "java", "limit": 3},
        )
        assert command("observable", "start") == ("observable_profile", {"action": "start", "duration": 30})
        assert command("carpet", "start", "--mode", "entities", "--duration", "10") == (
            "carpet_profile", {"action": "start", "mode": "entities", "duration": 10},
        )
        for mod in ("observable", "carpet"):
            for action in ("status", "cancel"):
                assert command(mod, action) == (f"{mod}_profile", {"action": action})
            for action in ("analyze", "stop"):
                assert command(mod, action, "--query", "hopper", "--limit", "5") == (
                    f"{mod}_profile", {"action": action, "query": "hopper", "limit": 5},
                )
    finally:
        server.stop()


@pytest.mark.parametrize(
    "args",
    [
        ["spark", "start", "--duration", "601"], ["spark", "start", "--thread", "  "],
        ["spark", "start", "--interval", "1001"], ["spark", "start", "--only-ticks-over", "0"],
        ["spark", "start", "--mode", "allocation", "--interval", "1023"],
        ["spark", "start", "--mode", "allocation", "--only-ticks-over", "40"],
        ["spark", "start", "--mode", "allocation", "--force-java"],
        ["spark", "start", "--mode", "ticks", "--thread", "*"], ["spark", "start", "--alloc-live-only"],
        ["spark", "analyze", "../sample.sparkprofile"], ["spark", "analyze", r"..\sample.sparkprofile"],
        ["spark", "analyze", " "], ["spark", "reports", "--limit", "0"], ["spark", "heap", "--limit", "51"],
        ["observable", "start", "--duration", "301"], ["observable", "stop", "--limit", "0"],
        ["carpet", "start", "--mode", "unknown"], ["carpet", "analyze", "--limit", "51"],
    ],
)
def test_profiler_argument_validation(args: list[str], monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(McMcpClient, "ensure_instance", lambda self: pytest.fail("unexpected network request"))
    assert CliRunner().invoke(main, args).exit_code == 2


@pytest.mark.parametrize(
    "tool,arguments,expected_attempts",
    [
        ("kubejs_eval", {"script": "1"}, 1),
        ("spark_heap_summary", {}, 1),
        ("spark_profiler", {"action": "status"}, 2),
        ("observable_profile", {"action": "analyze"}, 2),
        *[
            (tool, {"action": action}, 1)
            for tool in ("spark_profiler", "observable_profile", "carpet_profile")
            for action in ("start", "stop", "cancel")
        ],
    ],
)
def test_retry_after_network_failure(
    monkeypatch: pytest.MonkeyPatch, tool: str, arguments: dict[str, Any], expected_attempts: int,
) -> None:
    client = McMcpClient()
    inst = discovery.DiscoveredInstance(url="http://127.0.0.1:25580", host="127.0.0.1", port=25580, source="test")
    monkeypatch.setattr(client, "ensure_instance", lambda: inst)
    attempts = 0

    def fail(*args: Any, **kwargs: Any) -> None:
        nonlocal attempts
        attempts += 1
        raise TimeoutError()

    monkeypatch.setattr(urllib.request, "urlopen", fail)
    with pytest.raises(McMcpError):
        client.call_tool(tool, arguments)
    assert attempts == expected_attempts


def test_wait_returns_nonzero_when_no_game_running(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    beacon_dir = tmp_path / "empty"
    beacon_dir.mkdir()
    monkeypatch.setattr(discovery, "BEACON_DIR", beacon_dir)
    runner = CliRunner()
    res = runner.invoke(main, ["--port", "25598", "wait", "--timeout", "0.2"])
    assert res.exit_code == 2
