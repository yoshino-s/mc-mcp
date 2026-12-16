package dev.mcmcp.core.integrations;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcmcp.core.bridge.GameBridge;
import dev.mcmcp.core.config.McpBridgeConfig;
import dev.mcmcp.core.mcp.McpTool;
import dev.mcmcp.core.mcp.McpToolRegistry;
import dev.mcmcp.core.mcp.McpToolResult;
import dev.mcmcp.core.util.JsonHelper;
import dev.mcmcp.core.util.ReflectUtil;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Conditional FTB Quests integration.
 * Automatically enabled only when the 'ftbquests' mod is present.
 * Compatible with FTB Quests across MC 1.20.x and 1.21.x (Fabric, Forge, NeoForge).
 */
public class FtbQuestsIntegration implements ModIntegration {

    private static final String API_CLASS = "dev.ftb.mods.ftbquests.api.FTBQuestsAPI";
    private static final String CLIENT_FILE_CLASS = "dev.ftb.mods.ftbquests.client.ClientQuestFile";
    private static final String SERVER_FILE_CLASS = "dev.ftb.mods.ftbquests.quest.ServerQuestFile";

    @Override
    public String id() {
        return "ftbquests";
    }

    @Override
    public String displayName() {
        return "FTB Quests";
    }

    @Override
    public List<String> requiredModIds() {
        return List.of("ftbquests");
    }

    @Override
    public boolean isAvailable(GameBridge bridge) {
        return bridge.isModLoaded("ftbquests")
                && (ReflectUtil.hasClass(API_CLASS) || ReflectUtil.hasClass(CLIENT_FILE_CLASS));
    }

    @Override
    public List<String> registerTools(McpToolRegistry registry, GameBridge bridge, McpBridgeConfig config) {
        List<String> names = new ArrayList<>();

        registry.register(new McpTool(
                "ftbquests_list_chapters",
                "[FTB Quests] List all quest chapter groups and chapters with quest counts and current team completion progress.",
                "ftbquests",
                JsonHelper.objectSchema()
                        .boolProp("include_hidden", "Include hidden/invisible chapters (default false)")
                        .build(),
                args -> McpToolResult.json(bridge.runOnMainThread(() ->
                        listChapters(bridge, JsonHelper.getBoolean(args, "include_hidden", false))))
        ));
        names.add("ftbquests_list_chapters");

        registry.register(new McpTool(
                "ftbquests_list_quests",
                "[FTB Quests] List quests with progress, lock/completion state, and unclaimed reward flags. Filterable by chapter_id, search text, or status.",
                "ftbquests",
                JsonHelper.objectSchema()
                        .stringProp("chapter_id", "Optional chapter hex code ID (e.g. '1A2B3C4D') or decimal ID")
                        .stringProp("search", "Optional case-insensitive substring matching quest title or subtitle")
                        .enumProp("status", "Filter by status (default 'all')",
                                List.of("all", "completed", "in_progress", "available", "locked", "unclaimed_rewards"), false)
                        .intProp("limit", "Maximum quests to return (default 100)")
                        .build(),
                args -> McpToolResult.json(bridge.runOnMainThread(() ->
                        listQuests(
                                bridge,
                                JsonHelper.getString(args, "chapter_id", null),
                                JsonHelper.getString(args, "search", null),
                                JsonHelper.getString(args, "status", "all"),
                                Math.max(1, Math.min(JsonHelper.getInt(args, "limit", 100), 500)))))
        ));
        names.add("ftbquests_list_quests");

        registry.register(new McpTool(
                "ftbquests_get_quest",
                "[FTB Quests] Get detailed info for a specific quest (description, dependencies, tasks with progress & items, rewards with claimed/ready state).",
                "ftbquests",
                JsonHelper.objectSchema()
                        .stringProp("quest_id", "Quest hex code ID (e.g. '7F0A1B2C') or decimal ID")
                        .stringProp("search", "Alternative: find first quest matching this title substring")
                        .build(),
                args -> McpToolResult.json(bridge.runOnMainThread(() ->
                        getQuestDetail(
                                bridge,
                                JsonHelper.getString(args, "quest_id", null),
                                JsonHelper.getString(args, "search", null))))
        ));
        names.add("ftbquests_get_quest");

        registry.register(new McpTool(
                "ftbquests_open_quest",
                "[FTB Quests] Open the FTB Quests GUI book on the client, optionally jumping directly to a specific quest_id.",
                "ftbquests",
                JsonHelper.objectSchema()
                        .stringProp("quest_id", "Optional quest hex code ID or decimal ID to jump to")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.runOnMainThread(() ->
                            openQuestGui(bridge, JsonHelper.getString(args, "quest_id", null))));
                }
        ));
        names.add("ftbquests_open_quest");

        registry.register(new McpTool(
                "ftbquests_claim_rewards",
                "[FTB Quests] Claim ready unclaimed rewards for a specific quest_id (or all completed quests if omitted). Requires integrated or local server.",
                "ftbquests",
                JsonHelper.objectSchema()
                        .stringProp("quest_id", "Optional quest hex code ID or decimal ID; if omitted claims all ready rewards")
                        .build(),
                args -> {
                    if (!config.allowActions) return McpToolResult.error("Actions are disabled in mcmcp.json");
                    return McpToolResult.json(bridge.runOnServerThread(() ->
                            claimRewards(bridge, JsonHelper.getString(args, "quest_id", null))));
                }
        ));
        names.add("ftbquests_claim_rewards");

        return names;
    }

    private record QuestContext(Object questFile, Object teamData, UUID playerUuid, String side) {}

    private QuestContext resolveContext(GameBridge bridge, boolean preferServer) {
        if (preferServer && bridge.hasIntegratedOrDedicatedServer()) {
            Object serverFile = ReflectUtil.getStaticField(SERVER_FILE_CLASS, "INSTANCE");
            if (serverFile == null) {
                Object api = ReflectUtil.invokeStatic(API_CLASS, "api");
                if (api != null) serverFile = ReflectUtil.invoke(api, "getQuestFile", false);
            }
            Object serverPlayer = bridge.getServerPlayerObject();
            if (serverFile != null && serverPlayer != null) {
                Object td = ReflectUtil.invoke(serverFile, "getOrCreateTeamData", serverPlayer);
                UUID uuid = (UUID) ReflectUtil.invoke(serverPlayer, "getUUID");
                return new QuestContext(serverFile, td, uuid, "server");
            }
        }

        // Client-side quest file (works in both singleplayer AND multiplayer!)
        Object clientFile = ReflectUtil.getStaticField(CLIENT_FILE_CLASS, "INSTANCE");
        if (clientFile == null) {
            clientFile = ReflectUtil.invokeStatic(CLIENT_FILE_CLASS, "getInstance");
        }
        if (clientFile == null) {
            Object api = ReflectUtil.invokeStatic(API_CLASS, "api");
            if (api != null) clientFile = ReflectUtil.invoke(api, "getQuestFile", true);
        }
        if (clientFile != null) {
            Object td = ReflectUtil.getField(clientFile, "selfTeamData");
            Object clientPlayer = bridge.getClientPlayerObject();
            if (td == null && clientPlayer != null) {
                td = ReflectUtil.invoke(clientFile, "getOrCreateTeamData", clientPlayer);
            }
            UUID uuid = clientPlayer != null ? (UUID) ReflectUtil.invoke(clientPlayer, "getUUID") : null;
            return new QuestContext(clientFile, td, uuid, "client");
        }

        // Fallback to server file
        Object serverFile = ReflectUtil.getStaticField(SERVER_FILE_CLASS, "INSTANCE");
        Object serverPlayer = bridge.getServerPlayerObject();
        if (serverFile != null) {
            Object td = serverPlayer != null ? ReflectUtil.invoke(serverFile, "getOrCreateTeamData", serverPlayer) : null;
            UUID uuid = serverPlayer != null ? (UUID) ReflectUtil.invoke(serverPlayer, "getUUID") : null;
            return new QuestContext(serverFile, td, uuid, "server");
        }

        throw new IllegalStateException("FTB Quests QuestFile is not loaded yet (join a world first).");
    }

    private JsonObject listChapters(GameBridge bridge, boolean includeHidden) {
        QuestContext ctx = resolveContext(bridge, false);
        JsonObject out = new JsonObject();
        out.addProperty("side", ctx.side());
        if (ctx.teamData() != null) {
            out.addProperty("team_name", ReflectUtil.asString(ReflectUtil.invoke(ctx.teamData(), "getName")));
        }

        JsonArray groupsArr = new JsonArray();
        Object groupsObj = ReflectUtil.invoke(ctx.questFile(), "getChapterGroups");
        if (groupsObj instanceof Iterable<?> groups) {
            for (Object group : groups) {
                JsonObject gObj = new JsonObject();
                gObj.addProperty("id", getCodeString(group));
                gObj.addProperty("title", getTitleText(bridge, group));
                JsonArray chaptersArr = new JsonArray();
                Object chs = ReflectUtil.invoke(group, "getChapters");
                if (chs instanceof Iterable<?> chapters) {
                    for (Object ch : chapters) {
                        boolean visible = ctx.teamData() == null || ReflectUtil.asBoolean(ReflectUtil.invoke(ch, "isVisible", ctx.teamData()), true);
                        if (!includeHidden && !visible) continue;
                        chaptersArr.add(serializeChapterSummary(bridge, ch, ctx));
                    }
                }
                gObj.add("chapters", chaptersArr);
                groupsArr.add(gObj);
            }
        }
        out.add("chapter_groups", groupsArr);

        // Also flat list of all chapters for convenience
        JsonArray allCh = new JsonArray();
        Object chaptersObj = ReflectUtil.invoke(ctx.questFile(), "getAllChapters");
        if (chaptersObj instanceof Iterable<?> chapters) {
            for (Object ch : chapters) {
                boolean visible = ctx.teamData() == null || ReflectUtil.asBoolean(ReflectUtil.invoke(ch, "isVisible", ctx.teamData()), true);
                if (!includeHidden && !visible) continue;
                allCh.add(serializeChapterSummary(bridge, ch, ctx));
            }
        }
        out.addProperty("chapter_count", allCh.size());
        out.add("chapters", allCh);
        return out;
    }

    private JsonObject serializeChapterSummary(GameBridge bridge, Object ch, QuestContext ctx) {
        JsonObject cObj = new JsonObject();
        cObj.addProperty("id", getCodeString(ch));
        cObj.addProperty("title", getTitleText(bridge, ch));
        Object questsObj = ReflectUtil.invoke(ch, "getQuests");
        int total = 0;
        int completed = 0;
        if (questsObj instanceof Collection<?> qs) {
            total = qs.size();
            if (ctx.teamData() != null) {
                for (Object q : qs) {
                    if (ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isCompleted", q), false)) {
                        completed++;
                    }
                }
            }
        }
        cObj.addProperty("quest_count", total);
        cObj.addProperty("completed_count", completed);
        if (ctx.teamData() != null) {
            cObj.addProperty("progress_percent", ReflectUtil.asInt(ReflectUtil.invoke(ctx.teamData(), "getRelativeProgress", ch), 0));
            cObj.addProperty("visible", ReflectUtil.asBoolean(ReflectUtil.invoke(ch, "isVisible", ctx.teamData()), true));
            if (ctx.playerUuid() != null) {
                cObj.addProperty("has_unclaimed_rewards",
                        ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "hasUnclaimedRewards", ctx.playerUuid(), ch), false));
            }
        }
        return cObj;
    }

    private JsonObject listQuests(GameBridge bridge, String chapterIdStr, String search, String status, int limit) {
        QuestContext ctx = resolveContext(bridge, false);
        List<Object> chaptersToScan = new ArrayList<>();

        if (chapterIdStr != null && !chapterIdStr.isBlank()) {
            long cid = parseQuestId(chapterIdStr);
            Object ch = ReflectUtil.invoke(ctx.questFile(), "getChapter", cid);
            if (ch == null) {
                // Fallback match by title substring
                Object all = ReflectUtil.invoke(ctx.questFile(), "getAllChapters");
                if (all instanceof Iterable<?> it) {
                    String lc = chapterIdStr.toLowerCase();
                    for (Object c : it) {
                        if (getTitleText(bridge, c).toLowerCase().contains(lc)) {
                            chaptersToScan.add(c);
                        }
                    }
                }
            } else {
                chaptersToScan.add(ch);
            }
        } else {
            Object all = ReflectUtil.invoke(ctx.questFile(), "getAllChapters");
            if (all instanceof Iterable<?> it) {
                for (Object c : it) chaptersToScan.add(c);
            }
        }

        String searchLc = search != null && !search.isBlank() ? search.toLowerCase() : null;
        String statusLc = status != null ? status.toLowerCase() : "all";

        JsonArray arr = new JsonArray();
        int totalMatched = 0;

        for (Object ch : chaptersToScan) {
            String chId = getCodeString(ch);
            String chTitle = getTitleText(bridge, ch);
            Object questsObj = ReflectUtil.invoke(ch, "getQuests");
            if (!(questsObj instanceof Iterable<?> quests)) continue;

            for (Object q : quests) {
                String title = getTitleText(bridge, q);
                String subtitle = getSubtitleText(bridge, q);

                if (searchLc != null) {
                    boolean hit = title.toLowerCase().contains(searchLc)
                            || (subtitle != null && subtitle.toLowerCase().contains(searchLc))
                            || getCodeString(q).toLowerCase().contains(searchLc);
                    if (!hit) continue;
                }

                boolean completed = ctx.teamData() != null && ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isCompleted", q), false);
                boolean started = ctx.teamData() != null && ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isStarted", q), false);
                boolean canStart = ctx.teamData() != null && ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "canStartTasks", q), false);
                boolean unclaimed = ctx.teamData() != null && ctx.playerUuid() != null
                        && ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "hasUnclaimedRewards", ctx.playerUuid(), q), false);
                int progress = ctx.teamData() != null ? ReflectUtil.asInt(ReflectUtil.invoke(ctx.teamData(), "getRelativeProgress", q), 0) : 0;

                String derivedStatus = completed ? "completed"
                        : (started ? "in_progress" : (canStart ? "available" : "locked"));

                boolean keep = switch (statusLc) {
                    case "completed" -> completed;
                    case "in_progress" -> started && !completed;
                    case "available" -> canStart && !completed;
                    case "locked" -> !canStart && !completed;
                    case "unclaimed_rewards" -> unclaimed;
                    default -> true;
                };
                if (!keep) continue;

                totalMatched++;
                if (arr.size() < limit) {
                    JsonObject qObj = new JsonObject();
                    qObj.addProperty("id", getCodeString(q));
                    qObj.addProperty("chapter_id", chId);
                    qObj.addProperty("chapter_title", chTitle);
                    qObj.addProperty("title", title);
                    if (subtitle != null && !subtitle.isEmpty()) qObj.addProperty("subtitle", subtitle);
                    qObj.addProperty("status", derivedStatus);
                    qObj.addProperty("completed", completed);
                    qObj.addProperty("can_start", canStart);
                    qObj.addProperty("progress_percent", progress);
                    qObj.addProperty("has_unclaimed_rewards", unclaimed);
                    qObj.addProperty("x", ReflectUtil.asDouble(ReflectUtil.invoke(q, "getX"), 0));
                    qObj.addProperty("y", ReflectUtil.asDouble(ReflectUtil.invoke(q, "getY"), 0));
                    arr.add(qObj);
                }
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("total_matched", totalMatched);
        out.addProperty("returned", arr.size());
        out.add("quests", arr);
        return out;
    }

    private JsonObject getQuestDetail(GameBridge bridge, String questIdStr, String search) {
        QuestContext ctx = resolveContext(bridge, false);
        Object quest = findQuest(bridge, ctx, questIdStr, search);
        if (quest == null) {
            throw new IllegalArgumentException("Quest not found: " + (questIdStr != null ? questIdStr : search));
        }

        JsonObject out = new JsonObject();
        out.addProperty("id", getCodeString(quest));
        out.addProperty("numeric_id", ReflectUtil.asLong(ReflectUtil.invoke(quest, "getId"), 0));
        out.addProperty("title", getTitleText(bridge, quest));
        String subtitle = getSubtitleText(bridge, quest);
        if (subtitle != null && !subtitle.isEmpty()) out.addProperty("subtitle", subtitle);

        Object chapter = ReflectUtil.invoke(quest, "getChapter");
        if (chapter != null) {
            out.addProperty("chapter_id", getCodeString(chapter));
            out.addProperty("chapter_title", getTitleText(bridge, chapter));
        }

        out.addProperty("x", ReflectUtil.asDouble(ReflectUtil.invoke(quest, "getX"), 0));
        out.addProperty("y", ReflectUtil.asDouble(ReflectUtil.invoke(quest, "getY"), 0));
        out.addProperty("optional", ReflectUtil.asBoolean(ReflectUtil.invoke(quest, "isOptional"), false));
        out.addProperty("repeatable", ReflectUtil.asBoolean(ReflectUtil.invoke(quest, "canBeRepeated"), false));

        if (ctx.teamData() != null) {
            out.addProperty("completed", ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isCompleted", quest), false));
            out.addProperty("started", ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isStarted", quest), false));
            out.addProperty("can_start", ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "canStartTasks", quest), false));
            out.addProperty("progress_percent", ReflectUtil.asInt(ReflectUtil.invoke(ctx.teamData(), "getRelativeProgress", quest), 0));
            if (ctx.playerUuid() != null) {
                out.addProperty("has_unclaimed_rewards",
                        ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "hasUnclaimedRewards", ctx.playerUuid(), quest), false));
            }
        }

        // Description lines (handles both 1.20 Component list & 1.21 QuestDescriptionLine / raw description)
        JsonArray descArr = new JsonArray();
        Object rawDesc = ReflectUtil.invoke(quest, "getRawDescription");
        if (rawDesc instanceof Iterable<?> lines) {
            for (Object line : lines) {
                if (line != null) descArr.add(line.toString());
            }
        }
        if (descArr.isEmpty()) {
            Object parsedDesc = ReflectUtil.invoke(quest, "getDescription");
            if (parsedDesc instanceof Iterable<?> lines) {
                for (Object line : lines) {
                    if (line == null) continue;
                    String txt = bridge.extractTextFromComponent(line);
                    if (txt == null || txt.isBlank()) {
                        Object comp = ReflectUtil.invoke(line, "text");
                        txt = comp != null ? bridge.extractTextFromComponent(comp) : line.toString();
                    }
                    if (txt != null) descArr.add(txt);
                }
            }
        }
        out.add("description", descArr);

        // Dependencies
        JsonArray depsArr = new JsonArray();
        Object depStream = ReflectUtil.invoke(quest, "streamDependencies");
        if (depStream instanceof java.util.stream.Stream<?> stream) {
            stream.forEach(dep -> {
                JsonObject dObj = new JsonObject();
                dObj.addProperty("id", getCodeString(dep));
                dObj.addProperty("title", getTitleText(bridge, dep));
                if (ctx.teamData() != null) {
                    dObj.addProperty("completed", ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isCompleted", dep), false));
                }
                depsArr.add(dObj);
            });
        }
        out.add("dependencies", depsArr);

        // Tasks
        JsonArray tasksArr = new JsonArray();
        Object tasksObj = ReflectUtil.invoke(quest, "getTasksAsList");
        if (tasksObj == null) tasksObj = ReflectUtil.invoke(quest, "getTasks");
        if (tasksObj instanceof Iterable<?> tasks) {
            for (Object task : tasks) {
                JsonObject tObj = new JsonObject();
                tObj.addProperty("id", getCodeString(task));
                tObj.addProperty("type", task.getClass().getSimpleName());
                tObj.addProperty("title", getTitleText(bridge, task));
                long maxProg = ReflectUtil.asLong(ReflectUtil.invoke(task, "getMaxProgress"), 1);
                tObj.addProperty("max_progress", maxProg);
                if (ctx.teamData() != null) {
                    long curProg = ReflectUtil.asLong(ReflectUtil.invoke(ctx.teamData(), "getProgress", task), 0);
                    tObj.addProperty("progress", curProg);
                    tObj.addProperty("completed", ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isCompleted", task), false));
                }
                tObj.addProperty("consumes_resources", ReflectUtil.asBoolean(ReflectUtil.invoke(task, "consumesResources"), false));
                Object itemStack = ReflectUtil.invoke(task, "getItemStack");
                if (itemStack != null) {
                    tObj.add("item", bridge.serializeItemStackObject(itemStack));
                }
                tasksArr.add(tObj);
            }
        }
        out.add("tasks", tasksArr);

        // Rewards
        JsonArray rewardsArr = new JsonArray();
        Object rewardsObj = ReflectUtil.invoke(quest, "getRewards");
        if (rewardsObj instanceof Iterable<?> rewards) {
            for (Object reward : rewards) {
                JsonObject rObj = new JsonObject();
                rObj.addProperty("id", getCodeString(reward));
                rObj.addProperty("type", reward.getClass().getSimpleName());
                rObj.addProperty("title", getTitleText(bridge, reward));
                rObj.addProperty("team_reward", ReflectUtil.asBoolean(ReflectUtil.invoke(reward, "isTeamReward"), false));
                if (ctx.teamData() != null && ctx.playerUuid() != null) {
                    rObj.addProperty("claimed", ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isRewardClaimed", ctx.playerUuid(), reward), false));
                    rObj.addProperty("ready_to_claim", ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isRewardReadyToClaim", ctx.playerUuid(), reward), false));
                }
                Object itemStack = ReflectUtil.invoke(reward, "getItem");
                if (itemStack == null) itemStack = ReflectUtil.getField(reward, "item");
                if (itemStack != null) {
                    rObj.add("item", bridge.serializeItemStackObject(itemStack));
                }
                rewardsArr.add(rObj);
            }
        }
        out.add("rewards", rewardsArr);

        return out;
    }

    private JsonObject openQuestGui(GameBridge bridge, String questIdStr) {
        if (!bridge.isClient()) {
            throw new IllegalStateException("ftbquests_open_quest requires a Minecraft client.");
        }
        JsonObject out = new JsonObject();
        if (questIdStr != null && !questIdStr.isBlank()) {
            long id = parseQuestId(questIdStr);
            ReflectUtil.invokeStatic(CLIENT_FILE_CLASS, "openBookToQuestObject", id);
            out.addProperty("opened", true);
            out.addProperty("quest_id", questIdStr);
        } else {
            ReflectUtil.invokeStatic(CLIENT_FILE_CLASS, "openGui");
            out.addProperty("opened", true);
        }
        return out;
    }

    private JsonObject claimRewards(GameBridge bridge, String questIdStr) {
        if (!bridge.hasIntegratedOrDedicatedServer()) {
            throw new IllegalStateException("ftbquests_claim_rewards requires an integrated or local server. On remote multiplayer, use ftbquests_open_quest + mc_ui_click.");
        }
        QuestContext ctx = resolveContext(bridge, true);
        Object serverPlayer = bridge.getServerPlayerObject();
        if (serverPlayer == null || ctx.teamData() == null) {
            throw new IllegalStateException("Server player or FTB Quests team data unavailable.");
        }

        List<Object> targetQuests = new ArrayList<>();
        if (questIdStr != null && !questIdStr.isBlank()) {
            Object q = findQuest(bridge, ctx, questIdStr, null);
            if (q == null) throw new IllegalArgumentException("Quest not found: " + questIdStr);
            targetQuests.add(q);
        } else {
            Object chapters = ReflectUtil.invoke(ctx.questFile(), "getAllChapters");
            if (chapters instanceof Iterable<?> chs) {
                for (Object ch : chs) {
                    Object qs = ReflectUtil.invoke(ch, "getQuests");
                    if (qs instanceof Iterable<?> it) {
                        for (Object q : it) targetQuests.add(q);
                    }
                }
            }
        }

        int claimed = 0;
        JsonArray claimedList = new JsonArray();
        for (Object q : targetQuests) {
            Object rewardsObj = ReflectUtil.invoke(q, "getRewards");
            if (!(rewardsObj instanceof Iterable<?> rewards)) continue;
            for (Object reward : rewards) {
                boolean ready = ReflectUtil.asBoolean(ReflectUtil.invoke(ctx.teamData(), "isRewardReadyToClaim", ctx.playerUuid(), reward), false);
                if (ready) {
                    ReflectUtil.invoke(ctx.teamData(), "claimReward", serverPlayer, reward, true);
                    claimed++;
                    JsonObject entry = new JsonObject();
                    entry.addProperty("quest_id", getCodeString(q));
                    entry.addProperty("reward_id", getCodeString(reward));
                    entry.addProperty("title", getTitleText(bridge, reward));
                    claimedList.add(entry);
                }
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("claimed_count", claimed);
        out.add("claimed", claimedList);
        return out;
    }

    private Object findQuest(GameBridge bridge, QuestContext ctx, String questIdStr, String search) {
        if (questIdStr != null && !questIdStr.isBlank()) {
            long id = parseQuestId(questIdStr);
            Object q = ReflectUtil.invoke(ctx.questFile(), "getQuest", id);
            if (q != null) return q;
        }
        String needle = search != null && !search.isBlank() ? search.toLowerCase()
                : (questIdStr != null ? questIdStr.toLowerCase() : null);
        if (needle == null) return null;

        Object chapters = ReflectUtil.invoke(ctx.questFile(), "getAllChapters");
        if (chapters instanceof Iterable<?> chs) {
            for (Object ch : chs) {
                Object qs = ReflectUtil.invoke(ch, "getQuests");
                if (qs instanceof Iterable<?> it) {
                    for (Object q : it) {
                        if (getCodeString(q).equalsIgnoreCase(needle)
                                || getTitleText(bridge, q).toLowerCase().contains(needle)) {
                            return q;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static long parseQuestId(String s) {
        String trimmed = s.trim();
        Object parsed = ReflectUtil.invokeStatic("dev.ftb.mods.ftbquests.quest.QuestObjectBase", "parseCodeString", trimmed);
        if (parsed instanceof Long l && l != 0L) return l;
        try {
            return Long.parseUnsignedLong(trimmed, 16);
        } catch (NumberFormatException ignored) {
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ignored2) {
                return 0L;
            }
        }
    }

    private static String getCodeString(Object questObj) {
        Object code = ReflectUtil.invoke(questObj, "getCodeString");
        if (code != null) return code.toString();
        long id = ReflectUtil.asLong(ReflectUtil.invoke(questObj, "getId"), 0L);
        return Long.toHexString(id).toUpperCase();
    }

    private static String getTitleText(GameBridge bridge, Object questObj) {
        Object comp = ReflectUtil.invoke(questObj, "getTitle");
        String text = comp != null ? bridge.extractTextFromComponent(comp) : null;
        if (text != null && !text.isBlank()) return text;
        Object raw = ReflectUtil.invoke(questObj, "getRawTitle");
        return raw != null ? raw.toString() : "";
    }

    private static String getSubtitleText(GameBridge bridge, Object quest) {
        Object comp = ReflectUtil.invoke(quest, "getSubtitle");
        String text = comp != null ? bridge.extractTextFromComponent(comp) : null;
        if (text != null && !text.isBlank()) return text;
        Object raw = ReflectUtil.invoke(quest, "getRawSubtitle");
        return raw != null ? raw.toString() : "";
    }
}
