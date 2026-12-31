package com.rarecandy.pokedraft.command;

import com.mojang.brigadier.context.CommandContext;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.rarecandy.pokedraft.compat.EconomyBridge;
import com.rarecandy.pokedraft.compat.PixelmonCompat;
import com.rarecandy.pokedraft.config.ConfigManager;
import com.rarecandy.pokedraft.config.LoadoutRepository;
import com.rarecandy.pokedraft.config.ModPaths;
import com.rarecandy.pokedraft.config.ShowdownSetParser;
import com.rarecandy.pokedraft.db.DatabaseManager;
import com.rarecandy.pokedraft.draft.DraftEngine;
import com.rarecandy.pokedraft.draft.DraftSession;
import com.rarecandy.pokedraft.draft.DraftTier;
import com.rarecandy.pokedraft.gui.GuiThemeConfig;
import com.rarecandy.pokedraft.gui.LobbyMenu;
import com.rarecandy.pokedraft.gui.TacticalTeamMenu;
import com.rarecandy.pokedraft.gui.TournamentManager;
import com.rarecandy.pokedraft.gui.studio.StudioHubMenu;
import com.rarecandy.pokedraft.match.BracketManager;
import com.rarecandy.pokedraft.match.TournamentScheduler;
import com.rarecandy.pokedraft.model.Arena;
import com.rarecandy.pokedraft.util.PermissionHelper;
import com.rarecandy.rarecandyapi.libs.admiral.annotations.Command;
import com.rarecandy.rarecandyapi.libs.admiral.annotations.MinMax;
import com.rarecandy.rarecandyapi.libs.admiral.annotations.Name;
import com.rarecandy.rarecandyapi.libs.admiral.annotations.RequiresPermission;
import com.rarecandy.rarecandyapi.libs.admiral.argumenttype.ArgumentTypeRegistry;
import com.rarecandy.rarecandyapi.libs.admiral.argumenttype.ArgumentTypeSupplier;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Command("pokedraft")
@Command("draft")
@Command("pd")
public class TournamentCommand {

    public record TierArg(String value) {}

    public record DraftTierArg(String value) {}

    public record PointArg(String value) {}

    public record TopCategoryArg(String value) {}

    public record SchedulerActionArg(String value) {}

    public record ArenaNameArg(String value) {}

    public record GreedyArenaNameArg(String value) {}

    public record GreedyUrlArg(String value) {}

    private static final int MAX_IMPORT_BYTES = 256 * 1024;
    private static final HttpClient IMPORT_HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final SuggestionProvider<CommandSourceStack> TIER_SUGGESTIONS = (context, builder) ->
            SharedSuggestionProvider.suggest(List.of("low", "medium", "high"), builder);

    private static final SuggestionProvider<CommandSourceStack> DRAFT_TIER_SUGGESTIONS = (context, builder) ->
            SharedSuggestionProvider.suggest(List.of("iron", "emerald", "sapphire", "amethyst", "apex"), builder);

    private static final SuggestionProvider<CommandSourceStack> POINT_SUGGESTIONS = (context, builder) ->
            SharedSuggestionProvider.suggest(List.of("p1", "p2", "spec"), builder);

    private static final SuggestionProvider<CommandSourceStack> TOP_CATEGORY_SUGGESTIONS = (context, builder) ->
            SharedSuggestionProvider.suggest(List.of("wins", "tournaments", "elo", "earnings"), builder);

    private static final SuggestionProvider<CommandSourceStack> SCHEDULER_ACTION_SUGGESTIONS = (context, builder) ->
            SharedSuggestionProvider.suggest(List.of("status", "trigger", "toggle"), builder);

    private static final SuggestionProvider<CommandSourceStack> ARENA_SUGGESTIONS = (context, builder) -> {
        List<String> names = new ArrayList<>();
        for (Arena a : ConfigManager.arenas) {
            names.add(a.getName());
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    public static void registerArgumentTypes(ArgumentTypeRegistry registry) {
        registerStringArg(registry, TierArg.class, StringArgumentType.string(), TIER_SUGGESTIONS, TierArg::new);
        registerStringArg(registry, DraftTierArg.class, StringArgumentType.word(), DRAFT_TIER_SUGGESTIONS, DraftTierArg::new);
        registerStringArg(registry, PointArg.class, StringArgumentType.word(), POINT_SUGGESTIONS, PointArg::new);
        registerStringArg(registry, TopCategoryArg.class, StringArgumentType.word(), TOP_CATEGORY_SUGGESTIONS, TopCategoryArg::new);
        registerStringArg(registry, SchedulerActionArg.class, StringArgumentType.word(), SCHEDULER_ACTION_SUGGESTIONS, SchedulerActionArg::new);
        registerStringArg(registry, ArenaNameArg.class, StringArgumentType.string(), ARENA_SUGGESTIONS, ArenaNameArg::new);
        registerStringArg(registry, GreedyArenaNameArg.class, StringArgumentType.greedyString(), ARENA_SUGGESTIONS, GreedyArenaNameArg::new);
        registerStringArg(registry, GreedyUrlArg.class, StringArgumentType.greedyString(), null, GreedyUrlArg::new);
    }

    private static <T> void registerStringArg(
            ArgumentTypeRegistry registry,
            Class<T> type,
            ArgumentType<String> argumentType,
            SuggestionProvider<CommandSourceStack> suggestions,
            java.util.function.Function<String, T> wrapper) {
        registry.register(
                type,
                new ArgumentTypeSupplier<CommandSourceStack, CommandBuildContext, String>() {
                    @Override
                    public ArgumentType<String> get() {
                        return argumentType;
                    }

                    @Override
                    public SuggestionProvider<CommandSourceStack> getSuggestionProvider() {
                        return suggestions;
                    }
                },
                (ctx, raw) -> wrapper.apply(raw));
    }

    private static boolean hasPlayerCommandAccess(CommandSourceStack source) {
        return PermissionHelper.hasPermission(source, PermissionHelper.PLAY) || PermissionHelper.hasAdminPermission(source);
    }

    private static boolean requirePlayerAccess(CommandSourceStack source) {
        if (!hasPlayerCommandAccess(source)) {
            source.sendFailure(Component.literal("You do not have permission (" + PermissionHelper.PLAY + ") to use PokeDraft Arena."));
            return false;
        }
        return true;
    }

    @Command
    public void root(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        if (source.getEntity() instanceof ServerPlayer player) {
            if (!TournamentManager.openActiveDraftMenu(player)) {
                LobbyMenu.open(player);
            }
        } else {
            source.sendSuccess(() -> Component.literal("This command must be executed by a player."), false);
        }
    }

    @Command("draft")
    public void openDraft(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("This command must be executed by a player."));
            return;
        }
        if (!TournamentManager.openActiveDraftMenu(player)) {
            player.sendSystemMessage(Component.literal("You are not currently in an active draft."));
        }
    }

    @Command("leave")
    public void leave(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        if (source.getEntity() instanceof ServerPlayer player) {
            TournamentManager.leave(player);
        } else {
            source.sendFailure(Component.literal("This command must be executed by a player."));
        }
    }

    @Command("status")
    public void status(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        for (String line : TournamentManager.getStatusLines()) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
    }

    @Command("team")
    public void team(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("This command must be executed by a player."));
            return;
        }
        DraftSession session = DraftEngine.getSession(player.getUUID());
        if (session != null && !session.isCompleted()) {
            TournamentManager.openActiveDraftMenu(player);
        } else if (TournamentManager.isPlayerInActiveTournament(player.getUUID())) {
            TacticalTeamMenu.open(player);
        } else {
            player.sendSystemMessage(Component.literal("You do not have an active PokeDraft squad."));
        }
    }

    @Command("bracket")
    public void bracket(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        if (!TournamentManager.tournamentLocked || BracketManager.getCurrentRound() <= 0) {
            source.sendSuccess(() -> Component.literal("No bracket is currently in progress."), false);
            return;
        }
        for (String line : BracketManager.getBracketStatusLines()) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
    }

    @Command("stats")
    public void statsSelf(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        executeStats(source, null);
    }

    @Command("stats")
    public void statsPlayer(CommandContext<CommandSourceStack> ctx, @Name("playerName") String playerName) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        executeStats(source, playerName);
    }

    @Command("top")
    public void topDefault(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        executeTop(source, "wins");
    }

    @Command("top")
    public void topCategory(CommandContext<CommandSourceStack> ctx, @Name("category") TopCategoryArg category) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        executeTop(source, category.value());
    }

    @Command("spectate")
    public void spectateDefault(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Only players can spectate matches."));
            return;
        }
        BracketManager.spectateMatch(player, null);
    }

    @Command("spectate")
    public void spectateTarget(CommandContext<CommandSourceStack> ctx, @Name("target") String target) {
        CommandSourceStack source = ctx.getSource();
        if (!requirePlayerAccess(source)) {
            return;
        }
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Only players can spectate matches."));
            return;
        }
        if ("leave".equalsIgnoreCase(target)) {
            BracketManager.leaveSpectate(player, false);
        } else {
            BracketManager.spectateMatch(player, target);
        }
    }

    @Command("countdown")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void countdownDefault(CommandContext<CommandSourceStack> ctx, @Name("tier") TierArg tier) {
        CommandSourceStack source = ctx.getSource();
        TournamentManager.forceStartCountdown(source, tier.value(), ConfigManager.lobbyCountdownSeconds);
    }

    @Command("countdown")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void countdownSeconds(
            CommandContext<CommandSourceStack> ctx,
            @Name("tier") TierArg tier,
            @MinMax(min = "5", max = "3600") @Name("seconds") int seconds) {
        CommandSourceStack source = ctx.getSource();
        TournamentManager.forceStartCountdown(source, tier.value(), seconds);
    }

    @Command("start")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void startDefault(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        executeStart(source, "low");
    }

    @Command("start")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void startTier(CommandContext<CommandSourceStack> ctx, @Name("tier") TierArg tier) {
        CommandSourceStack source = ctx.getSource();
        executeStart(source, tier.value());
    }

    @Command("listarenas")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void listArenas(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        source.sendSuccess(() -> Component.literal("--- Registered Arenas ---"), false);
        for (Arena a : ConfigManager.arenas) {
            String specFlag = a.hasSpec() ? " [Spec Ready]" : " [No Spec]";
            source.sendSuccess(() -> Component.literal(a.getName() + " - In Use: " + (a.isInUse() ? "Yes" : "No") + specFlag), false);
        }
    }

    @Command("reload")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void reload(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ConfigManager.loadConfig();
        EconomyBridge.init();
        TournamentScheduler.resetIntervalBaseline();
        LobbyMenu.refreshAllOpen();
        source.sendSuccess(() -> Component.literal("[PokeDraft] Configuration reloaded successfully! (Economy: " + EconomyBridge.getActiveProviderLabel() + ")"), true);
    }

    @Command("editor")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void editor(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("This command must be executed by a player."));
            return;
        }
        StudioHubMenu.open(player);
    }

    @Command("cancel")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void cancel(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        TournamentManager.adminCancelTournament(source);
    }

    @Command({"import", "url"})
    @RequiresPermission(PermissionHelper.ADMIN)
    public void importUrl(CommandContext<CommandSourceStack> ctx, @Name("tier") DraftTierArg tier, @Name("url") GreedyUrlArg url) {
        CommandSourceStack source = ctx.getSource();
        executeImportUrl(source, tier.value(), url.value());
    }

    @Command({"import", "file"})
    @RequiresPermission(PermissionHelper.ADMIN)
    public void importFile(CommandContext<CommandSourceStack> ctx, @Name("tier") DraftTierArg tier, @Name("filename") String filename) {
        CommandSourceStack source = ctx.getSource();
        executeImportFile(source, tier.value(), filename);
    }

    @Command("econdebug")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void econDebug(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        for (String line : EconomyBridge.getDiagnosticHeader()) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        if (source.getEntity() instanceof ServerPlayer player) {
            EconomyBridge.getBalance(player.getUUID()).whenComplete((bal, error) -> {
                MinecraftServer server = source.getServer();
                if (server != null) {
                    server.execute(() -> {
                        if (error != null || bal == null) {
                            player.sendSystemMessage(Component.literal("Live Balance (" + player.getName().getString() + "): ERROR / null (check server console for stack trace)"));
                        } else {
                            player.sendSystemMessage(Component.literal("Live Balance (" + player.getName().getString() + "): " + ConfigManager.formatCurrency(bal.intValue()) + " (raw: " + bal.toPlainString() + ")"));
                        }
                    });
                }
            });
        }
    }

    @Command("scheduler")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void scheduler(CommandContext<CommandSourceStack> ctx, @Name("action") SchedulerActionArg actionArg) {
        CommandSourceStack source = ctx.getSource();
        String action = actionArg.value().toLowerCase(Locale.ROOT);
        switch (action) {
            case "status" -> {
                for (String line : TournamentScheduler.getStatusLines(source.getServer())) {
                    source.sendSuccess(() -> Component.literal(line), false);
                }
            }
            case "trigger" -> {
                if (TournamentScheduler.triggerNow(source.getServer(), true)) {
                    source.sendSuccess(() -> Component.literal("Triggered scheduled countdown!"), true);
                } else {
                    source.sendFailure(Component.literal("Cannot trigger scheduler while a tournament or countdown is already active."));
                }
            }
            case "toggle" -> {
                boolean nowEnabled = TournamentScheduler.toggleEnabled();
                source.sendSuccess(() -> Component.literal("[PokeDraft] Scheduler is now " + (nowEnabled ? "ENABLED" : "DISABLED") + "."), true);
            }
            default -> source.sendFailure(Component.literal("Usage: /pokedraft scheduler <status|trigger|toggle>"));
        }
    }

    @Command("deletearena")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void deleteArena(CommandContext<CommandSourceStack> ctx, @Name("name") GreedyArenaNameArg nameArg) {
        CommandSourceStack source = ctx.getSource();
        String name = nameArg.value();
        boolean removed = ConfigManager.arenas.removeIf(a -> a.getName().equalsIgnoreCase(name));
        if (removed) {
            ConfigManager.saveConfig();
            source.sendSuccess(() -> Component.literal("Successfully deleted arena: " + name), true);
        } else {
            source.sendFailure(Component.literal("Arena not found: " + name));
        }
    }

    @Command("setarena")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void setArena(CommandContext<CommandSourceStack> ctx, @Name("name") ArenaNameArg nameArg, @Name("point") PointArg pointArg) {
        CommandSourceStack source = ctx.getSource();
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Setting an arena position requires a player location."));
            return;
        }
        String name = nameArg.value();
        String point = pointArg.value().toLowerCase(Locale.ROOT);
        if (!point.equals("p1") && !point.equals("p2") && !point.equals("spec")) {
            source.sendFailure(Component.literal("Point must be 'p1', 'p2', or 'spec'."));
            return;
        }
        double x = player.getX();
        double y = player.getY();
        double z = player.getZ();
        String dimension = player.level().dimension().location().toString();

        Arena existing = null;
        for (Arena a : ConfigManager.arenas) {
            if (a.getName().equalsIgnoreCase(name)) {
                existing = a;
                break;
            }
        }
        if (existing != null) {
            ConfigManager.arenas.remove(existing);
            double p1x = point.equals("p1") ? x : existing.getP1x();
            double p1y = point.equals("p1") ? y : existing.getP1y();
            double p1z = point.equals("p1") ? z : existing.getP1z();
            double p2x = point.equals("p2") ? x : existing.getP2x();
            double p2y = point.equals("p2") ? y : existing.getP2y();
            double p2z = point.equals("p2") ? z : existing.getP2z();
            boolean hasSpec = point.equals("spec") || existing.hasSpec();
            double specX = point.equals("spec") ? x : existing.getSpecX();
            double specY = point.equals("spec") ? y : existing.getSpecY();
            double specZ = point.equals("spec") ? z : existing.getSpecZ();
            String dim = point.equals("p1") ? dimension : existing.getDimension();
            ConfigManager.arenas.add(new Arena(name, dim, p1x, p1y, p1z, p2x, p2y, p2z, hasSpec, specX, specY, specZ));
        } else {
            double p1x = point.equals("p1") ? x : 0;
            double p1y = point.equals("p1") ? y : 0;
            double p1z = point.equals("p1") ? z : 0;
            double p2x = point.equals("p2") ? x : 0;
            double p2y = point.equals("p2") ? y : 0;
            double p2z = point.equals("p2") ? z : 0;
            boolean hasSpec = point.equals("spec");
            double specX = point.equals("spec") ? x : 0;
            double specY = point.equals("spec") ? y : 0;
            double specZ = point.equals("spec") ? z : 0;
            ConfigManager.arenas.add(new Arena(name, dimension, p1x, p1y, p1z, p2x, p2y, p2z, hasSpec, specX, specY, specZ));
        }
        ConfigManager.saveConfig();
        source.sendSuccess(() -> Component.literal("Set " + point.toUpperCase(Locale.ROOT) + " for arena '" + name + "' at your location!"), true);
    }

    @Command("kick")
    @RequiresPermission(PermissionHelper.ADMIN)
    public void kick(CommandContext<CommandSourceStack> ctx, @Name("playerName") String targetName) {
        CommandSourceStack source = ctx.getSource();
        boolean success = BracketManager.adminKick(targetName);
        if (success) {
            source.sendSuccess(() -> Component.literal("Kicked " + targetName + " from the tournament."), true);
        } else {
            source.sendFailure(Component.literal("Could not find player " + targetName + " in the tournament."));
        }
    }

    private static int executeStats(CommandSourceStack source, String targetName) {
        DatabaseManager.PlayerStats stats = null;
        String resolvedName = targetName;
        if (targetName == null || targetName.isBlank()) {
            if (!(source.getEntity() instanceof ServerPlayer player)) {
                source.sendFailure(Component.literal("Specify a player name from console."));
                return 0;
            }
            resolvedName = player.getName().getString();
            stats = DatabaseManager.getStats(player.getUUID());
        } else {
            ServerPlayer online = source.getServer() != null ? source.getServer().getPlayerList().getPlayerByName(targetName) : null;
            if (online != null) {
                resolvedName = online.getName().getString();
                stats = DatabaseManager.getStats(online.getUUID());
            }
            if (stats == null) {
                stats = DatabaseManager.findStatsByName(targetName);
                if (stats != null && stats.playerName() != null) {
                    resolvedName = stats.playerName();
                }
            }
        }

        int wins = stats != null ? stats.matchesWon() : 0;
        int losses = stats != null ? stats.matchesLost() : 0;
        double winRate = stats != null ? stats.getWinRatePercent() : 0.0;
        int cupsWon = stats != null ? stats.tournamentsWon() : 0;
        int cupsPlayed = stats != null ? stats.tournamentsPlayed() : 0;
        int elo = stats != null ? stats.elo() : 1000;
        int streak = stats != null ? stats.currentStreak() : 0;
        int bestStreak = stats != null ? stats.bestStreak() : 0;
        long earnings = stats != null ? stats.totalEarnings() : 0L;

        final String header = "--- PokeDraft Stats: " + resolvedName + " ---";
        source.sendSuccess(() -> Component.literal(header), false);
        source.sendSuccess(() -> Component.literal("Matches: " + wins + "W / " + losses + "L (" + String.format(Locale.ROOT, "%.1f", winRate) + "% Win Rate)"), false);
        source.sendSuccess(() -> Component.literal("Tournaments: " + cupsWon + " Won / " + cupsPlayed + " Played"), false);
        source.sendSuccess(() -> Component.literal("ELO Rating: " + elo + " | Streak: " + streak + " (Best: " + bestStreak + ")"), false);
        source.sendSuccess(() -> Component.literal("Total Earnings: " + ConfigManager.formatCurrency(earnings)), false);
        return 1;
    }

    private static int executeTop(CommandSourceStack source, String rawCategory) {
        String cat = rawCategory == null ? "wins" : rawCategory.trim().toLowerCase(Locale.ROOT);
        List<DatabaseManager.PlayerStats> rows = DatabaseManager.getLeaderboard(cat);
        String label = switch (cat) {
            case "tournaments", "cups", "wins_tournaments" -> "Tournaments Won";
            case "elo", "rating" -> "ELO Rating";
            case "earnings", "money", "cash" -> "Total Earnings";
            default -> "Match Wins";
        };

        source.sendSuccess(() -> Component.literal("--- PokeDraft Top 10 (" + label + ") ---"), false);
        if (rows.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No recorded matches yet."), false);
            return 1;
        }
        for (int i = 0; i < rows.size(); i++) {
            DatabaseManager.PlayerStats row = rows.get(i);
            int rank = i + 1;
            String valueStr = switch (cat) {
                case "tournaments", "cups", "wins_tournaments" -> row.tournamentsWon() + " Cups (" + row.matchesWon() + "W/" + row.matchesLost() + "L)";
                case "elo", "rating" -> row.elo() + " ELO (" + row.matchesWon() + "W/" + row.matchesLost() + "L)";
                case "earnings", "money", "cash" -> ConfigManager.formatCurrency(row.totalEarnings()) + " (" + row.tournamentsWon() + " Cups)";
                default -> row.matchesWon() + "W (" + row.matchesLost() + "L, " + row.elo() + " ELO)";
            };
            String line = "#" + rank + " " + row.playerName() + " - " + valueStr;
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    private static void executeStart(CommandSourceStack source, String tier) {
        if (source.getEntity() instanceof ServerPlayer player) {
            player.closeContainer();
            TournamentManager.forceStartTournament(source, tier);
        } else {
            if (TournamentManager.getQueueSize(tier) > 0) {
                TournamentManager.forceStartTournament(source, tier);
            } else {
                source.sendFailure(Component.literal("Cannot force start: No players in " + tier.toUpperCase(Locale.ROOT) + " queue."));
            }
        }
    }

    private static DraftTier parseDraftTierStrict(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String needle = raw.trim().toLowerCase(Locale.ROOT);
        for (DraftTier tier : DraftTier.values()) {
            if (tier.getKey().equals(needle)) {
                return tier;
            }
        }
        return null;
    }

    private static String normalizeImportUrl(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return null;
        }
        if (trimmed.contains("pokepast.es/")) {
            int qIdx = trimmed.indexOf('?');
            String base = qIdx >= 0 ? trimmed.substring(0, qIdx) : trimmed;
            if (!base.endsWith("/raw") && !base.endsWith("/raw/")) {
                if (base.endsWith("/")) {
                    base = base + "raw";
                } else {
                    base = base + "/raw";
                }
            }
            return base;
        }
        if (trimmed.contains("pastebin.com/") && !trimmed.contains("pastebin.com/raw/")) {
            int idx = trimmed.indexOf("pastebin.com/");
            String prefix = trimmed.substring(0, idx + "pastebin.com/".length());
            String rest = trimmed.substring(idx + "pastebin.com/".length());
            if (!rest.isEmpty()) {
                return prefix + "raw/" + rest;
            }
        }
        return trimmed;
    }

    private static int executeImportUrl(CommandSourceStack source, String rawTier, String rawUrl) {
        DraftTier tier = parseDraftTierStrict(rawTier);
        if (tier == null) {
            source.sendFailure(Component.literal("Invalid draft tier. Use: iron, emerald, sapphire, amethyst, apex."));
            return 0;
        }
        String normalizedUrl = normalizeImportUrl(rawUrl);
        if (normalizedUrl == null) {
            source.sendFailure(Component.literal("Import URL must use https:// (e.g. https://pokepast.es/<id> or https://pastebin.com/<id>)."));
            return 0;
        }
        URI uri;
        try {
            uri = URI.create(normalizedUrl);
        } catch (Exception e) {
            source.sendFailure(Component.literal("Invalid URL syntax."));
            return 0;
        }

        source.sendSuccess(() -> Component.literal("[PokeDraft] Fetching Showdown paste from " + normalizedUrl + "..."), false);
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(8))
                .header("User-Agent", "PokeDraftArena/1.0")
                .GET()
                .build();

        IMPORT_HTTP_CLIENT.sendAsync(req, HttpResponse.BodyHandlers.ofByteArray())
                .whenComplete((response, error) -> {
                    MinecraftServer server = source.getServer();
                    if (server == null) {
                        return;
                    }
                    server.execute(() -> {
                        if (error != null) {
                            source.sendFailure(Component.literal("[PokeDraft] Failed to fetch URL: " + error.getMessage()));
                            return;
                        }
                        if (response.statusCode() < 200 || response.statusCode() >= 300) {
                            source.sendFailure(Component.literal("[PokeDraft] Remote server returned HTTP " + response.statusCode() + "."));
                            return;
                        }
                        byte[] body = response.body();
                        if (body == null || body.length == 0) {
                            source.sendFailure(Component.literal("[PokeDraft] Remote response body was empty."));
                            return;
                        }
                        if (body.length > MAX_IMPORT_BYTES) {
                            source.sendFailure(Component.literal("[PokeDraft] Remote paste exceeds 256 KB size limit."));
                            return;
                        }
                        String rawText = new String(body, StandardCharsets.UTF_8);
                        importParsedSets(source, tier, rawText);
                    });
                });
        return 1;
    }

    private static int executeImportFile(CommandSourceStack source, String rawTier, String filename) {
        DraftTier tier = parseDraftTierStrict(rawTier);
        if (tier == null) {
            source.sendFailure(Component.literal("Invalid draft tier. Use: iron, emerald, sapphire, amethyst, apex."));
            return 0;
        }
        if (filename == null || filename.trim().isEmpty()
                || filename.contains("..")
                || filename.contains("/")
                || filename.contains("\\")) {
            source.sendFailure(Component.literal("Invalid filename. Place files inside config/pokedraft/imports/ and pass only the filename."));
            return 0;
        }

        Path importsDir = ModPaths.importsDir().toAbsolutePath().normalize();
        Path targetFile = importsDir.resolve(filename.trim()).normalize();
        if (!targetFile.startsWith(importsDir) || !Files.isRegularFile(targetFile)) {
            source.sendFailure(Component.literal("File not found inside config/pokedraft/imports/: " + filename.trim()));
            return 0;
        }
        try {
            if (Files.size(targetFile) > MAX_IMPORT_BYTES) {
                source.sendFailure(Component.literal("Import file exceeds 256 KB size limit."));
                return 0;
            }
            String rawText = Files.readString(targetFile, StandardCharsets.UTF_8);
            importParsedSets(source, tier, rawText);
            return 1;
        } catch (Exception e) {
            source.sendFailure(Component.literal("Failed to read import file: " + e.getMessage()));
            return 0;
        }
    }

    private static void importParsedSets(CommandSourceStack source, DraftTier tier, String rawText) {
        List<LoadoutRepository.LoadoutEntry> parsed = ShowdownSetParser.parseSets(rawText);
        if (parsed.isEmpty()) {
            source.sendFailure(Component.literal("[PokeDraft] No valid Showdown sets were found in input."));
            return;
        }

        LoadoutRepository repo = LoadoutRepository.getDefault();
        int imported = 0;
        int skipped = 0;

        for (LoadoutRepository.LoadoutEntry entry : parsed) {
            if (!PixelmonCompat.isValidSpecies(entry.species)) {
                skipped++;
                continue;
            }
            String canonical = PixelmonCompat.resolveSpecies(entry.species)
                    .map(s -> s.getName())
                    .orElse(entry.species);
            entry.species = canonical;
            String preferredKey = (entry.form != null && !entry.form.isEmpty())
                    ? canonical + "_" + entry.form
                    : canonical;
            repo.putEntry(tier, preferredKey, entry);
            imported++;
        }

        final int importedCount = imported;
        final int skippedCount = skipped;
        String tierLabel = GuiThemeConfig.tierDisplayName(tier);
        source.sendSuccess(() -> Component.literal("[PokeDraft] Imported " + importedCount
                + " sets into " + tierLabel + " (skipped " + skippedCount + " invalid)."), true);
    }
}
