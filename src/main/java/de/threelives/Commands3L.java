package de.threelives;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;

import static net.minecraft.commands.Commands.LEVEL_GAMEMASTERS;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.hasPermission;
import static net.minecraft.commands.Commands.literal;

final class Commands3L {
    private static int ok(CommandContext<CommandSourceStack> c, String text) {
        c.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int fail(CommandContext<CommandSourceStack> c, String text) {
        c.getSource().sendFailure(Component.literal(text));
        return 0;
    }

    private static ServerPlayer player(CommandContext<CommandSourceStack> c, String name) throws CommandSyntaxException {
        return EntityArgument.getPlayer(c, name);
    }

    /** Auch fuer Offline-Spieler, die schon einmal da waren. */
    private static UUID find(ThreeLivesMod mod, String name) {
        for (Map.Entry<UUID, Data.Entry> e : mod.data.players.entrySet()) {
            if (e.getValue().name.equalsIgnoreCase(name)) return e.getKey();
        }
        return null;
    }

    static void register(CommandDispatcher<CommandSourceStack> d, ThreeLivesMod mod) {
        d.register(literal("threelives").requires(hasPermission(LEVEL_GAMEMASTERS))
                .then(literal("reload").executes(c -> {
                    try {
                        mod.config = Config.load();
                        return ok(c, "Config neu geladen.");
                    } catch (Exception e) {
                        return fail(c, "Config fehlerhaft, alte bleibt aktiv: " + e.getMessage());
                    }
                })));

        d.register(literal("heart").requires(hasPermission(LEVEL_GAMEMASTERS))
                .then(argument("spieler", EntityArgument.player())
                        .then(argument("anzahl", IntegerArgumentType.integer(0, 20)).executes(c -> {
                            ServerPlayer p = player(c, "spieler");
                            int n = IntegerArgumentType.getInteger(c, "anzahl");
                            mod.setLives(c.getSource().getServer(), p.getUUID(), n);
                            return ok(c, p.getScoreboardName() + " hat jetzt " + n + " Leben.");
                        }))));

        d.register(literal("leben")
                .executes(c -> {
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    return ok(c, "Du hast " + mod.entry(p.getUUID()).lives + " Leben.");
                })
                .then(literal("reset").requires(hasPermission(LEVEL_GAMEMASTERS))
                        .then(argument("name", StringArgumentType.word()).executes(c -> unban(c, mod))))
                .then(argument("spieler", EntityArgument.player()).requires(hasPermission(LEVEL_GAMEMASTERS))
                        .executes(c -> {
                            ServerPlayer p = player(c, "spieler");
                            return ok(c, p.getScoreboardName() + ": " + mod.entry(p.getUUID()).lives + " Leben.");
                        })));

        d.register(literal("entbannen").requires(hasPermission(LEVEL_GAMEMASTERS))
                .then(argument("name", StringArgumentType.word()).executes(c -> unban(c, mod))));

        d.register(literal("kampfstatus")
                .executes(c -> combatStatus(c, mod, c.getSource().getPlayerOrException()))
                .then(argument("spieler", EntityArgument.player()).requires(hasPermission(LEVEL_GAMEMASTERS))
                        .executes(c -> combatStatus(c, mod, player(c, "spieler")))));

        d.register(literal("bleedout").executes(c -> {
            ServerPlayer p = c.getSource().getPlayerOrException();
            ThreeLivesMod.Downed info = mod.downed.get(p.getUUID());
            if (info == null) return fail(c, "Du liegst nicht am Boden.");
            mod.finishOff(p, info.source());
            return 1;
        }));

        d.register(literal("revive")
                .then(literal("abbrechen").executes(c -> {
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    return mod.revives.remove(p.getUUID()) != null
                            ? ok(c, "Wiederbelebung abgebrochen.") : fail(c, "Du belebst niemanden wieder.");
                }))
                .then(literal("status").executes(c -> {
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    return ok(c, mod.downed.containsKey(p.getUUID()) ? "Du liegst am Boden."
                            : mod.revives.containsKey(p.getUUID()) ? "Du belebst gerade jemanden."
                            : "Keine Wiederbelebung aktiv.");
                })));

        d.register(literal("kopfgeld").requires(hasPermission(LEVEL_GAMEMASTERS))
                .then(literal("set").then(argument("seher", EntityArgument.player())
                        .then(argument("ziel", EntityArgument.player()).executes(c -> {
                            ServerPlayer viewer = player(c, "seher");
                            ServerPlayer target = player(c, "ziel");
                            if (viewer == target) return fail(c, "Seher und Ziel muessen verschieden sein.");
                            Data.Entry e = mod.entry(viewer.getUUID());
                            e.bounty = target.getUUID();
                            e.bountyName = target.getScoreboardName();
                            mod.data.save();
                            return ok(c, viewer.getScoreboardName() + " jagt jetzt " + e.bountyName + ".");
                        }))))
                .then(literal("remove").then(argument("seher", EntityArgument.player()).executes(c -> {
                    Data.Entry e = mod.entry(player(c, "seher").getUUID());
                    e.bounty = null;
                    e.bountyName = null;
                    mod.data.save();
                    return ok(c, "Kopfgeld entfernt.");
                })))
                .then(literal("show").executes(c -> {
                    int n = 0;
                    for (Data.Entry e : mod.data.players.values()) {
                        if (e.bounty != null) n += ok(c, e.name + " -> " + e.bountyName);
                    }
                    return n > 0 ? n : ok(c, "Keine Kopfgelder aktiv.");
                }))
                .then(literal("reset").executes(c -> {
                    mod.data.players.values().forEach(e -> { e.bounty = null; e.bountyName = null; });
                    mod.data.save();
                    return ok(c, "Alle Kopfgelder geloescht.");
                })));

        d.register(literal("duell")
                .then(literal("annehmen").executes(c -> accept(c, mod)))
                .then(literal("ablehnen").executes(c -> {
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    ThreeLivesMod.Challenge ch = mod.challenges.remove(p.getUUID());
                    if (ch == null) return fail(c, "Keine offene Anfrage.");
                    ServerPlayer other = c.getSource().getServer().getPlayerList().getPlayer(ch.challenger());
                    if (other != null) other.sendSystemMessage(Component.literal(p.getScoreboardName() + " lehnt ab."));
                    return ok(c, "Abgelehnt.");
                }))
                .then(literal("abbrechen").executes(c -> {
                    UUID id = c.getSource().getPlayerOrException().getUUID();
                    return mod.challenges.values().removeIf(ch -> ch.challenger().equals(id))
                            ? ok(c, "Anfrage zurueckgezogen.") : fail(c, "Keine offene Anfrage von dir.");
                }))
                .then(literal("status").executes(c -> {
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    int left = Math.max(0, mod.config.duellMaxProSpieler - mod.entry(p.getUUID()).duelsUsed);
                    UUID other = mod.duels.get(p.getUUID());
                    return ok(c, "Herausforderungen uebrig: " + left
                            + (other != null ? " | Duell gegen " + mod.entry(other).name : ""));
                }))
                .then(literal("reset").requires(hasPermission(LEVEL_GAMEMASTERS))
                        .then(argument("spieler", EntityArgument.player()).executes(c -> {
                            mod.entry(player(c, "spieler").getUUID()).duelsUsed = 0;
                            mod.data.save();
                            return ok(c, "Duell-Zaehler zurueckgesetzt.");
                        })))
                .then(argument("spieler", EntityArgument.player()).executes(c -> challenge(c, mod))));
    }

    private static int unban(CommandContext<CommandSourceStack> c, ThreeLivesMod mod) {
        String name = StringArgumentType.getString(c, "name");
        UUID id = find(mod, name);
        if (id == null) return fail(c, "Unbekannter Spieler: " + name);
        mod.unban(c.getSource().getServer(), id);
        return ok(c, name + " ist entbannt und hat " + mod.config.startLeben + " Leben.");
    }

    private static int combatStatus(CommandContext<CommandSourceStack> c, ThreeLivesMod mod, ServerPlayer p) {
        if (!mod.inCombat(p.getUUID())) return ok(c, p.getScoreboardName() + " ist nicht im Kampf.");
        ThreeLivesMod.Combat state = mod.combat.get(p.getUUID());
        long sec = (state.until() - System.currentTimeMillis() + 999) / 1000;
        return ok(c, p.getScoreboardName() + " ist noch " + sec + " sec im Kampf mit " + state.opponentName() + ".");
    }

    private static boolean busy(ThreeLivesMod mod, UUID id) {
        return mod.inCombat(id) || mod.downed.containsKey(id) || mod.duels.containsKey(id);
    }

    private static int challenge(CommandContext<CommandSourceStack> c, ThreeLivesMod mod) throws CommandSyntaxException {
        ServerPlayer from = c.getSource().getPlayerOrException();
        ServerPlayer to = player(c, "spieler");
        Data.Entry e = mod.entry(from.getUUID());
        long now = System.currentTimeMillis();
        if (from == to) return fail(c, "Du kannst dich nicht selbst herausfordern.");
        if (busy(mod, from.getUUID()) || busy(mod, to.getUUID()))
            return fail(c, "Einer von euch ist im Kampf, am Boden oder schon im Duell.");
        if (mod.challenges.containsKey(to.getUUID())) return fail(c, "Dieser Spieler hat schon eine Anfrage.");
        if (e.duelsUsed >= mod.config.duellMaxProSpieler) return fail(c, "Du hast keine Herausforderungen mehr.");
        if (mod.duelCooldown.getOrDefault(from.getUUID(), 0L) > now) return fail(c, "Cooldown laeuft noch.");

        e.duelsUsed++;
        mod.data.save();
        mod.duelCooldown.put(from.getUUID(), now + mod.config.duellCooldownSekunden * 1000L);
        mod.challenges.put(to.getUUID(), new ThreeLivesMod.Challenge(
                from.getUUID(), now + mod.config.duellAnfrageSekunden * 1000L));
        to.sendSystemMessage(Component.literal(from.getScoreboardName()
                + " fordert dich zum Duell: /duell annehmen oder /duell ablehnen"));
        return ok(c, "Herausforderung gesendet.");
    }

    private static int accept(CommandContext<CommandSourceStack> c, ThreeLivesMod mod) throws CommandSyntaxException {
        ServerPlayer p = c.getSource().getPlayerOrException();
        ThreeLivesMod.Challenge ch = mod.challenges.get(p.getUUID());
        if (ch == null || ch.until() < System.currentTimeMillis()) return fail(c, "Keine offene Anfrage.");
        ServerPlayer other = c.getSource().getServer().getPlayerList().getPlayer(ch.challenger());
        if (other == null || busy(mod, p.getUUID()) || busy(mod, other.getUUID()))
            return fail(c, "Das Duell kann gerade nicht starten.");
        mod.challenges.remove(p.getUUID());
        mod.duels.put(p.getUUID(), other.getUUID());
        mod.duels.put(other.getUUID(), p.getUUID());
        other.sendSystemMessage(Component.literal("Duell gestartet gegen " + p.getScoreboardName() + "!"));
        return ok(c, "Duell gestartet gegen " + other.getScoreboardName() + "!");
    }
}
