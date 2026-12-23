"""Click CLI for MC MCP Bridge — auto-discovering, stateless, 1:1 aligned with all MCP tools."""

from __future__ import annotations

import json
import tempfile
from dataclasses import dataclass
from pathlib import Path
from typing import Any, TextIO

import click

from . import __version__
from .client import McMcpClient, McMcpError
from .discovery import DEFAULT_SCAN_END, DEFAULT_SCAN_START, discover_instances, resolve_instance
from .formatting import emit_error, emit_json, handle_exit, parse_kv_args


@dataclass
class CliContext:
    url: str | None
    host: str | None
    port: int | None
    token: str | None
    timeout: float
    wait: float
    compact: bool
    json_errors: bool

    def client(self) -> McMcpClient:
        return McMcpClient(
            url=self.url,
            host=self.host,
            port=self.port,
            token=self.token,
            timeout=self.timeout,
            wait_seconds=self.wait,
        )


def _run_tool(ctx: CliContext, tool_name: str, args: dict[str, Any] | None = None, save_image: str | None = None) -> None:
    try:
        out = ctx.client().call_tool(tool_name, args or {})
        payload = out.data
        if save_image and out.images:
            saved = ctx.client().save_images(out.images, save_image)
            if isinstance(payload, dict):
                payload = dict(payload)
                payload["saved_image_path"] = saved
            else:
                payload = {"result": payload, "saved_image_path": saved}
        elif out.images and isinstance(payload, dict) and "saved_path" not in payload:
            payload = dict(payload)
            payload["image_bytes"] = len(out.images[0][1])
            payload["image_mime"] = out.images[0][0]
        emit_json(payload, compact=ctx.compact)
    except McMcpError as e:
        emit_error(e.code, str(e), as_json=ctx.json_errors, details=e.details)
        handle_exit(e.exit_code)


@click.group(context_settings={"help_option_names": ["-h", "--help"]})
@click.version_option(__version__, prog_name="mcmcp")
@click.option("--url", envvar="MCMCP_URL", default=None, help="Explicit MC MCP Bridge URL (e.g. http://127.0.0.1:25580).")
@click.option("--host", envvar="MCMCP_HOST", default=None, help="Target host (default 127.0.0.1).")
@click.option("--port", envvar="MCMCP_PORT", type=int, default=None, help="Target port (auto-discovered if omitted).")
@click.option("--token", envvar="MCMCP_TOKEN", default=None, help="Bearer auth token if configured in mcmcp.json.")
@click.option("--timeout", type=float, default=15.0, show_default=True, help="HTTP request timeout in seconds.")
@click.option("--wait", type=float, default=0.0, show_default=True, help="Wait up to N seconds for Minecraft to start if not running yet.")
@click.option("--compact", is_flag=True, help="Emit compact single-line JSON.")
@click.option("--json-errors", is_flag=True, help="Emit errors as structured JSON on stderr.")
@click.pass_context
def main(
    ctx: click.Context,
    url: str | None,
    host: str | None,
    port: int | None,
    token: str | None,
    timeout: float,
    wait: float,
    compact: bool,
    json_errors: bool,
) -> None:
    """Auto-discovering CLI for MC MCP Bridge (Minecraft 1.18.2–1.21.x, Fabric/Forge/NeoForge/Quilt)."""
    # An explicit --port must override a URL inherited from the shell.
    if (
        ctx.get_parameter_source("port") == click.core.ParameterSource.COMMANDLINE
        and ctx.get_parameter_source("url") == click.core.ParameterSource.ENVIRONMENT
    ):
        url = None
    ctx.obj = CliContext(
        url=url,
        host=host,
        port=port,
        token=token,
        timeout=timeout,
        wait=wait,
        compact=compact,
        json_errors=json_errors,
    )


# =====================================================================
# Lifecycle, Discovery & Generic MCP Commands
# =====================================================================


@main.command("discover")
@click.option("--port-start", type=int, default=DEFAULT_SCAN_START, show_default=True, help="Port scan range start.")
@click.option("--port-end", type=int, default=DEFAULT_SCAN_END, show_default=True, help="Port scan range end.")
@click.pass_obj
def cmd_discover(cfg: CliContext, port_start: int, port_end: int) -> None:
    """Auto-discover all running Minecraft MC MCP Bridge instances."""
    found = discover_instances(
        explicit_url=cfg.url,
        explicit_host=cfg.host,
        explicit_port=cfg.port,
        explicit_token=cfg.token,
        scan_range=(port_start, port_end),
    )
    emit_json({"count": len(found), "instances": [i.to_dict() for i in found]}, compact=cfg.compact)


@main.command("wait")
@click.option("--timeout", "wait_timeout", type=float, default=120.0, show_default=True, help="Max seconds to wait.")
@click.option("--in-world", is_flag=True, help="Also wait until the client/server is loaded into a world.")
@click.pass_obj
def cmd_wait(cfg: CliContext, wait_timeout: float, in_world: bool) -> None:
    """Wait until a Minecraft MC MCP Bridge instance comes online (and optionally enters a world)."""
    inst = resolve_instance(
        explicit_url=cfg.url,
        explicit_host=cfg.host,
        explicit_port=cfg.port,
        explicit_token=cfg.token,
        wait_seconds=wait_timeout,
        require_in_world=in_world,
    )
    if inst is None:
        msg = (
            f"Timed out after {wait_timeout}s waiting for MC MCP Bridge"
            + (" to enter a world." if in_world else " to come online.")
        )
        emit_error("TIMEOUT", msg, as_json=cfg.json_errors)
        handle_exit(2)
    emit_json({"ready": True, "instance": inst.to_dict()}, compact=cfg.compact)


@main.command("status")
@click.pass_obj
def cmd_status(cfg: CliContext) -> None:
    """Get active instance capabilities, loader/MC version, in-world state, and active mod integrations."""
    try:
        client = cfg.client()
        inst = client.ensure_instance()
        out = client.call_tool("mc_get_capabilities", {})
        res = dict(out.data) if isinstance(out.data, dict) else {"capabilities": out.data}
        res["endpoint"] = inst.url
        res["discovery_source"] = inst.source
        emit_json(res, compact=cfg.compact)
    except McMcpError as e:
        emit_error(e.code, str(e), as_json=cfg.json_errors, details=e.details)
        handle_exit(e.exit_code)


@main.command("mods")
@click.option("--filter", "mod_filter", default=None, help="Case-insensitive filter on mod id or display name.")
@click.pass_obj
def cmd_mods(cfg: CliContext, mod_filter: str | None) -> None:
    """List mods currently loaded in Minecraft."""
    _run_tool(cfg, "mc_list_mods", {"filter": mod_filter})


@main.command("tools")
@click.option("--filter", "name_filter", default=None, help="Filter tools by substring in name/description.")
@click.option("--names-only", is_flag=True, help="Output only tool names.")
@click.pass_obj
def cmd_tools(cfg: CliContext, name_filter: str | None, names_only: bool) -> None:
    """List all currently registered MCP tools on the live instance."""
    try:
        data = cfg.client().list_tools()
        tools = data.get("tools", [])
        if name_filter:
            needle = name_filter.lower()
            tools = [
                t for t in tools
                if needle in str(t.get("name", "")).lower() or needle in str(t.get("description", "")).lower()
            ]
        if names_only:
            emit_json([t.get("name") for t in tools], compact=cfg.compact)
        else:
            emit_json({"count": len(tools), "tools": tools, "integrations": data.get("integrations", [])}, compact=cfg.compact)
    except McMcpError as e:
        emit_error(e.code, str(e), as_json=cfg.json_errors, details=e.details)
        handle_exit(e.exit_code)


@main.command("call")
@click.argument("tool_name")
@click.argument("kv_pairs", nargs=-1)
@click.option("--args", "raw_args", default=None, help="JSON object string of tool arguments.")
@click.option("--save-image", default=None, help="If the tool returns an image block, save it to this PNG path.")
@click.pass_obj
def cmd_call(cfg: CliContext, tool_name: str, kv_pairs: tuple[str, ...], raw_args: str | None, save_image: str | None) -> None:
    """Dynamically invoke any MCP tool by name with JSON --args and/or key=value arguments."""
    parsed = parse_kv_args(kv_pairs, raw_args)
    _run_tool(cfg, tool_name, parsed, save_image=save_image)


# =====================================================================
# Screenshot
# =====================================================================


@main.command("screenshot")
@click.option("-o", "--out", "out_path", default=None, help="Output PNG file path (defaults to temp file).")
@click.option("--max-width", type=int, default=None, help="Max width in pixels (0 = original).")
@click.option("--max-height", type=int, default=None, help="Max height in pixels (0 = original).")
@click.option("--crop-to-gui", is_flag=True, help="Crop tightly to currently open container GUI bounds.")
@click.pass_obj
def cmd_screenshot(cfg: CliContext, out_path: str | None, max_width: int | None, max_height: int | None, crop_to_gui: bool) -> None:
    """Capture a live PNG screenshot of Minecraft and save it to disk."""
    target = out_path or str(Path(tempfile.gettempdir()) / "mcmcp-screenshot.png")
    args: dict[str, Any] = {
        "max_width": max_width,
        "max_height": max_height,
        "crop_to_gui": crop_to_gui,
        "include_image": True,
    }
    _run_tool(cfg, "mc_take_screenshot", args, save_image=target)


# =====================================================================
# World & Blocks & Tech Machines
# =====================================================================


@main.group("world")
def grp_world() -> None:
    """World & dimension queries."""


@grp_world.command("info")
@click.pass_obj
def cmd_world_info(cfg: CliContext) -> None:
    """Get dimension, time/day, weather, difficulty, biome, spawn, and players."""
    _run_tool(cfg, "mc_get_world_info")


@grp_world.command("dimensions")
@click.option("--filter", "dim_filter", default=None, help="Case-insensitive substring matching dimension ID.")
@click.pass_obj
def cmd_world_dimensions(cfg: CliContext, dim_filter: str | None) -> None:
    """List all available/loaded dimensions (vanilla + modded) with coordinate scale, height, weather & players."""
    _run_tool(cfg, "mc_list_dimensions", {"filter": dim_filter})


@grp_world.command("locate-biome")
@click.argument("biome", required=False, default=None)
@click.option("--dimension", "-d", default=None, help="Target dimension ID (e.g. minecraft:the_nether).")
@click.option("-x", type=int, default=None, help="Origin X coordinate.")
@click.option("-y", type=int, default=None, help="Origin Y coordinate.")
@click.option("-z", type=int, default=None, help="Origin Z coordinate.")
@click.option("--radius", type=int, default=6400, show_default=True, help="Search radius in blocks (max 16000).")
@click.option("--h-step", "horizontal_step", type=int, default=32, show_default=True, help="Horizontal sampling step.")
@click.option("--v-step", "vertical_step", type=int, default=64, show_default=True, help="Vertical sampling step.")
@click.option("--list", "list_only", is_flag=True, help="List matching registered biome IDs without searching terrain.")
@click.pass_obj
def cmd_world_locate_biome(
    cfg: CliContext,
    biome: str | None,
    dimension: str | None,
    x: int | None,
    y: int | None,
    z: int | None,
    radius: int,
    horizontal_step: int,
    vertical_step: int,
    list_only: bool,
) -> None:
    """Locate the nearest biome by ID, #tag, or substring (or list registered biomes with --list)."""
    _run_tool(
        cfg,
        "mc_locate_biome",
        {
            "biome": biome,
            "dimension": dimension,
            "x": x,
            "y": y,
            "z": z,
            "radius": radius,
            "horizontal_step": horizontal_step,
            "vertical_step": vertical_step,
            "list_only": list_only,
        },
    )


@grp_world.command("locate-structure")
@click.argument("structure", required=False, default=None)
@click.option("--dimension", "-d", default=None, help="Target dimension ID (e.g. minecraft:the_nether).")
@click.option("-x", type=int, default=None, help="Origin X coordinate.")
@click.option("-y", type=int, default=None, help="Origin Y coordinate.")
@click.option("-z", type=int, default=None, help="Origin Z coordinate.")
@click.option("--radius-chunks", type=int, default=100, show_default=True, help="Search radius in chunks (max 250).")
@click.option("--skip-explored", is_flag=True, help="Skip structures in already-generated chunks.")
@click.option("--list", "list_only", is_flag=True, help="List matching registered structure IDs without searching terrain.")
@click.pass_obj
def cmd_world_locate_structure(
    cfg: CliContext,
    structure: str | None,
    dimension: str | None,
    x: int | None,
    y: int | None,
    z: int | None,
    radius_chunks: int,
    skip_explored: bool,
    list_only: bool,
) -> None:
    """Locate the nearest structure by ID, #tag, or substring (or list registered structures with --list)."""
    _run_tool(
        cfg,
        "mc_locate_structure",
        {
            "structure": structure,
            "dimension": dimension,
            "x": x,
            "y": y,
            "z": z,
            "radius_chunks": radius_chunks,
            "skip_explored": skip_explored,
            "list_only": list_only,
        },
    )


@main.group("block")
def grp_block() -> None:
    """Block inspection & area scanning."""


@grp_block.command("info")
@click.option("-x", type=int, default=None, help="Block X coordinate.")
@click.option("-y", type=int, default=None, help="Block Y coordinate.")
@click.option("-z", type=int, default=None, help="Block Z coordinate.")
@click.option("--no-nbt", is_flag=True, help="Omit BlockEntity NBT.")
@click.pass_obj
def cmd_block_info(cfg: CliContext, x: int | None, y: int | None, z: int | None, no_nbt: bool) -> None:
    """Inspect a block (at coords or crosshair): state, properties, tags, NBT, inventory & capabilities."""
    _run_tool(
        cfg,
        "mc_get_block_info",
        {"x": x, "y": y, "z": z, "use_targeted": x is None or y is None or z is None, "include_nbt": not no_nbt},
    )


@grp_block.command("scan")
@click.option("-x", "--center-x", type=int, default=None, help="Center X (defaults to player X).")
@click.option("-y", "--center-y", type=int, default=None, help="Center Y (defaults to player Y).")
@click.option("-z", "--center-z", type=int, default=None, help="Center Z (defaults to player Z).")
@click.option("-r", "--radius", type=int, default=8, show_default=True, help="Search radius in blocks.")
@click.option("--filter", "block_filter", default=None, help="Substring matching block ID or #tag.")
@click.option("--limit", type=int, default=100, show_default=True, help="Max results.")
@click.pass_obj
def cmd_block_scan(
    cfg: CliContext,
    center_x: int | None,
    center_y: int | None,
    center_z: int | None,
    radius: int,
    block_filter: str | None,
    limit: int,
) -> None:
    """Scan blocks in a cubic radius around the player or coordinates."""
    _run_tool(
        cfg,
        "mc_scan_blocks",
        {
            "center_x": center_x,
            "center_y": center_y,
            "center_z": center_z,
            "radius": radius,
            "filter": block_filter,
            "max_results": limit,
        },
    )


@main.group("machine")
def grp_machine() -> None:
    """Universal & mod-specific tech machine telemetry (Mekanism, Thermal, Powah, GTCEu, AE2, etc.)."""


@grp_machine.command("inspect")
@click.option("-x", type=int, default=None, help="Block X.")
@click.option("-y", type=int, default=None, help="Block Y.")
@click.option("-z", type=int, default=None, help="Block Z.")
@click.option("--side", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default=None, help="Face for sided capability queries.")
@click.option("--no-open-ui", is_flag=True, help="Skip inspecting open UI's backing machine when coords omitted.")
@click.pass_obj
def cmd_machine_inspect(cfg: CliContext, x: int | None, y: int | None, z: int | None, side: str | None, no_open_ui: bool) -> None:
    """Universal tech machine inspector: Energy (FE/RF/EU/J), Fluid tanks, Chemical/Gas tanks, Item slots, telemetry."""
    _run_tool(cfg, "mc_inspect_machine", {"x": x, "y": y, "z": z, "side": side, "from_open_ui": not no_open_ui})


@grp_machine.command("mek")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_mek(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Mekanism] Inspect Mekanism machine, generator, factory, or multiblock."""
    _run_tool(cfg, "mek_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("thermal")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_thermal(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Thermal / CoFH] Inspect Thermal machine, dynamo, cell, augments, and side IO."""
    _run_tool(cfg, "thermal_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("powah")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_powah(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Powah!] Inspect Powah reactor, generator, energy/ender cell, or energizing orb."""
    _run_tool(cfg, "powah_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("gtceu")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_gtceu(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[GTCEu Modern] Inspect GregTech machine EU energy, fluid tanks, recipe logic, and multiblock state."""
    _run_tool(cfg, "gtceu_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("enderio")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_enderio(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Ender IO] Inspect Ender IO machine (FE, capacitor, side IO, redstone, fluid, task) or Conduit Bundle."""
    _run_tool(cfg, "enderio_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("pipez")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_pipez(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Pipez] Inspect Pipez pipe types, extracting/disconnected sides, upgrades, transfer rates, filters & endpoints."""
    _run_tool(cfg, "pipez_get_pipe_info", {"x": x, "y": y, "z": z})


@grp_machine.command("pipez-network")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--limit", type=int, default=64, show_default=True, help="Max pipe blocks to scan (max 256).")
@click.pass_obj
def cmd_machine_pipez_network(cfg: CliContext, x: int | None, y: int | None, z: int | None, limit: int) -> None:
    """[Pipez] Scan a contiguous Pipez pipe network: pipe count, all extracting faces, and connected endpoints."""
    _run_tool(cfg, "pipez_scan_network", {"x": x, "y": y, "z": z, "limit": limit})


@grp_machine.command("extcraft")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_extcraft(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Extended Crafting] Inspect 3x3-9x9 Tables, Auto Tables, Combination Core + Pedestals, Quantum Compressor, Ender/Flux Crafter."""
    _run_tool(cfg, "extcraft_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("create")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_create(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Create / 机械动力] Inspect kinetic RPM/SU/overstress, fluid tank & steam boiler, blaze burner, depot/basin."""
    _run_tool(cfg, "create_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("oritech")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_oritech(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Oritech / 奥瑞科技] Inspect Oritech machine, generator, addons, speed/efficiency, multiblock, or accelerator."""
    _run_tool(cfg, "oritech_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("botania")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_botania(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Botania / 植物魔法] Inspect Mana Pool, Spreader, Sparks, Flowers, Runic Altar, Plate, or Apothecary."""
    _run_tool(cfg, "botania_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("mm")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_mm(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Modular Machinery / 模块化机械 & Custom Machinery] Inspect controller blueprint, formed state, recipe, hatches."""
    _run_tool(cfg, "mm_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("de")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_de(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Draconic Evolution / 龙研] Inspect Energy Core, Draconic Reactor (temp/shield/fuel/fail-safe), Fusion Core, Pylon."""
    _run_tool(cfg, "de_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("mi")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_mi(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Modern Industrialization] Inspect MI singleblock/multiblock, EU/tier, recipe progress & overclock, upgrades, nuclear stats."""
    _run_tool(cfg, "mi_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("mi-scan")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("-r", "--radius", type=int, default=16, show_default=True)
@click.option("--limit", "max_results", type=int, default=50, show_default=True)
@click.pass_obj
def cmd_machine_mi_scan(
    cfg: CliContext,
    x: int | None,
    y: int | None,
    z: int | None,
    radius: int,
    max_results: int,
) -> None:
    """[Modern Industrialization] Scan nearby MI machines/multiblocks with active state, EU fill %, shape validity & progress."""
    _run_tool(cfg, "mi_scan_machines", {"x": x, "y": y, "z": z, "radius": radius, "max_results": max_results})


@grp_machine.command("ie")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_ie(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Immersive Engineering / 沉浸工艺] Inspect IE multiblock (master/dummy), Capacitor, Wire Connector/Relay, or Core Sample."""
    _run_tool(cfg, "ie_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("ie-wires")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_ie_wires(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Immersive Engineering / 沉浸工艺] Inspect IE GlobalWireNetwork for a connector or summarize dimension wire networks."""
    _run_tool(cfg, "ie_get_wire_network", {"x": x, "y": y, "z": z})


@grp_machine.command("fs")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_fs(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Functional Storage] Inspect Drawer (1x1/1x2/2x2, Compacting, Fluid, Ender, Armory), Storage Controller, or Extension."""
    _run_tool(cfg, "fs_inspect_drawer", {"x": x, "y": y, "z": z})


@grp_machine.command("fs-controller")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--query", default=None, help="Case-insensitive filter on item/fluid name or ID.")
@click.option("--limit", type=int, default=100, show_default=True)
@click.pass_obj
def cmd_machine_fs_controller(
    cfg: CliContext,
    x: int | None,
    y: int | None,
    z: int | None,
    query: str | None,
    limit: int,
) -> None:
    """[Functional Storage] Search & aggregate items/fluids across a Functional Storage Controller network."""
    _run_tool(cfg, "fs_controller_inventory", {"x": x, "y": y, "z": z, "query": query, "limit": limit})


@grp_machine.command("astral")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_astral(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Astral Sorcery / 星辉魔法] Inspect Altar, Lightwell, Attunement Altar, Infuser, Chalice, Crystal, Lens, Prism, Gateway."""
    _run_tool(cfg, "astral_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("astral-progress")
@click.pass_obj
def cmd_machine_astral_progress(cfg: CliContext) -> None:
    """[Astral Sorcery / 星辉魔法] Inspect player research progress, attuned/known constellations, perks & tome knowledge."""
    _run_tool(cfg, "astral_get_player_progress", {})


@grp_machine.command("if")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_if(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Industrial Foregoing / 工业先锋] Inspect FE, Titanium fluid tanks, work bars, addons, redstone, working area & lasers."""
    _run_tool(cfg, "if_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("if-mycelial")
@click.option("--owner-uuid", default=None, help="Optional owner UUID (defaults to current player).")
@click.pass_obj
def cmd_machine_if_mycelial(cfg: CliContext, owner_uuid: str | None) -> None:
    """[Industrial Foregoing / 工业先锋] Inspect Mycelial Generator network status for Mycelial Reactor."""
    _run_tool(cfg, "if_get_mycelial_network", {"owner_uuid": owner_uuid})


@grp_machine.command("useless")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_useless(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Useless Mod / 无用之物] Inspect Advanced Alloy Furnace, Ore Generator, Thermostat, or Creator Doll."""
    _run_tool(cfg, "useless_inspect_machine", {"x": x, "y": y, "z": z})


@grp_machine.command("stretcher")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_stretcher(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Useless Stretcher / 无用担架] Inspect Omniversal Myriad or TwoI Doll Display."""
    _run_tool(cfg, "stretcher_inspect_machine", {"x": x, "y": y, "z": z})


@grp_machine.command("ars")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_ars(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Ars Nouveau / 新生魔艺] Inspect Source Jar, Sourcelink, Relay/Splitter, Enchanting Apparatus, Imbuement, Ritual, Turret."""
    _run_tool(cfg, "ars_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("ars-magic")
@click.option("--known-glyphs", is_flag=True, help="Include full list of unlocked glyph IDs.")
@click.pass_obj
def cmd_machine_ars_magic(cfg: CliContext, known_glyphs: bool) -> None:
    """[Ars Nouveau / 新生魔艺] Inspect player mana, regen, book tier, Spellbook spell slots/glyphs & unlocked glyphs."""
    _run_tool(cfg, "ars_get_player_magic", {"include_known_glyphs": known_glyphs})


@grp_machine.command("irons")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_irons(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Iron's Spells 'n Spellbooks / 铁魔法] Inspect Alchemist Cauldron, Scroll Forge, Inscription Table, Arcane Anvil, Pedestal."""
    _run_tool(cfg, "irons_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("irons-magic")
@click.option("--no-scrolls", is_flag=True, help="Exclude spell scrolls/staves carried in player inventory.")
@click.pass_obj
def cmd_machine_irons_magic(cfg: CliContext, no_scrolls: bool) -> None:
    """[Iron's Spells 'n Spellbooks / 铁魔法] Inspect player mana, spell attributes, cooldowns, recasts, equipped Spellbook & scrolls."""
    _run_tool(cfg, "irons_get_player_magic", {"include_inventory_scrolls": not no_scrolls})


@grp_machine.command("sophstorage")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--search", default=None, help="Case-insensitive substring matching stored item ID or name.")
@click.option("--limit", type=int, default=100, show_default=True, help="Max item entries to return.")
@click.pass_obj
def cmd_machine_sophstorage(
    cfg: CliContext,
    x: int | None,
    y: int | None,
    z: int | None,
    search: str | None,
    limit: int,
) -> None:
    """[Sophisticated Storage / 精妙存储] Inspect Chests, Barrels, Shulker Boxes, Controllers: upgrades, stack multiplier, fluids, FE & items."""
    _run_tool(cfg, "sophstorage_inspect", {"x": x, "y": y, "z": z, "search": search, "limit": limit})


@grp_machine.command("sbp")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--search", default=None, help="Case-insensitive substring matching item ID or name inside backpacks.")
@click.option("--limit", type=int, default=100, show_default=True, help="Max item entries per backpack.")
@click.option("--placed-only", is_flag=True, help="Only inspect a placed backpack block at crosshair/coords (skip carried backpacks).")
@click.pass_obj
def cmd_machine_sbp(
    cfg: CliContext,
    x: int | None,
    y: int | None,
    z: int | None,
    search: str | None,
    limit: int,
    placed_only: bool,
) -> None:
    """[Sophisticated Backpacks / 精妙背包] Inspect equipped/carried (Curios/Trinkets/armor/inventory) or placed backpacks, upgrades & contents."""
    _run_tool(
        cfg,
        "sbp_inspect_backpacks",
        {"x": x, "y": y, "z": z, "search": search, "limit": limit, "include_carried": not placed_only},
    )


@grp_machine.command("pnc")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_pnc(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[PneumaticCraft] Inspect pressure (bar), danger/critical limits, air/volume, heat (°C), upgrades & redstone."""
    _run_tool(cfg, "pnc_get_block_info", {"x": x, "y": y, "z": z})


@grp_machine.command("reactor")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_reactor(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Extreme Reactors / Bigger Reactors] Inspect Reactor & Turbine multiblocks (fuel, waste, temp, FE/steam, RPM)."""
    _run_tool(cfg, "reactor_get_info", {"x": x, "y": y, "z": z})


@grp_machine.command("flux")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_flux(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Flux Networks] Inspect Flux Plug/Point/Controller/Storage & network-wide energy and transfer stats."""
    _run_tool(cfg, "flux_get_info", {"x": x, "y": y, "z": z})


@grp_machine.command("bees")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_bees(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Productive Bees] Inspect Advanced Beehive occupants, upgrades, simulator state & Centrifuge progress."""
    _run_tool(cfg, "bees_get_hive_info", {"x": x, "y": y, "z": z})


@grp_machine.command("jdt")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_jdt(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Just Dire Things / Just Dyna Things / JDTE] Inspect JDT machine, goo block, solar, anvil, paradox, or transmitter."""
    _run_tool(cfg, "jdt_inspect", {"x": x, "y": y, "z": z})


@grp_machine.command("eae")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_eae(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[ExtendedAE / ExtendedAE Plus (EAE/EAEP)] Inspect ExPatternProvider, Assembler Matrix, Wireless Hub/Transceiver, Entity Ticker."""
    _run_tool(cfg, "eae_inspect_machine", {"x": x, "y": y, "z": z})


@grp_machine.command("ae2cs")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_ae2cs(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[AE2 Crystal Science / 水晶科技] Inspect Resonating Factory, Crystal Machine, Generator, or AE2CS Pattern Provider."""
    _run_tool(cfg, "ae2cs_inspect", {"x": x, "y": y, "z": z})


@grp_machine.command("ae2lt")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_ae2lt(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[AE2 Lightning Tech / 闪电科技] Inspect Overloaded Pattern Provider, Tianshu Supercomputer, Matrix Controller, or Lightning Machine."""
    _run_tool(cfg, "ae2lt_inspect", {"x": x, "y": y, "z": z})


@grp_machine.command("omni")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_omni(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[OmniSequence / 万象构序] Inspect OmniComputationCore (virtual CPUs, calculation throughput, quantum link) or Folding Assembler."""
    _run_tool(cfg, "omni_inspect", {"x": x, "y": y, "z": z})


@grp_machine.command("neoeco")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_neoeco(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[NeoECO / 'neo eco'] Inspect ECO Computation/Storage/Crafting multiblock, Working Station (heat/coolant/overclock), or Pattern Bus."""
    _run_tool(cfg, "neoeco_inspect", {"x": x, "y": y, "z": z})


# =====================================================================
# Inventory & Items
# =====================================================================


@main.group("item")
def grp_item() -> None:
    """Player inventory & item registry inspection."""


@grp_item.command("inventory")
@click.option("--tooltips", is_flag=True, help="Include rendered item tooltip lines.")
@click.option("--no-container", is_flag=True, help="Exclude open container slots.")
@click.pass_obj
def cmd_item_inventory(cfg: CliContext, tooltips: bool, no_container: bool) -> None:
    """Get player inventory (hotbar, main, armor, hands) and open container slots."""
    _run_tool(cfg, "mc_get_inventory", {"include_tooltips": tooltips, "include_container": not no_container})


@grp_item.command("info")
@click.option("--slot", default=None, help="Slot name (mainhand/offhand/head/chest/legs/feet) or index 0..35.")
@click.option("--id", "item_id", default=None, help="Registry item ID (e.g. minecraft:diamond_pickaxe).")
@click.option("--no-tooltips", is_flag=True, help="Exclude tooltips.")
@click.option("--no-nbt", is_flag=True, help="Exclude NBT / DataComponents.")
@click.pass_obj
def cmd_item_info(cfg: CliContext, slot: str | None, item_id: str | None, no_tooltips: bool, no_nbt: bool) -> None:
    """Inspect detailed item metadata, tags, tooltips, durability, and NBT/DataComponents."""
    _run_tool(
        cfg,
        "mc_get_item_info",
        {"slot": slot, "item_id": item_id, "include_tooltips": not no_tooltips, "include_nbt": not no_nbt},
    )


@grp_item.command("search")
@click.argument("query", required=False, default=None)
@click.option("--mod", "mod_id", default=None, help="Filter by mod ID / namespace.")
@click.option("--tag", default=None, help="Filter by item tag (e.g. c:ingots).")
@click.option("--limit", type=int, default=50, show_default=True)
@click.option("--offset", type=int, default=0, show_default=True)
@click.pass_obj
def cmd_item_search(cfg: CliContext, query: str | None, mod_id: str | None, tag: str | None, limit: int, offset: int) -> None:
    """Search registered items (vanilla + modded)."""
    _run_tool(cfg, "mc_search_items", {"query": query, "mod_id": mod_id, "tag": tag, "limit": limit, "offset": offset})


# =====================================================================
# Recipes
# =====================================================================


@main.group("recipe")
def grp_recipe() -> None:
    """Browse loaded vanilla, data pack and mod recipes."""


_recipe_source = click.option(
    "--source", type=click.Choice(["manager", "jei"]),
    help="Use Minecraft's recipe manager (default) or the active JEI 19 client.",
)


@grp_recipe.command("types")
@_recipe_source
@click.option("--mod", "mod_id", help="Filter by recipe ID namespace.")
@click.option("--query", help="Filter recipe types by keyword.")
@click.pass_obj
def cmd_recipe_types(cfg: CliContext, source: str | None, mod_id: str | None, query: str | None) -> None:
    """List recipe types and counts for the current world."""
    _run_tool(cfg, "mc_list_recipe_types", {"source": source, "mod_id": mod_id, "query": query})


@grp_recipe.command("search")
@click.argument("query", required=False)
@_recipe_source
@click.option("--input", "input_filter", help="Input ID, keyword or quoted tag (e.g. '#minecraft:planks').")
@click.option("--output", "output_filter", help="Output ID or keyword.")
@click.option("--type", "recipe_type", help="Exact recipe type ID from 'recipe types'.")
@click.option("--mod", "mod_id", help="Filter by recipe ID namespace.")
@click.option("--limit", type=click.IntRange(1, 100), default=20, show_default=True)
@click.option("--offset", type=click.IntRange(min=0), default=0, show_default=True)
@click.option("--details", is_flag=True, help="Include full details for each recipe on this page.")
@click.pass_obj
def cmd_recipe_search(
    cfg: CliContext,
    query: str | None,
    source: str | None,
    input_filter: str | None,
    output_filter: str | None,
    recipe_type: str | None,
    mod_id: str | None,
    limit: int,
    offset: int,
    details: bool,
) -> None:
    """Search recipes by keyword or browse all recipes with no filters."""
    _run_tool(
        cfg,
        "mc_search_recipes",
        {
            "source": source,
            "query": query,
            "input": input_filter,
            "output": output_filter,
            "type": recipe_type,
            "mod_id": mod_id,
            "limit": limit,
            "offset": offset,
            "include_details": details,
        },
    )


@grp_recipe.command("get")
@click.argument("recipe_id")
@_recipe_source
@click.pass_obj
def cmd_recipe_get(cfg: CliContext, recipe_id: str, source: str | None) -> None:
    """Show details for an exact recipe ID returned by 'recipe search'."""
    _run_tool(cfg, "mc_get_recipe", {"source": source, "recipe_id": recipe_id})


# =====================================================================
# KubeJS and Java diagnostics
# =====================================================================


@main.group("kubejs")
def grp_kubejs() -> None:
    """Run trusted snippets in an active KubeJS context."""


@grp_kubejs.command("eval")
@click.argument("script", required=False)
@click.option(
    "--file", "script_file", type=click.File("r", encoding="utf-8-sig"),
    help="Read UTF-8 source from a local file or - for stdin.",
)
@click.option("--side", type=click.Choice(["server", "client"]), default="server", show_default=True)
@click.pass_obj
def cmd_kubejs_eval(cfg: CliContext, script: str | None, script_file: TextIO | None, side: str) -> None:
    """Run SCRIPT once and return the value of its last expression.

    Requires an authenticated local bridge with KubeJS eval enabled. Scripts can
    change game state. An HTTP timeout does not stop a running script.
    """
    if (script is None) == (script_file is None):
        raise click.UsageError("Provide exactly one of SCRIPT or --file.")
    if script_file is not None:
        try:
            script = script_file.read(32769)
        except (OSError, UnicodeDecodeError) as exc:
            raise click.BadParameter(f"Could not read UTF-8 script ({exc}).", param_hint="--file") from exc
    if not script or not script.strip():
        raise click.UsageError("Script cannot be blank.")
    if len(script.encode("utf-16-le")) > 32768 * 2:
        raise click.UsageError("Script exceeds the limit of 32768 UTF-16 code units.")
    _run_tool(cfg, "kubejs_eval", {"script": script, "side": side})


@main.group("java")
def grp_java() -> None:
    """Inspect Java classes, live game types, threads and the JVM."""


_java_limit = click.option("--limit", type=click.IntRange(1, 100), default=50, show_default=True)
_java_offset = click.option("--offset", type=click.IntRange(min=0), default=0, show_default=True)


@grp_java.command("runtime")
@click.pass_obj
def cmd_java_runtime(cfg: CliContext) -> None:
    """Show JVM information and the runtime class names of live targets."""
    _run_tool(cfg, "mc_java_runtime")


@grp_java.command("search")
@click.argument("query", required=False)
@click.option("--mod", "mod_id", help="Restrict the search to a mod ID.")
@_java_limit
@_java_offset
@click.pass_obj
def cmd_java_search(cfg: CliContext, query: str | None, mod_id: str | None, limit: int, offset: int) -> None:
    """Search class names in game and mod files reported by the loader."""
    _run_tool(cfg, "mc_java_search_classes", {"query": query, "mod_id": mod_id, "limit": limit, "offset": offset})


@grp_java.command("class")
@click.argument("class_name", required=False)
@click.option(
    "--target", type=click.Choice([
        "client_player", "server_player", "client_level", "server_level", "screen", "menu", "server", "item", "block_entity",
    ]),
    help="Inspect the class of a live game object.",
)
@click.option("--item-id", help="Registry ID for --target item, e.g. minecraft:diamond_sword.")
@click.option("-x", type=int, help="Block entity X coordinate.")
@click.option("-y", type=int, help="Block entity Y coordinate.")
@click.option("-z", type=int, help="Block entity Z coordinate.")
@click.option("--query", help="Filter members by name or signature.")
@click.option("--inherited", is_flag=True, help="Include members from superclasses and interfaces.")
@_java_limit
@_java_offset
@click.pass_obj
def cmd_java_class(
    cfg: CliContext, class_name: str | None, target: str | None, item_id: str | None,
    x: int | None, y: int | None, z: int | None, query: str | None, inherited: bool, limit: int, offset: int,
) -> None:
    """Inspect a fully qualified CLASS_NAME or a live --target.

    For block_entity, supply all three coordinates or aim at a block.
    """
    if (class_name is None) == (target is None) or (class_name is not None and not class_name.strip()):
        raise click.UsageError("Provide exactly one of CLASS_NAME or --target.")
    if target == "item":
        if not item_id or not item_id.strip():
            raise click.UsageError("--target item requires --item-id.")
    elif item_id is not None:
        raise click.UsageError("--item-id requires --target item.")
    if (x, y, z) != (None, None, None):
        if target != "block_entity":
            raise click.UsageError("Coordinates require --target block_entity.")
        if None in (x, y, z):
            raise click.UsageError("Supply -x, -y and -z together or omit all three.")
    _run_tool(
        cfg,
        "mc_java_class_info",
        {
            "class_name": class_name, "target": target, "item_id": item_id, "x": x, "y": y, "z": z,
            "query": query, "inherited": inherited, "limit": limit, "offset": offset,
        },
    )


@grp_java.command("threads")
@click.argument("query", required=False)
@click.option("--stacks", is_flag=True, help="Include stack frames for the returned threads.")
@click.option("--max-frames", type=click.IntRange(1, 64), default=20, show_default=True)
@_java_limit
@_java_offset
@click.pass_obj
def cmd_java_threads(cfg: CliContext, query: str | None, stacks: bool, max_frames: int, limit: int, offset: int) -> None:
    """List JVM threads, optionally filtering by thread name."""
    _run_tool(
        cfg,
        "mc_java_threads",
        {"query": query, "stacks": stacks, "max_frames": max_frames, "limit": limit, "offset": offset},
    )


# =====================================================================
# Performance profiling
# =====================================================================


_profile_limit = click.option("--limit", type=click.IntRange(1, 50), default=10, show_default=True)


@main.group("spark")
def grp_spark() -> None:
    """Sample performance and analyze local spark reports without uploading them."""


@grp_spark.command("health")
@click.pass_obj
def cmd_spark_health(cfg: CliContext) -> None:
    """Read TPS, tick duration, CPU, heap and GC metrics where available."""
    _run_tool(cfg, "spark_health")


@grp_spark.command("start")
@click.option("--mode", type=click.Choice(["execution", "allocation", "ticks"]), default="execution", show_default=True)
@click.option("--duration", type=click.IntRange(1, 600), default=30, show_default=True, help="Sampling time in seconds.")
@click.option("--interval", type=int, help="Execution interval in ms (default 4) or allocation interval in bytes (default 524287).")
@click.option("--thread", help="Exact thread name, e.g. 'Render thread', or '*' for all. Defaults to the game thread.")
@click.option("--grouping", type=click.Choice(["pool", "name", "all"]), help="Group threads by pool, by name or as one.")
@click.option("--only-ticks-over", type=click.IntRange(1, 60000), help="Slow tick threshold in ms (ticks mode default 50).")
@click.option("--force-java", is_flag=True, help="Use the Java sampler for execution profiling.")
@click.option("--ignore-sleeping", is_flag=True, help="Skip sleeping threads during execution profiling.")
@click.option("--alloc-live-only", is_flag=True, help="Sample live allocations only in allocation mode.")
@click.pass_obj
def cmd_spark_start(
    cfg: CliContext, mode: str, duration: int, interval: int | None, thread: str | None, grouping: str | None,
    only_ticks_over: int | None, force_java: bool, ignore_sleeping: bool, alloc_live_only: bool,
) -> None:
    """Start a timed spark capture. Check progress with `spark status`."""
    if mode == "ticks" and (interval is not None or thread is not None or grouping is not None):
        raise click.UsageError("Ticks mode only accepts --duration and --only-ticks-over.")
    if mode != "execution" and (force_java or ignore_sleeping):
        raise click.UsageError("--force-java and --ignore-sleeping require execution mode.")
    if mode != "allocation" and alloc_live_only:
        raise click.UsageError("--alloc-live-only requires allocation mode.")
    if mode == "allocation" and only_ticks_over is not None:
        raise click.UsageError("--only-ticks-over requires execution or ticks mode.")
    if interval is not None:
        low, high = (1024, 1073741824) if mode == "allocation" else (1, 1000)
        if not low <= interval <= high:
            raise click.BadParameter(f"Expected {low}..{high} for {mode} mode.", param_hint="--interval")
    if thread is not None and not thread.strip():
        raise click.BadParameter("Provide a thread name or '*'.", param_hint="--thread")
    _run_tool(
        cfg,
        "spark_profiler",
        {
            "action": "start", "mode": mode, "duration": duration, "interval": interval, "thread": thread,
            "grouping": grouping, "only_ticks_over": only_ticks_over, "force_java": force_java or None,
            "ignore_sleeping": ignore_sleeping or None, "alloc_live_only": alloc_live_only or None,
        },
    )


@grp_spark.command("status")
@click.pass_obj
def cmd_spark_status(cfg: CliContext) -> None:
    """Check the sampler state."""
    _run_tool(cfg, "spark_profiler", {"action": "status"})


@grp_spark.command("stop")
@click.pass_obj
def cmd_spark_stop(cfg: CliContext) -> None:
    """Finish the bridge's active capture early and keep the results."""
    _run_tool(cfg, "spark_profiler", {"action": "stop"})


@grp_spark.command("cancel")
@click.pass_obj
def cmd_spark_cancel(cfg: CliContext) -> None:
    """Discard the bridge's active capture."""
    _run_tool(cfg, "spark_profiler", {"action": "cancel"})


@grp_spark.command("reports")
@_profile_limit
@click.pass_obj
def cmd_spark_reports(cfg: CliContext, limit: int) -> None:
    """List local spark report names for `spark analyze`."""
    _run_tool(cfg, "spark_reports", {"limit": limit})


@grp_spark.command("analyze")
@click.argument("report", required=False)
@click.option("--query", help="Filter by class, method or mod.")
@click.option("--thread", help="Filter sampled threads by a case-insensitive name fragment.")
@_profile_limit
@click.pass_obj
def cmd_spark_analyze(
    cfg: CliContext, report: str | None, query: str | None, thread: str | None, limit: int,
) -> None:
    """Analyze a local report or the latest bridge capture.

    Use a file name from `spark reports`, 'active' for the running sampler, or
    'ticks' for the last in-memory tick capture. Omit REPORT for the latest result.
    """
    if report is not None and (not report.strip() or report in (".", "..") or "/" in report or "\\" in report):
        raise click.BadParameter("Use the file name from 'spark reports' without a path.", param_hint="REPORT")
    _run_tool(cfg, "spark_analyze", {"report": report, "query": query, "thread": thread, "limit": limit})


@grp_spark.command("heap")
@click.option("--query", help="Filter by class name.")
@_profile_limit
@click.pass_obj
def cmd_spark_heap(cfg: CliContext, query: str | None, limit: int) -> None:
    """Capture a local heap summary. Garbage collection can briefly pause the game."""
    _run_tool(cfg, "spark_heap_summary", {"query": query, "limit": limit})


@main.group("observable")
def grp_observable() -> None:
    """Profile entity and block entity ticks with Observable."""


@main.group("carpet")
def grp_carpet() -> None:
    """Profile server ticks and entities with Carpet."""


_tick_duration = click.option("--duration", type=click.IntRange(1, 300), default=30, show_default=True, help="Seconds.")


@grp_observable.command("start")
@_tick_duration
@click.pass_obj
def cmd_observable_start(cfg: CliContext, duration: int) -> None:
    """Start a timed Observable capture."""
    _run_tool(cfg, "observable_profile", {"action": "start", "duration": duration})


@grp_carpet.command("start")
@click.option("--mode", type=click.Choice(["ticks", "entities"]), default="ticks", show_default=True)
@_tick_duration
@click.pass_obj
def cmd_carpet_start(cfg: CliContext, mode: str, duration: int) -> None:
    """Start a timed Carpet capture."""
    _run_tool(cfg, "carpet_profile", {"action": "start", "mode": mode, "duration": duration})


def _register_tick_commands(group: click.Group, tool: str) -> None:
    @group.command("status")
    @click.pass_obj
    def status(cfg: CliContext) -> None:
        """Check capture progress."""
        _run_tool(cfg, tool, {"action": "status"})

    @group.command("cancel")
    @click.pass_obj
    def cancel(cfg: CliContext) -> None:
        """Discard the active capture."""
        _run_tool(cfg, tool, {"action": "cancel"})

    @group.command("stop")
    @click.option("--query", help="Filter results by keyword.")
    @_profile_limit
    @click.pass_obj
    def stop(cfg: CliContext, query: str | None, limit: int) -> None:
        """Finish the capture early and show results."""
        _run_tool(cfg, tool, {"action": "stop", "query": query, "limit": limit})

    @group.command("analyze")
    @click.option("--query", help="Filter results by keyword.")
    @_profile_limit
    @click.pass_obj
    def analyze(cfg: CliContext, query: str | None, limit: int) -> None:
        """Analyze the latest capture."""
        _run_tool(cfg, tool, {"action": "analyze", "query": query, "limit": limit})


_register_tick_commands(grp_observable, "observable_profile")
_register_tick_commands(grp_carpet, "carpet_profile")


# =====================================================================
# Player, Entities & Gameplay Actions
# =====================================================================


@main.group("player")
def grp_player() -> None:
    """Player state, nearby entities, movement, aiming, and world interaction."""


@grp_player.command("info")
@click.option("--raycast", type=float, default=6.0, show_default=True, help="Crosshair raycast distance.")
@click.pass_obj
def cmd_player_info(cfg: CliContext, raycast: float) -> None:
    """Get player position, rotation, vitals, effects, held items, and crosshair target."""
    _run_tool(cfg, "mc_get_player_info", {"raycast_distance": raycast})


@grp_player.command("entities")
@click.option("-r", "--radius", type=float, default=32.0, show_default=True)
@click.option("--filter", "type_filter", default=None, help="Filter by entity type ID or name.")
@click.option("--limit", type=int, default=50, show_default=True)
@click.pass_obj
def cmd_player_entities(cfg: CliContext, radius: float, type_filter: str | None, limit: int) -> None:
    """List nearby entities."""
    _run_tool(cfg, "mc_get_nearby_entities", {"radius": radius, "type_filter": type_filter, "limit": limit})


@grp_player.command("look")
@click.option("--yaw", type=float, default=None, help="Absolute yaw in degrees.")
@click.option("--pitch", type=float, default=None, help="Absolute pitch in degrees (-90..90).")
@click.option("--delta-yaw", type=float, default=None, help="Relative yaw offset in degrees (+right, -left).")
@click.option("--delta-pitch", type=float, default=None, help="Relative pitch offset in degrees (-up, +down).")
@click.option("-x", "--target-x", type=float, default=None)
@click.option("-y", "--target-y", type=float, default=None)
@click.option("-z", "--target-z", type=float, default=None)
@click.option("--entity-id", type=int, default=None, help="Entity numeric ID to look at.")
@click.pass_obj
def cmd_player_look(
    cfg: CliContext,
    yaw: float | None,
    pitch: float | None,
    delta_yaw: float | None,
    delta_pitch: float | None,
    target_x: float | None,
    target_y: float | None,
    target_z: float | None,
    entity_id: int | None,
) -> None:
    """Look by absolute (yaw, pitch), relative (delta-yaw, delta-pitch), world coordinates (x, y, z), or entity_id."""
    _run_tool(
        cfg,
        "mc_player_look",
        {
            "yaw": yaw,
            "pitch": pitch,
            "delta_yaw": delta_yaw,
            "delta_pitch": delta_pitch,
            "target_x": target_x,
            "target_y": target_y,
            "target_z": target_z,
            "entity_id": entity_id,
        },
    )


@grp_player.command("move")
@click.option("--forward", "-w", is_flag=True)
@click.option("--backward", "-s", is_flag=True)
@click.option("--left", "-a", is_flag=True)
@click.option("--right", "-d", is_flag=True)
@click.option("--jump", is_flag=True)
@click.option("--sneak", is_flag=True)
@click.option("--sprint", is_flag=True)
@click.option("--ticks", type=int, default=10, show_default=True, help="Hold duration in ticks (20 ticks = 1s; 0 stops).")
@click.pass_obj
def cmd_player_move(
    cfg: CliContext,
    forward: bool,
    backward: bool,
    left: bool,
    right: bool,
    jump: bool,
    sneak: bool,
    sprint: bool,
    ticks: int,
) -> None:
    """Hold movement keys for N game ticks."""
    _run_tool(
        cfg,
        "mc_player_move",
        {
            "forward": forward,
            "backward": backward,
            "left": left,
            "right": right,
            "jump": jump,
            "sneak": sneak,
            "sprint": sprint,
            "duration_ticks": ticks,
        },
    )


@grp_player.command("hotbar")
@click.argument("slot", type=click.IntRange(0, 8))
@click.pass_obj
def cmd_player_hotbar(cfg: CliContext, slot: int) -> None:
    """Select hotbar slot (0..8)."""
    _run_tool(cfg, "mc_select_hotbar", {"slot": slot})


@grp_player.command("interact-block")
@click.argument("x", type=int)
@click.argument("y", type=int)
@click.argument("z", type=int)
@click.option("--button", type=click.Choice(["right", "left"]), default="right", show_default=True)
@click.option("--face", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default="up", show_default=True)
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.option("--sneak", is_flag=True, help="Hold Shift/sneak while clicking the block.")
@click.option("--no-look", is_flag=True, help="Do not rotate camera toward block first.")
@click.option("--hold-ticks", type=int, default=0, show_default=True, help="Hold duration in ticks (0/1 = single click).")
@click.pass_obj
def cmd_player_interact_block(
    cfg: CliContext,
    x: int,
    y: int,
    z: int,
    button: str,
    face: str,
    hand: str,
    sneak: bool,
    no_look: bool,
    hold_ticks: int,
) -> None:
    """Right-click or left-click a block/machine at (x, y, z) with optional Shift/sneak."""
    _run_tool(
        cfg,
        "mc_interact_block",
        {
            "x": x,
            "y": y,
            "z": z,
            "button": button,
            "face": face,
            "hand": hand,
            "sneak": sneak,
            "look_at": not no_look,
            "hold_ticks": hold_ticks,
        },
    )


@grp_player.command("click-block")
@click.option("-x", type=int, default=None, help="Block X (omit x/y/z to target crosshair block).")
@click.option("-y", type=int, default=None, help="Block Y.")
@click.option("-z", type=int, default=None, help="Block Z.")
@click.option("--button", type=click.Choice(["right", "left"]), default="right", show_default=True)
@click.option("--face", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default="up", show_default=True)
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.option("--sneak", is_flag=True, help="Hold Shift/sneak while clicking.")
@click.option("--no-look", is_flag=True, help="Do not rotate camera toward block first.")
@click.option("--hold-ticks", type=int, default=1, show_default=True, help="Hold duration in ticks (1 = single click).")
@click.pass_obj
def cmd_player_click_block(
    cfg: CliContext,
    x: int | None,
    y: int | None,
    z: int | None,
    button: str,
    face: str,
    hand: str,
    sneak: bool,
    no_look: bool,
    hold_ticks: int,
) -> None:
    """Left-click or right-click a block/machine (with or without Shift/sneak) at coords or crosshair."""
    _run_tool(
        cfg,
        "mc_click_block",
        {
            "x": x,
            "y": y,
            "z": z,
            "button": button,
            "face": face,
            "hand": hand,
            "sneak": sneak,
            "look_at": not no_look,
            "hold_ticks": hold_ticks,
        },
    )


@grp_player.command("interact-entity")
@click.argument("entity_id", type=int)
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.option("--sneak", is_flag=True, help="Hold Shift/sneak while interacting.")
@click.option("--no-look", is_flag=True, help="Do not rotate camera toward entity first.")
@click.pass_obj
def cmd_player_interact_entity(cfg: CliContext, entity_id: int, hand: str, sneak: bool, no_look: bool) -> None:
    """Right-click an entity by entity_id (with optional Shift/sneak)."""
    _run_tool(
        cfg,
        "mc_interact_entity",
        {"entity_id": entity_id, "hand": hand, "sneak": sneak, "look_at": not no_look},
    )


@grp_player.command("use")
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.option("--button", type=click.Choice(["right", "left"]), default="right", show_default=True)
@click.option("--sneak", is_flag=True, help="Hold Shift/sneak while using item.")
@click.option("--target", "target_type", type=click.Choice(["air", "block", "entity"]), default=None, help="Target mode: air, block, or entity.")
@click.option("-x", type=int, default=None, help="Target block X.")
@click.option("-y", type=int, default=None, help="Target block Y.")
@click.option("-z", type=int, default=None, help="Target block Z.")
@click.option("--face", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default="up", show_default=True)
@click.option("--entity-id", type=int, default=None, help="Target entity ID.")
@click.option("--no-look", is_flag=True, help="Do not rotate camera toward target first.")
@click.option("--hold-ticks", type=int, default=0, show_default=True, help="Hold duration in ticks (e.g. bow, eating, mining).")
@click.pass_obj
def cmd_player_use(
    cfg: CliContext,
    hand: str,
    button: str,
    sneak: bool,
    target_type: str | None,
    x: int | None,
    y: int | None,
    z: int | None,
    face: str,
    entity_id: int | None,
    no_look: bool,
    hold_ticks: int,
) -> None:
    """Use held item with left/right click, with/without Shift, targeting air, a block, or an entity."""
    _run_tool(
        cfg,
        "mc_use_item",
        {
            "hand": hand,
            "button": button,
            "sneak": sneak,
            "target_type": target_type,
            "x": x,
            "y": y,
            "z": z,
            "face": face,
            "entity_id": entity_id,
            "look_at": not no_look,
            "hold_ticks": hold_ticks,
        },
    )


@grp_player.command("attack")
@click.option("--entity-id", type=int, default=None, help="Specific entity ID (omit to attack crosshair target).")
@click.option("-x", type=int, default=None, help="Optional block X to left-click/start breaking.")
@click.option("-y", type=int, default=None, help="Optional block Y.")
@click.option("-z", type=int, default=None, help="Optional block Z.")
@click.option("--face", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default="up", show_default=True)
@click.option("--sneak", is_flag=True, help="Hold Shift/sneak while attacking.")
@click.option("--no-look", is_flag=True, help="Do not rotate camera toward target first.")
@click.pass_obj
def cmd_player_attack(
    cfg: CliContext,
    entity_id: int | None,
    x: int | None,
    y: int | None,
    z: int | None,
    face: str,
    sneak: bool,
    no_look: bool,
) -> None:
    """Left-click / attack an entity, a block, or crosshair target (with optional Shift/sneak)."""
    _run_tool(
        cfg,
        "mc_attack",
        {
            "entity_id": entity_id,
            "x": x,
            "y": y,
            "z": z,
            "face": face,
            "sneak": sneak,
            "look_at": not no_look,
        },
    )


@grp_player.command("drop")
@click.option("--all", "drop_all", is_flag=True, help="Drop entire stack instead of 1 item.")
@click.pass_obj
def cmd_player_drop(cfg: CliContext, drop_all: bool) -> None:
    """Drop currently held item."""
    _run_tool(cfg, "mc_drop_item", {"all": drop_all})


# =====================================================================
# Commands & Chat
# =====================================================================


@main.group("cmd")
def grp_cmd() -> None:
    """Slash commands & chat messages."""


@grp_cmd.command("run")
@click.argument("command")
@click.option("--dimension", "-d", default=None, help="Optional dimension ID to execute the command in (server-side only).")
@click.option("-x", type=float, default=None, help="Optional execution origin X coordinate (server-side only).")
@click.option("-y", type=float, default=None, help="Optional execution origin Y coordinate (server-side only).")
@click.option("-z", type=float, default=None, help="Optional execution origin Z coordinate (server-side only).")
@click.option("--as-console", is_flag=True, help="Execute from server console context instead of the player.")
@click.option("--as-client", is_flag=True, help="Force sending via client chat command packet.")
@click.pass_obj
def cmd_run(
    cfg: CliContext,
    command: str,
    dimension: str | None,
    x: float | None,
    y: float | None,
    z: float | None,
    as_console: bool,
    as_client: bool,
) -> None:
    """Execute a Minecraft slash command with output capture (on SP/server) or client packet (on remote MP)."""
    _run_tool(
        cfg,
        "mc_execute_command",
        {
            "command": command,
            "dimension": dimension,
            "x": x,
            "y": y,
            "z": z,
            "as_console": as_console,
            "as_client": as_client,
        },
    )


@grp_cmd.command("chat")
@click.argument("message")
@click.pass_obj
def cmd_chat(cfg: CliContext, message: str) -> None:
    """Send a chat message."""
    _run_tool(cfg, "mc_send_chat", {"message": message})


# =====================================================================
# UI Inspection & Human-Aligned Control
# =====================================================================


@main.group("ui")
def grp_ui() -> None:
    """GUI inspection (slots, fluid tanks, widgets, machine data, screenshot) & human-aligned control."""


@grp_ui.command("info")
@click.option("--include-empty", is_flag=True, help="Include empty container slots.")
@click.option("--screenshot", "shot_path", default=None, help="Also capture GUI screenshot and save PNG to this path.")
@click.option("--no-crop", is_flag=True, help="When --screenshot is set, capture full window instead of cropping to GUI.")
@click.pass_obj
def cmd_ui_info(cfg: CliContext, include_empty: bool, shot_path: str | None, no_crop: bool) -> None:
    """Inspect current GUI: widgets, fluid tanks, progress bars, slot distribution, data_slots, machine telemetry, and optional screenshot."""
    _run_tool(
        cfg,
        "mc_get_ui_info",
        {
            "include_empty_slots": include_empty,
            "include_screenshot": shot_path is not None,
            "crop_to_gui": not no_crop,
        },
        save_image=shot_path,
    )


@grp_ui.command("click")
@click.option("-x", type=float, default=None, help="GUI X coordinate.")
@click.option("-y", type=float, default=None, help="GUI Y coordinate.")
@click.option("--slot", "slot_index", type=int, default=None, help="Container slot_index.")
@click.option("--widget", "widget_index", type=int, default=None, help="Widget index from `ui info`.")
@click.option("--text", "widget_text", default=None, help="Case-insensitive substring matching widget text/id/tooltip.")
@click.option("--button", type=int, default=0, show_default=True, help="0=left, 1=right, 2=middle.")
@click.option("--double", "double_click", is_flag=True, help="Double click.")
@click.option("--shift", is_flag=True, help="Hold Shift modifier during click.")
@click.option("--ctrl", is_flag=True, help="Hold Ctrl modifier during click.")
@click.option("--alt", is_flag=True, help="Hold Alt modifier during click.")
@click.pass_obj
def cmd_ui_click(
    cfg: CliContext,
    x: float | None,
    y: float | None,
    slot_index: int | None,
    widget_index: int | None,
    widget_text: str | None,
    button: int,
    double_click: bool,
    shift: bool,
    ctrl: bool,
    alt: bool,
) -> None:
    """Click inside the open GUI like a human (syncs real mouse cursor & Shift/Ctrl/Alt modifiers)."""
    _run_tool(
        cfg,
        "mc_ui_click",
        {
            "x": x,
            "y": y,
            "slot_index": slot_index,
            "widget_index": widget_index,
            "widget_text": widget_text,
            "button": button,
            "double_click": double_click,
            "shift": shift,
            "ctrl": ctrl,
            "alt": alt,
        },
    )


@grp_ui.command("hover")
@click.option("-x", type=float, default=None, help="GUI X coordinate.")
@click.option("-y", type=float, default=None, help="GUI Y coordinate.")
@click.option("--slot", "slot_index", type=int, default=None, help="Container slot_index.")
@click.option("--widget", "widget_index", type=int, default=None, help="Widget index.")
@click.option("--text", "widget_text", default=None, help="Widget text/id substring.")
@click.pass_obj
def cmd_ui_hover(
    cfg: CliContext,
    x: float | None,
    y: float | None,
    slot_index: int | None,
    widget_index: int | None,
    widget_text: str | None,
) -> None:
    """Move mouse cursor over a target and read live hover tooltips."""
    _run_tool(
        cfg,
        "mc_ui_hover",
        {"x": x, "y": y, "slot_index": slot_index, "widget_index": widget_index, "widget_text": widget_text},
    )


@grp_ui.command("drag")
@click.option("--from-x", type=float, default=None)
@click.option("--from-y", type=float, default=None)
@click.option("--to-x", type=float, default=None)
@click.option("--to-y", type=float, default=None)
@click.option("--from-slot", type=int, default=None)
@click.option("--to-slot", type=int, default=None)
@click.option("--button", type=int, default=0, show_default=True)
@click.option("--steps", type=int, default=8, show_default=True)
@click.pass_obj
def cmd_ui_drag(
    cfg: CliContext,
    from_x: float | None,
    from_y: float | None,
    to_x: float | None,
    to_y: float | None,
    from_slot: int | None,
    to_slot: int | None,
    button: int,
    steps: int,
) -> None:
    """Drag mouse across the open UI (for drag-splitting stacks across slots, sliders, scrollbars)."""
    _run_tool(
        cfg,
        "mc_ui_drag",
        {
            "from_x": from_x,
            "from_y": from_y,
            "to_x": to_x,
            "to_y": to_y,
            "from_slot": from_slot,
            "to_slot": to_slot,
            "button": button,
            "steps": steps,
        },
    )


@grp_ui.command("click-slot")
@click.argument("slot_index", type=int)
@click.option(
    "--type",
    "click_type",
    type=click.Choice(["PICKUP", "QUICK_MOVE", "SWAP", "CLONE", "THROW", "QUICK_CRAFT", "PICKUP_ALL"], case_sensitive=False),
    default="PICKUP",
    show_default=True,
)
@click.option("--button", type=int, default=0, show_default=True, help="0=left, 1=right, or hotbar 0..8 for SWAP.")
@click.pass_obj
def cmd_ui_click_slot(cfg: CliContext, slot_index: int, click_type: str, button: int) -> None:
    """Click a container slot via protocol ClickType (e.g. QUICK_MOVE for Shift+Click)."""
    _run_tool(cfg, "mc_ui_click_slot", {"slot_index": slot_index, "click_type": click_type.upper(), "button": button})


@grp_ui.command("type")
@click.argument("text")
@click.option("--widget", "widget_index", type=int, default=None, help="EditBox widget index to focus first.")
@click.option("--clear", "clear_first", is_flag=True, help="Clear existing text first.")
@click.option("--submit", is_flag=True, help="Press Enter after typing.")
@click.pass_obj
def cmd_ui_type(cfg: CliContext, text: str, widget_index: int | None, clear_first: bool, submit: bool) -> None:
    """Type text into the focused or indexed UI text field."""
    _run_tool(cfg, "mc_ui_type_text", {"text": text, "widget_index": widget_index, "clear_first": clear_first, "submit": submit})


@grp_ui.command("key")
@click.argument("key", required=False, default=None)
@click.option("--code", "key_code", type=int, default=None, help="Raw GLFW key code.")
@click.option("--shift", is_flag=True)
@click.option("--ctrl", is_flag=True)
@click.option("--alt", is_flag=True)
@click.pass_obj
def cmd_ui_key(cfg: CliContext, key: str | None, key_code: int | None, shift: bool, ctrl: bool, alt: bool) -> None:
    """Send a key press (e.g. ESCAPE, ENTER, TAB, E, F1) to the open UI."""
    _run_tool(cfg, "mc_ui_key_press", {"key": key, "key_code": key_code, "shift": shift, "ctrl": ctrl, "alt": alt})


@grp_ui.command("scroll")
@click.option("-x", type=float, default=None)
@click.option("-y", type=float, default=None)
@click.option("--dx", "delta_x", type=float, default=0.0, show_default=True)
@click.option("--dy", "delta_y", type=float, default=-1.0, show_default=True, help="Positive=up, negative=down.")
@click.option("--shift", is_flag=True, help="Hold Shift modifier during scroll.")
@click.option("--ctrl", is_flag=True, help="Hold Ctrl modifier during scroll.")
@click.option("--alt", is_flag=True, help="Hold Alt modifier during scroll.")
@click.pass_obj
def cmd_ui_scroll(
    cfg: CliContext,
    x: float | None,
    y: float | None,
    delta_x: float,
    delta_y: float,
    shift: bool,
    ctrl: bool,
    alt: bool,
) -> None:
    """Scroll mouse wheel inside the open UI."""
    _run_tool(
        cfg,
        "mc_ui_scroll",
        {
            "x": x,
            "y": y,
            "delta_x": delta_x,
            "delta_y": delta_y,
            "shift": shift,
            "ctrl": ctrl,
            "alt": alt,
        },
    )


@grp_ui.command("open")
@click.option("--type", "ui_type", type=click.Choice(["inventory", "pause", "block", "entity", "item"]), default=None, help="UI type to open (auto-detected if omitted).")
@click.option("-x", type=int, default=None, help="Block X (for --type block).")
@click.option("-y", type=int, default=None, help="Block Y.")
@click.option("-z", type=int, default=None, help="Block Z.")
@click.option("--entity-id", type=int, default=None, help="Entity ID (for --type entity).")
@click.option("--face", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default="up", show_default=True)
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.option("--sneak", is_flag=True, help="Hold Shift/sneak while opening.")
@click.pass_obj
def cmd_ui_open(
    cfg: CliContext,
    ui_type: str | None,
    x: int | None,
    y: int | None,
    z: int | None,
    entity_id: int | None,
    face: str,
    hand: str,
    sneak: bool,
) -> None:
    """Open player inventory, pause menu, a block/machine UI, entity UI, or held item GUI."""
    _run_tool(
        cfg,
        "mc_ui_open",
        {
            "type": ui_type,
            "x": x,
            "y": y,
            "z": z,
            "entity_id": entity_id,
            "face": face,
            "hand": hand,
            "sneak": sneak,
        },
    )


@grp_ui.command("close")
@click.pass_obj
def cmd_ui_close(cfg: CliContext) -> None:
    """Close the currently open UI screen or container."""
    _run_tool(cfg, "mc_ui_close")


# =====================================================================
# Universal Mod Config Management
# =====================================================================


def _parse_scalar_value(raw: str) -> Any:
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        return raw


@main.group("config")
def grp_config() -> None:
    """Universal mod config listing, reading, form-schema inspection, editing, and saving."""


@grp_config.command("list")
@click.option("--mod", "mod_id", default=None, help="Filter by mod ID substring.")
@click.option("--query", default=None, help="Filter by file path, name, or mod ID substring.")
@click.option(
    "--scope",
    type=click.Choice(["all", "common", "client", "server", "startup", "config", "serverconfig", "defaultconfigs"]),
    default="all",
    show_default=True,
)
@click.option("--format", "fmt", default=None, help="Optional format filter (e.g. toml, json, json5, properties).")
@click.pass_obj
def cmd_config_list(cfg: CliContext, mod_id: str | None, query: str | None, scope: str, fmt: str | None) -> None:
    """List all live Forge/NeoForge ModConfigs and disk config files."""
    _run_tool(cfg, "mc_config_list", {"mod_id": mod_id, "query": query, "scope": scope, "format": fmt})


@grp_config.command("get")
@click.argument("file", required=False, default=None)
@click.option("--mod", "mod_id", default=None, help="Mod ID to resolve automatically if FILE is omitted.")
@click.option("--type", "config_type", type=click.Choice(["common", "client", "server", "startup"]), default=None)
@click.option("--raw", "include_raw", is_flag=True, help="Include raw file text.")
@click.pass_obj
def cmd_config_get(
    cfg: CliContext,
    file: str | None,
    mod_id: str | None,
    config_type: str | None,
    include_raw: bool,
) -> None:
    """Read a mod configuration by relative file ID or --mod."""
    _run_tool(cfg, "mc_config_get", {"file": file, "mod_id": mod_id, "type": config_type, "include_raw": include_raw})


@grp_config.command("form")
@click.argument("file", required=False, default=None)
@click.option("--mod", "mod_id", default=None, help="Mod ID to resolve automatically if FILE is omitted.")
@click.option("--type", "config_type", type=click.Choice(["common", "client", "server", "startup"]), default=None)
@click.option("--section", default=None, help="Filter by section name substring.")
@click.option("--query", default=None, help="Filter by field path, label, or comment substring.")
@click.pass_obj
def cmd_config_form(
    cfg: CliContext,
    file: str | None,
    mod_id: str | None,
    config_type: str | None,
    section: str | None,
    query: str | None,
) -> None:
    """View a mod config as a structured form (sections, types, defaults, min/max ranges, enums, comments)."""
    _run_tool(
        cfg,
        "mc_config_form",
        {"file": file, "mod_id": mod_id, "type": config_type, "section": section, "query": query},
    )


@grp_config.command("set")
@click.argument("file", required=False, default=None)
@click.option("--mod", "mod_id", default=None, help="Mod ID to resolve automatically if FILE is omitted.")
@click.option("--type", "config_type", type=click.Choice(["common", "client", "server", "startup"]), default=None)
@click.option("--path", "key_path", default=None, help="Single dotted key path (e.g. general.maxSpeed).")
@click.option("--value", "raw_value", default=None, help="New value for --path (JSON-parsed or string).")
@click.option("--updates", "raw_updates", default=None, help="JSON object of dotted paths to values.")
@click.option("--backup", "create_backup", is_flag=True, help="Create a .bak backup before saving.")
@click.option("--dry-run", is_flag=True, help="Validate without modifying live config or writing to disk.")
@click.pass_obj
def cmd_config_set(
    cfg: CliContext,
    file: str | None,
    mod_id: str | None,
    config_type: str | None,
    key_path: str | None,
    raw_value: str | None,
    raw_updates: str | None,
    create_backup: bool,
    dry_run: bool,
) -> None:
    """Modify and save one or more values in a mod configuration (updates live config + preserves comments on disk)."""
    args: dict[str, Any] = {
        "file": file,
        "mod_id": mod_id,
        "type": config_type,
        "path": key_path,
        "create_backup": create_backup,
        "dry_run": dry_run,
    }
    if raw_value is not None:
        args["value"] = _parse_scalar_value(raw_value)
    if raw_updates is not None:
        try:
            parsed_updates = json.loads(raw_updates)
        except json.JSONDecodeError as e:
            emit_error("INVALID_ARGS", f"Invalid JSON for --updates: {e}", as_json=cfg.json_errors)
            handle_exit(3)
        if not isinstance(parsed_updates, dict):
            emit_error("INVALID_ARGS", "--updates must be a JSON object.", as_json=cfg.json_errors)
            handle_exit(3)
        args["updates"] = parsed_updates
    _run_tool(cfg, "mc_config_set", args)


# =====================================================================
# Conditional Mod Integrations: FTB Quests, AE2, Curios/Trinkets, JEI
# =====================================================================


@main.group("ftbquests")
def grp_ftbquests() -> None:
    """[FTB Quests] Inspect chapters/quests, open quest GUI, and claim rewards."""


@grp_ftbquests.command("chapters")
@click.option("--include-hidden", is_flag=True)
@click.pass_obj
def cmd_ftbq_chapters(cfg: CliContext, include_hidden: bool) -> None:
    _run_tool(cfg, "ftbquests_list_chapters", {"include_hidden": include_hidden})


@grp_ftbquests.command("quests")
@click.option("--chapter", "chapter_id", default=None, help="Chapter hex code or decimal ID.")
@click.option("--search", default=None, help="Substring matching quest title/subtitle.")
@click.option("--status", type=click.Choice(["all", "available", "completed", "locked", "unclaimed"]), default="all", show_default=True)
@click.option("--limit", type=int, default=100, show_default=True)
@click.pass_obj
def cmd_ftbq_quests(cfg: CliContext, chapter_id: str | None, search: str | None, status: str, limit: int) -> None:
    _run_tool(cfg, "ftbquests_list_quests", {"chapter_id": chapter_id, "search": search, "status": status, "limit": limit})


@grp_ftbquests.command("quest")
@click.option("--id", "quest_id", default=None, help="Quest hex code or decimal ID.")
@click.option("--search", default=None, help="Find first quest matching title substring.")
@click.pass_obj
def cmd_ftbq_quest(cfg: CliContext, quest_id: str | None, search: str | None) -> None:
    _run_tool(cfg, "ftbquests_get_quest", {"quest_id": quest_id, "search": search})


@grp_ftbquests.command("open")
@click.option("--id", "quest_id", default=None, help="Optional quest ID to jump to.")
@click.pass_obj
def cmd_ftbq_open(cfg: CliContext, quest_id: str | None) -> None:
    _run_tool(cfg, "ftbquests_open_quest", {"quest_id": quest_id})


@grp_ftbquests.command("claim")
@click.option("--id", "quest_id", default=None, help="Optional quest ID (omit to claim all ready rewards).")
@click.pass_obj
def cmd_ftbq_claim(cfg: CliContext, quest_id: str | None) -> None:
    _run_tool(cfg, "ftbquests_claim_rewards", {"quest_id": quest_id})


@main.group("ae2")
def grp_ae2() -> None:
    """[Applied Energistics 2] ME network, storage, craftables, CPUs, crafting planning & submission."""


@grp_ae2.command("summary")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--scan-radius", type=int, default=16, show_default=True)
@click.pass_obj
def cmd_ae2_summary(cfg: CliContext, x: int | None, y: int | None, z: int | None, scan_radius: int) -> None:
    _run_tool(cfg, "ae2_get_network_summary", {"x": x, "y": y, "z": z, "scan_radius": scan_radius})


@grp_ae2.command("storage")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--search", default=None)
@click.option("--craftable-only", is_flag=True)
@click.option("--limit", type=int, default=100, show_default=True)
@click.pass_obj
def cmd_ae2_storage(
    cfg: CliContext,
    x: int | None,
    y: int | None,
    z: int | None,
    search: str | None,
    craftable_only: bool,
    limit: int,
) -> None:
    _run_tool(
        cfg,
        "ae2_list_storage",
        {"x": x, "y": y, "z": z, "search": search, "craftable_only": craftable_only, "limit": limit},
    )


@grp_ae2.command("craftables")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--search", default=None)
@click.option("--no-patterns", is_flag=True)
@click.option("--limit", type=int, default=50, show_default=True)
@click.pass_obj
def cmd_ae2_craftables(
    cfg: CliContext,
    x: int | None,
    y: int | None,
    z: int | None,
    search: str | None,
    no_patterns: bool,
    limit: int,
) -> None:
    _run_tool(
        cfg,
        "ae2_list_craftables",
        {"x": x, "y": y, "z": z, "search": search, "include_patterns": not no_patterns, "limit": limit},
    )


@grp_ae2.command("cpus")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_cpus(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    _run_tool(cfg, "ae2_get_crafting_cpus", {"x": x, "y": y, "z": z})


@grp_ae2.command("planners")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_planners(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """List available AE2 crafting planners (Vanilla AE2, Thunderbolt/闪电科技, OmniSequence/万象构序, NeoECO)."""
    _run_tool(cfg, "ae2_list_planners", {"x": x, "y": y, "z": z})


@grp_ae2.command("plan")
@click.option("--target", default=None, help="Target item/fluid ID or display name.")
@click.option("--amount", type=int, default=1, show_default=True)
@click.option(
    "--planner",
    default="auto",
    show_default=True,
    help="Planner backend: auto, ae2/vanilla, ae2lt/thunderbolt/thunderbolt:v2/thunderbolt:cp_sat, omnisequence, neoeco.",
)
@click.option("--strategy", type=click.Choice(["REPORT_MISSING_ITEMS", "CRAFT_LESS"]), default="REPORT_MISSING_ITEMS", show_default=True)
@click.option("--cycle-planning/--no-cycle-planning", default=None, help="NeoECO option: enable/disable cyclic recipe planning.")
@click.option("--ignore-substitutions/--no-ignore-substitutions", default=None, help="NeoECO option: enable/disable lite crafting (ignore substitutions).")
@click.option("--from-open-screen", is_flag=True, help="Read open CraftConfirmMenu plan instead of simulating.")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--timeout-ms", type=int, default=15000, show_default=True)
@click.pass_obj
def cmd_ae2_plan(
    cfg: CliContext,
    target: str | None,
    amount: int,
    planner: str,
    strategy: str,
    cycle_planning: bool | None,
    ignore_substitutions: bool | None,
    from_open_screen: bool,
    x: int | None,
    y: int | None,
    z: int | None,
    timeout_ms: int,
) -> None:
    """Simulate an AE2 crafting plan with selectable planner backend and cache plan_id for execution."""
    _run_tool(
        cfg,
        "ae2_plan_crafting",
        {
            "target": target,
            "amount": amount,
            "planner": planner,
            "strategy": strategy,
            "cycle_planning": cycle_planning,
            "ignore_substitutions": ignore_substitutions,
            "from_open_screen": from_open_screen,
            "x": x,
            "y": y,
            "z": z,
            "timeout_ms": timeout_ms,
        },
    )


@grp_ae2.command("submit")
@click.option(
    "--action",
    type=click.Choice(["submit", "execute_plan", "start_open_plan", "cancel_cpu", "cancel_all"]),
    default="submit",
    show_default=True,
)
@click.option("--plan-id", default=None, help="Cached plan_id from `mcmcp ae2 plan` (for --action execute_plan).")
@click.option("--target", default=None)
@click.option("--amount", type=int, default=1, show_default=True)
@click.option(
    "--planner",
    default="auto",
    show_default=True,
    help="Planner backend for submit: auto, ae2/vanilla, ae2lt/thunderbolt/thunderbolt:v2/thunderbolt:cp_sat, omnisequence, neoeco.",
)
@click.option("--strategy", type=click.Choice(["REPORT_MISSING_ITEMS", "CRAFT_LESS"]), default="REPORT_MISSING_ITEMS", show_default=True)
@click.option("--cycle-planning/--no-cycle-planning", default=None, help="NeoECO option: enable/disable cyclic recipe planning.")
@click.option("--ignore-substitutions/--no-ignore-substitutions", default=None, help="NeoECO option: enable/disable lite crafting.")
@click.option("--cpu-name", default=None)
@click.option("--cpu-index", type=int, default=None)
@click.option("--allow-missing", is_flag=True)
@click.option("--timeout-ms", type=int, default=15000, show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_submit(
    cfg: CliContext,
    action: str,
    plan_id: str | None,
    target: str | None,
    amount: int,
    planner: str,
    strategy: str,
    cycle_planning: bool | None,
    ignore_substitutions: bool | None,
    cpu_name: str | None,
    cpu_index: int | None,
    allow_missing: bool,
    timeout_ms: int,
    x: int | None,
    y: int | None,
    z: int | None,
) -> None:
    """Submit a crafting job, execute a cached plan_id, start an open CraftConfirmMenu, or cancel busy CPUs."""
    _run_tool(
        cfg,
        "ae2_submit_crafting",
        {
            "action": action,
            "plan_id": plan_id,
            "target": target,
            "amount": amount,
            "planner": planner,
            "strategy": strategy,
            "cycle_planning": cycle_planning,
            "ignore_substitutions": ignore_substitutions,
            "cpu_name": cpu_name,
            "cpu_index": cpu_index,
            "allow_missing": allow_missing,
            "timeout_ms": timeout_ms,
            "x": x,
            "y": y,
            "z": z,
        },
    )


@grp_ae2.command("execute")
@click.option("--plan-id", required=True, help="Cached plan_id returned by `mcmcp ae2 plan`.")
@click.option("--cpu-name", default=None)
@click.option("--cpu-index", type=int, default=None)
@click.option("--allow-missing", is_flag=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_execute(
    cfg: CliContext,
    plan_id: str,
    cpu_name: str | None,
    cpu_index: int | None,
    allow_missing: bool,
    x: int | None,
    y: int | None,
    z: int | None,
) -> None:
    """Execute a previously simulated AE2 plan directly by its cached plan_id."""
    _run_tool(
        cfg,
        "ae2_submit_crafting",
        {
            "action": "execute_plan",
            "plan_id": plan_id,
            "cpu_name": cpu_name,
            "cpu_index": cpu_index,
            "allow_missing": allow_missing,
            "x": x,
            "y": y,
            "z": z,
        },
    )


@grp_ae2.command("stall")
@click.option("--cpu-name", default=None, help="Specific Crafting CPU name to analyze (omit for all busy CPUs).")
@click.option("--cpu-index", type=int, default=None, help="Specific 0-based CPU index to analyze.")
@click.option("--no-inspect-machines", is_flag=True, help="Skip inspecting adjacent machines next to stuck pattern providers.")
@click.option("--max-tasks-per-cpu", type=int, default=20, show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_stall(
    cfg: CliContext,
    cpu_name: str | None,
    cpu_index: int | None,
    no_inspect_machines: bool,
    max_tasks_per_cpu: int,
    x: int | None,
    y: int | None,
    z: int | None,
) -> None:
    """Deep root-cause stall analyzer (卡壳分析) for stuck or slow AE2 crafting jobs."""
    _run_tool(
        cfg,
        "ae2_analyze_stall",
        {
            "cpu_name": cpu_name,
            "cpu_index": cpu_index,
            "inspect_machines": not no_inspect_machines,
            "max_tasks_per_cpu": max_tasks_per_cpu,
            "x": x,
            "y": y,
            "z": z,
        },
    )


@grp_ae2.command("patterns")
@click.option("--target", default=None, help="Optional target item/fluid ID or name to trace full recipe dependency DAG.")
@click.option("--search", default=None, help="Optional substring filter for patterns/conflicts.")
@click.option("--max-depth", type=int, default=12, show_default=True)
@click.option("--limit", type=int, default=50, show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_patterns(
    cfg: CliContext,
    target: str | None,
    search: str | None,
    max_depth: int,
    limit: int,
    x: int | None,
    y: int | None,
    z: int | None,
) -> None:
    """Analyze AE2 patterns & providers (样板分析): duplicates, cyclic loops, provider health, and target dependency tree."""
    _run_tool(
        cfg,
        "ae2_analyze_patterns",
        {
            "target": target,
            "search": search,
            "max_depth": max_depth,
            "limit": limit,
            "x": x,
            "y": y,
            "z": z,
        },
    )


@grp_ae2.command("eae-scan")
@click.option("--limit", type=int, default=100, show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_eae_scan(cfg: CliContext, limit: int, x: int | None, y: int | None, z: int | None) -> None:
    """[ExtendedAE / ExtendedAE Plus] Scan all EAE & EAEP nodes on the ME network."""
    _run_tool(cfg, "eae_scan_network", {"limit": limit, "x": x, "y": y, "z": z})


@grp_ae2.command("ae2lt-overview")
@click.option("--limit", type=int, default=100, show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_ae2lt_overview(cfg: CliContext, limit: int, x: int | None, y: int | None, z: int | None) -> None:
    """[AE2 Lightning Tech / 闪电科技] Overview of Thunderbolt planners, Tianshu Supercomputers & AE2LT nodes."""
    _run_tool(cfg, "ae2lt_network_overview", {"limit": limit, "x": x, "y": y, "z": z})


@grp_ae2.command("omni-overview")
@click.option("--limit", type=int, default=100, show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_omni_overview(cfg: CliContext, limit: int, x: int | None, y: int | None, z: int | None) -> None:
    """[OmniSequence / 万象构序] Overview of OmniComputationCore planning controller, virtual CPUs & Omni nodes."""
    _run_tool(cfg, "omni_network_overview", {"limit": limit, "x": x, "y": y, "z": z})


@grp_ae2.command("neoeco-overview")
@click.option("--limit", type=int, default=100, show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_ae2_neoeco_overview(cfg: CliContext, limit: int, x: int | None, y: int | None, z: int | None) -> None:
    """[NeoECO / 'neo eco'] Overview of ECO planner settings, Computation/Storage/Crafting multiblocks & nodes."""
    _run_tool(cfg, "neoeco_network_overview", {"limit": limit, "x": x, "y": y, "z": z})


@main.group("rs")
def grp_rs() -> None:
    """[Refined Storage] RS1 (1.20) & RS2 (1.21) network, storage, craftables, tasks & autocrafting."""


@grp_rs.command("summary")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--scan-radius", type=int, default=16, show_default=True)
@click.pass_obj
def cmd_rs_summary(cfg: CliContext, x: int | None, y: int | None, z: int | None, scan_radius: int) -> None:
    _run_tool(cfg, "rs_get_network_summary", {"x": x, "y": y, "z": z, "scan_radius": scan_radius})


@grp_rs.command("storage")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--search", default=None)
@click.option("--limit", type=int, default=100, show_default=True)
@click.pass_obj
def cmd_rs_storage(cfg: CliContext, x: int | None, y: int | None, z: int | None, search: str | None, limit: int) -> None:
    _run_tool(cfg, "rs_list_storage", {"x": x, "y": y, "z": z, "search": search, "limit": limit})


@grp_rs.command("craftables")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--search", default=None)
@click.option("--limit", type=int, default=50, show_default=True)
@click.pass_obj
def cmd_rs_craftables(cfg: CliContext, x: int | None, y: int | None, z: int | None, search: str | None, limit: int) -> None:
    _run_tool(cfg, "rs_list_craftables", {"x": x, "y": y, "z": z, "search": search, "limit": limit})


@grp_rs.command("tasks")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_rs_tasks(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    _run_tool(cfg, "rs_get_crafting_tasks", {"x": x, "y": y, "z": z})


@grp_rs.command("submit")
@click.option("--action", type=click.Choice(["submit", "cancel"]), default="submit", show_default=True)
@click.option("--target", default=None, help="Target item/fluid ID or display name.")
@click.option("--amount", type=int, default=1, show_default=True)
@click.option("--task-id", default=None, help="UUID of crafting task to cancel.")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_rs_submit(
    cfg: CliContext,
    action: str,
    target: str | None,
    amount: int,
    task_id: str | None,
    x: int | None,
    y: int | None,
    z: int | None,
) -> None:
    _run_tool(
        cfg,
        "rs_submit_crafting",
        {"action": action, "target": target, "amount": amount, "task_id": task_id, "x": x, "y": y, "z": z},
    )


@main.group("curios")
def grp_curios() -> None:
    """[Curios / Trinkets] Inspect equipped accessory slots."""


@grp_curios.command("equipped")
@click.option("--include-empty", is_flag=True)
@click.pass_obj
def cmd_curios_equipped(cfg: CliContext, include_empty: bool) -> None:
    _run_tool(cfg, "curios_get_equipped", {"include_empty": include_empty})


@main.group("jei")
def grp_jei() -> None:
    """[JEI] Inspect or filter JEI overlay state."""


@grp_jei.command("state")
@click.option("--set-filter", "set_filter_text", default=None, help="Update JEI search filter text.")
@click.pass_obj
def cmd_jei_state(cfg: CliContext, set_filter_text: str | None) -> None:
    _run_tool(cfg, "jei_get_state", {"set_filter_text": set_filter_text})


@main.group("useless")
def grp_useless() -> None:
    """[Useless Mod / 无用之物] Machines and 造化杖 (EndlessBeafItem) wand inspection, configuration & actions."""


@grp_useless.command("machine")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_useless_machine(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """Inspect a Useless Mod machine (Alloy Furnace, Ore Generator, Thermostat, Creator Doll)."""
    _run_tool(cfg, "useless_inspect_machine", {"x": x, "y": y, "z": z})


@grp_useless.command("wand-inspect")
@click.option("--slot", default="auto", show_default=True, help="auto, mainhand, offhand, or slot index 0..35.")
@click.pass_obj
def cmd_useless_wand_inspect(cfg: CliContext, slot: str) -> None:
    """Inspect a carried Useless Mod wand/staff (造化杖 / EndlessBeafItem & WondrousStaffItem)."""
    _run_tool(cfg, "useless_wand_inspect", {"slot": slot})


@grp_useless.command("wand-config")
@click.option("--slot", default="auto", show_default=True)
@click.option("--mode", default=None, help="Single boolean mode name (e.g. time_acceleration, magnet, teleport, kill_aura).")
@click.option("--enabled/--disabled", "enabled", default=None, help="Enable or disable single --mode.")
@click.option("--modes", "raw_modes", default=None, help='Batch JSON object of mode toggles, e.g. \'{"magnet": true}\'.')
@click.option("--enchant", "enchant_mode", type=click.Choice(["silk_touch", "fortune"]), default=None)
@click.option(
    "--tool-type",
    "tool_type_mode",
    type=click.Choice(["none_mode", "wrench_mode", "screwdriver_mode", "mallet_mode", "crowbar_mode", "hammer_mode", "omnitool_mode"]),
    default=None,
)
@click.option(
    "--wand-core",
    "construction_wand_core",
    type=click.Choice(["default", "angel", "destruction"]),
    default=None,
)
@click.pass_obj
def cmd_useless_wand_config(
    cfg: CliContext,
    slot: str,
    mode: str | None,
    enabled: bool | None,
    raw_modes: str | None,
    enchant_mode: str | None,
    tool_type_mode: str | None,
    construction_wand_core: str | None,
) -> None:
    """Configure modes on a carried Useless Mod wand/staff."""
    args: dict[str, Any] = {
        "slot": slot,
        "mode": mode,
        "enabled": enabled,
        "enchant_mode": enchant_mode,
        "tool_type_mode": tool_type_mode,
        "construction_wand_core": construction_wand_core,
    }
    if raw_modes is not None:
        try:
            parsed = json.loads(raw_modes)
        except json.JSONDecodeError as e:
            emit_error("INVALID_ARGS", f"Invalid JSON for --modes: {e}", as_json=cfg.json_errors)
            handle_exit(3)
        if not isinstance(parsed, dict):
            emit_error("INVALID_ARGS", "--modes must be a JSON object.", as_json=cfg.json_errors)
            handle_exit(3)
        args["modes"] = parsed
    _run_tool(cfg, "useless_wand_configure", args)


@grp_useless.command("wand-action")
@click.argument(
    "action",
    type=click.Choice(["teleport", "summon_lightning", "kill_aura_pulse", "refresh_enchantments", "use_on_block", "use_on_entity"]),
)
@click.option("--slot", default="auto", show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--face", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default="up", show_default=True)
@click.option("--entity-id", type=int, default=None)
@click.option("--sneak", is_flag=True)
@click.pass_obj
def cmd_useless_wand_action(
    cfg: CliContext,
    action: str,
    slot: str,
    x: int | None,
    y: int | None,
    z: int | None,
    face: str,
    entity_id: int | None,
    sneak: bool,
) -> None:
    """Execute a Useless Mod wand/staff action (teleport, lightning, kill_aura_pulse, use_on_block/entity)."""
    _run_tool(
        cfg,
        "useless_wand_action",
        {
            "action": action,
            "slot": slot,
            "x": x,
            "y": y,
            "z": z,
            "face": face,
            "entity_id": entity_id,
            "sneak": sneak,
        },
    )


@main.group("stretcher")
def grp_stretcher() -> None:
    """[Useless Stretcher / 无用担架] Machines and extended WondrousStaffItem inspection, configuration & actions."""


@grp_stretcher.command("machine")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_stretcher_machine(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """Inspect a Useless Stretcher block entity (Omniversal Myriad, TwoI Doll Display)."""
    _run_tool(cfg, "stretcher_inspect_machine", {"x": x, "y": y, "z": z})


@grp_stretcher.command("staff-inspect")
@click.option("--slot", default="auto", show_default=True)
@click.option("--no-range-fields", is_flag=True, help="Exclude active RangeAccelerationSavedData fields.")
@click.pass_obj
def cmd_stretcher_staff_inspect(cfg: CliContext, slot: str, no_range_fields: bool) -> None:
    """Inspect a carried Useless Stretcher extended staff (WondrousStaffItem) and active range fields."""
    _run_tool(cfg, "stretcher_staff_inspect", {"slot": slot, "include_range_fields": not no_range_fields})


@grp_stretcher.command("staff-config")
@click.argument("kv_pairs", nargs=-1)
@click.option("--slot", default="auto", show_default=True)
@click.option("--time-acceleration/--no-time-acceleration", default=None)
@click.option("--speed", type=int, default=None, help="Acceleration gear (0, 2, 4, 8, 16, 32, 64, 128, 256...).")
@click.option("--mode", type=click.Choice(["normal", "permanent", "permanent_no_throttle"]), default=None)
@click.option("--phase/--no-phase", "phase_enabled", default=None)
@click.option("--radiation-protection/--no-radiation-protection", default=None)
@click.option("--fluid-collect/--no-fluid-collect", "fluid_collect_enabled", default=None)
@click.option("--fluid-radius", type=int, default=None)
@click.option("--fluid-rate", type=int, default=None)
@click.option("--args", "raw_args", default=None, help="Additional JSON object arguments for stretcher_staff_configure.")
@click.pass_obj
def cmd_stretcher_staff_config(
    cfg: CliContext,
    kv_pairs: tuple[str, ...],
    slot: str,
    time_acceleration: bool | None,
    speed: int | None,
    mode: str | None,
    phase_enabled: bool | None,
    radiation_protection: bool | None,
    fluid_collect_enabled: bool | None,
    fluid_radius: int | None,
    fluid_rate: int | None,
    raw_args: str | None,
) -> None:
    """Configure a carried Useless Stretcher extended staff (options + optional key=value pairs)."""
    parsed = parse_kv_args(kv_pairs, raw_args)
    parsed.setdefault("slot", slot)
    for k, v in [
        ("time_acceleration", time_acceleration),
        ("speed", speed),
        ("mode", mode),
        ("phase_enabled", phase_enabled),
        ("radiation_protection", radiation_protection),
        ("fluid_collect_enabled", fluid_collect_enabled),
        ("fluid_radius", fluid_radius),
        ("fluid_rate", fluid_rate),
    ]:
        if v is not None:
            parsed[k] = v
    _run_tool(cfg, "stretcher_staff_configure", parsed)


@grp_stretcher.command("staff-action")
@click.argument(
    "action",
    type=click.Choice(
        [
            "accelerate_block",
            "accelerate_entity",
            "accelerate_time",
            "fluid_collect_tick",
            "mark_apotheosis_table",
            "set_apotheosis_tier",
            "list_range_fields",
            "toggle_range_field",
            "rename_range_field",
        ]
    ),
)
@click.option("--slot", default="auto", show_default=True)
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.option("--entity-id", type=int, default=None)
@click.option("--speed", type=int, default=None)
@click.option("--field-id", default=None)
@click.option("--enabled/--disabled", "enabled", default=None)
@click.option("--name", default=None)
@click.pass_obj
def cmd_stretcher_staff_action(
    cfg: CliContext,
    action: str,
    slot: str,
    x: int | None,
    y: int | None,
    z: int | None,
    entity_id: int | None,
    speed: int | None,
    field_id: str | None,
    enabled: bool | None,
    name: str | None,
) -> None:
    """Execute a Useless Stretcher extended staff action (accelerate block/entity/time, fluid drain, apotheosis, range fields)."""
    _run_tool(
        cfg,
        "stretcher_staff_action",
        {
            "action": action,
            "slot": slot,
            "x": x,
            "y": y,
            "z": z,
            "entity_id": entity_id,
            "speed": speed,
            "field_id": field_id,
            "enabled": enabled,
            "name": name,
        },
    )


if __name__ == "__main__":
    main()
