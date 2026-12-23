**MC MCP** lets an external AI assistant read live data from Minecraft Java Edition and control your character. The mod adds a local connection to your running game through the Model Context Protocol (MCP). You ask questions in the assistant's app, outside Minecraft. You can also use the `mcmcp` command-line tool without AI.

Before a mining trip, open a chest and ask, *“Do I have a full stack of torches between this chest and my inventory?”* The assistant can check both inventories and give you an answer like *“You have 18 torches in your inventory and 31 in the chest. You need 15 more for a full stack.”*

## What you can do in a world

- **Plan a journey.** Ask for the coordinates of a nearby village or cherry grove before setting out. Biome and structure searches require a single-player world or access to the bridge on the server.
- **Troubleshoot a build.** If items aren't reaching a chest, point at the hopper and ask which way it faces. The assistant can read the block's state so you can check the connection without dismantling the build.
- **Move items and check the result.** On the Minecraft client, you can ask the assistant to move a stack from an open chest to your inventory and take a screenshot of the menu. It can also turn the camera, select a hotbar slot and use an item.

## Playing with a modpack

Each integration is optional and requires the matching mod.

- **Mekanism** — Point at a stalled machine and check its stored energy, tank contents and recipe progress to see whether it needs power or more input.
- **Applied Energistics 2** — Simulate crafting 16 logic processors on your ME network and see which ingredients are missing before you start the job.
- **FTB Quests** — Find quests you can start and completed quests with unclaimed rewards without opening every chapter.

## Getting started

1. Place the JAR for your Minecraft version and mod loader in the `mods` folder and launch the game or dedicated server.
2. In your assistant's MCP settings, add a Streamable HTTP connection. The default address is `http://127.0.0.1:25580/mcp`. For terminal use, install `mcmcp-cli` separately and run `mcmcp status`.
3. Enter a world, hold an item and ask your connected assistant, *“What am I holding?”* In a terminal, try `mcmcp item info --slot mainhand`.

## Access and permissions

The bridge listens on localhost by default with no token set. **Actions and commands are enabled by default.** Connected tools can read game data, edit mod settings and run Minecraft commands, including server console commands. Only connect tools you trust. Review `authToken`, `allowActions` and `allowCommands` in `config/mcmcp.json` before connecting.

Screenshots and menu controls require the Minecraft client. A connected assistant can receive screenshots and your list of installed mods when it requests them. Check how your assistant handles this data.
