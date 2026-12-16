"""Click CLI for MC MCP Bridge — auto-discovering, stateless, 1:1 aligned with all MCP tools."""

from __future__ import annotations

import json
import tempfile
from dataclasses import dataclass
from pathlib import Path
from typing import Any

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
    """Auto-discovering CLI for MC MCP Bridge (Minecraft 1.20.x & 1.21.x, Fabric/Forge/NeoForge/Quilt)."""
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
    """[Pipez] Inspect Pipez pipe types, extracting/disconnected sides, upgrades, filters, and connections."""
    _run_tool(cfg, "pipez_get_pipe_info", {"x": x, "y": y, "z": z})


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
    """[Modern Industrialization] Inspect MI machine EU/tier, recipe progress & overclock efficiency, multiblock shape."""
    _run_tool(cfg, "mi_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("if")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_if(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Industrial Foregoing] Inspect FE, Titanium fluid tanks, work bars, installed addons, redstone & working range."""
    _run_tool(cfg, "if_get_machine_info", {"x": x, "y": y, "z": z})


@grp_machine.command("ars")
@click.option("-x", type=int, default=None)
@click.option("-y", type=int, default=None)
@click.option("-z", type=int, default=None)
@click.pass_obj
def cmd_machine_ars(cfg: CliContext, x: int | None, y: int | None, z: int | None) -> None:
    """[Ars Nouveau] Inspect Source Jar, Sourcelink, Relay links, Enchanting Apparatus, Imbuement Chamber."""
    _run_tool(cfg, "ars_get_block_info", {"x": x, "y": y, "z": z})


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
@click.option("--yaw", type=float, default=None)
@click.option("--pitch", type=float, default=None)
@click.option("-x", "--target-x", type=float, default=None)
@click.option("-y", "--target-y", type=float, default=None)
@click.option("-z", "--target-z", type=float, default=None)
@click.pass_obj
def cmd_player_look(
    cfg: CliContext,
    yaw: float | None,
    pitch: float | None,
    target_x: float | None,
    target_y: float | None,
    target_z: float | None,
) -> None:
    """Look in a (yaw, pitch) direction or aim at world coordinates (x, y, z)."""
    _run_tool(
        cfg,
        "mc_player_look",
        {"yaw": yaw, "pitch": pitch, "target_x": target_x, "target_y": target_y, "target_z": target_z},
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
@click.option("--face", type=click.Choice(["up", "down", "north", "south", "east", "west"]), default="up", show_default=True)
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.option("--no-look", is_flag=True, help="Do not rotate camera toward block first.")
@click.pass_obj
def cmd_player_interact_block(cfg: CliContext, x: int, y: int, z: int, face: str, hand: str, no_look: bool) -> None:
    """Right-click a block at (x, y, z) to open its GUI, press buttons, or place blocks."""
    _run_tool(cfg, "mc_interact_block", {"x": x, "y": y, "z": z, "face": face, "hand": hand, "look_at": not no_look})


@grp_player.command("interact-entity")
@click.argument("entity_id", type=int)
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.pass_obj
def cmd_player_interact_entity(cfg: CliContext, entity_id: int, hand: str) -> None:
    """Right-click an entity by entity_id."""
    _run_tool(cfg, "mc_interact_entity", {"entity_id": entity_id, "hand": hand})


@grp_player.command("use")
@click.option("--hand", type=click.Choice(["main", "off"]), default="main", show_default=True)
@click.pass_obj
def cmd_player_use(cfg: CliContext, hand: str) -> None:
    """Right-click / use held item in air."""
    _run_tool(cfg, "mc_use_item", {"hand": hand})


@grp_player.command("attack")
@click.option("--entity-id", type=int, default=None, help="Specific entity ID (omit to attack crosshair target).")
@click.pass_obj
def cmd_player_attack(cfg: CliContext, entity_id: int | None) -> None:
    """Left-click / attack targeted entity or block."""
    _run_tool(cfg, "mc_attack", {"entity_id": entity_id})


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
@click.pass_obj
def cmd_run(cfg: CliContext, command: str) -> None:
    """Execute a Minecraft slash command."""
    _run_tool(cfg, "mc_execute_command", {"command": command})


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
@click.option("--text", "widget_text", default=None, help="Case-insensitive substring matching widget text/id.")
@click.option("--button", type=int, default=0, show_default=True, help="0=left, 1=right, 2=middle.")
@click.option("--double", "double_click", is_flag=True, help="Double click.")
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
) -> None:
    """Click inside the open GUI like a human (syncs real mouse cursor)."""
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
@click.pass_obj
def cmd_ui_scroll(cfg: CliContext, x: float | None, y: float | None, delta_x: float, delta_y: float) -> None:
    """Scroll mouse wheel inside the open UI."""
    _run_tool(cfg, "mc_ui_scroll", {"x": x, "y": y, "delta_x": delta_x, "delta_y": delta_y})


@grp_ui.command("close")
@click.pass_obj
def cmd_ui_close(cfg: CliContext) -> None:
    """Close the currently open UI screen or container."""
    _run_tool(cfg, "mc_ui_close")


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


if __name__ == "__main__":
    main()
