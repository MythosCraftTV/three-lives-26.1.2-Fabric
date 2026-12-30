package de.threelives;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.UserBanListEntry;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.ResolvableProfile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class ThreeLivesMod implements ModInitializer {
    record Combat(long until, UUID opponent, String opponentName) {}
    record Downed(long until, DamageSource source, boolean combat, UUID winner, String winnerName, boolean duel) {}
    record Challenge(UUID challenger, long until) {}
    static final class Revive {
        final UUID target;
        final long start;
        long lastClick;
        Revive(UUID target, long now) { this.target = target; start = now; lastClick = now; }
    }

    static ThreeLivesMod instance;
    Config config;
    Data data;
    final Map<UUID, Combat> combat = new HashMap<>();
    final Map<UUID, Downed> downed = new HashMap<>();
    final Map<UUID, Revive> revives = new HashMap<>();      // Key: Helfer
    final Map<UUID, Challenge> challenges = new HashMap<>(); // Key: Herausgeforderter
    final Map<UUID, UUID> duels = new HashMap<>();           // in beide Richtungen
    final Map<UUID, Long> duelCooldown = new HashMap<>();
    private final Set<UUID> finalizing = new HashSet<>();
    private final List<UUID> pendingKicks = new ArrayList<>();
    private boolean stopping;
    private int ticks;

    private static final Identifier DOWNED_ID = Identifier.fromNamespaceAndPath("three_lives", "downed");

    /** Wird vom Mixin benutzt. */
    public static boolean isDowned(UUID id) {
        return instance != null && instance.downed.containsKey(id);
    }

    @Override
    public void onInitialize() {
        instance = this;
        try {
            config = Config.load();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        data = Data.load();

        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> Commands3L.register(dispatcher, this));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> stopping = false);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stopping = true);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.getPlayer()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onDisconnect(handler.getPlayer()));
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
                !(entity instanceof ServerPlayer p && downed.containsKey(p.getUUID())
                        && !source.is(DamageTypes.GENERIC_KILL)));
        ServerLivingEntityEvents.AFTER_DAMAGE.register(
                (entity, source, base, damage, blocked) -> onDamage(entity, source));
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> allowDeath(entity, source));
        ServerLivingEntityEvents.AFTER_DEATH.register(this::afterDeath);
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);

        // Wer am Boden liegt, kann nichts tun
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> blockIfDowned(player));
        AttackBlockCallback.EVENT.register((player, level, hand, pos, dir) -> blockIfDowned(player));
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> blockIfDowned(player));
        UseItemCallback.EVENT.register((player, level, hand) -> blockIfDowned(player));
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> onUseEntity(player, entity));
    }

    private InteractionResult blockIfDowned(Player player) {
        return downed.containsKey(player.getUUID()) ? InteractionResult.FAIL : InteractionResult.PASS;
    }

    Data.Entry entry(UUID id) {
        return data.players.computeIfAbsent(id, k -> {
            Data.Entry e = new Data.Entry();
            e.lives = config.startLeben;
            return e;
        });
    }

    private void onJoin(ServerPlayer player) {
        Data.Entry e = entry(player.getUUID());
        e.name = player.getScoreboardName();
        if (e.lives <= 0) {
            e.lives = config.startLeben; // per /pardon entbannt
        }
        data.save();
    }

    boolean inCombat(UUID id) {
        Combat c = combat.get(id);
        return c != null && c.until() > System.currentTimeMillis();
    }

    private void tag(ServerPlayer player, ServerPlayer opponent) {
        combat.put(player.getUUID(), new Combat(System.currentTimeMillis() + config.kampfSekunden * 1000L,
                opponent.getUUID(), opponent.getScoreboardName()));
    }

    private void onDamage(LivingEntity entity, DamageSource source) {
        if (entity instanceof ServerPlayer victim
                && source.getEntity() instanceof ServerPlayer attacker
                && attacker != victim
                && !downed.containsKey(victim.getUUID())
                && !source.is(DamageTypes.THORNS)
                && !attacker.getUUID().equals(duels.get(victim.getUUID()))) {
            tag(victim, attacker);
            if (config.angreiferAuchImKampf) {
                tag(attacker, victim);
            }
        }
    }

    private boolean isVoid(ServerPlayer p) {
        return p.getY() < p.level().getMinY() - config.voidBloeckeUnterWelt;
    }

    /** false = Tod verhindern und Spieler an den Boden legen. */
    private boolean allowDeath(LivingEntity entity, DamageSource source) {
        if (!(entity instanceof ServerPlayer p)) return true;
        UUID id = p.getUUID();
        if (finalizing.contains(id) || downed.containsKey(id)) return true;
        if (source.is(DamageTypes.GENERIC_KILL) || source.is(DamageTypes.FELL_OUT_OF_WORLD) || isVoid(p)) return true;
        if (!source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                && (p.getMainHandItem().has(DataComponents.DEATH_PROTECTION)
                || p.getOffhandItem().has(DataComponents.DEATH_PROTECTION))) {
            return true; // Totem soll normal funktionieren
        }

        Downed info = deathInfo(p, source, System.currentTimeMillis() + config.bleedoutSekunden * 1000L);
        combat.remove(id);
        endDuel(id);
        revives.remove(id);
        downed.put(id, info);
        p.setHealth(1.0F);
        p.clearFire();
        p.stopRiding();
        setFrozen(p, true);
        p.setPose(Pose.SWIMMING);
        p.sendSystemMessage(Component.literal("Du liegst am Boden. Warte auf Hilfe oder nutze /bleedout.")
                .withStyle(ChatFormatting.RED));
        return false;
    }

    /** Merkt sich, ob der Tod ein Kampftod war und wer gewonnen hat. */
    private Downed deathInfo(ServerPlayer victim, DamageSource source, long until) {
        boolean duel = duels.containsKey(victim.getUUID());
        if (source.getEntity() instanceof ServerPlayer killer && killer != victim) {
            if (!duel && config.angreiferAuchImKampf) tag(killer, victim);
            return new Downed(until, source, true, killer.getUUID(), killer.getScoreboardName(), duel);
        }
        Combat c = combat.get(victim.getUUID());
        if (inCombat(victim.getUUID())) {
            return new Downed(until, source, true, c.opponent(), c.opponentName(), duel);
        }
        return new Downed(until, source, false, null, null, duel);
    }

    void finishOff(ServerPlayer p, DamageSource source) {
        finalizing.add(p.getUUID());
        p.setHealth(0.0F);
        p.die(source);
        finalizing.remove(p.getUUID());
    }

    /** Endgueltiger Tod: hier und nur hier wird abgerechnet. */
    private void afterDeath(LivingEntity entity, DamageSource source) {
        if (!(entity instanceof ServerPlayer victim)) return;
        UUID id = victim.getUUID();
        Downed info = downed.remove(id);
        if (info == null) info = deathInfo(victim, source, 0);
        setFrozen(victim, false);
        combat.remove(id);
        revives.remove(id);
        endDuel(id);

        MinecraftServer server = victim.level().getServer();
        Data.Entry victimEntry = entry(id);
        boolean protectedByBounty = false;
        if (info.winner() != null && !info.duel()) {
            Data.Entry winnerEntry = entry(info.winner());
            if (id.equals(winnerEntry.bounty)) {
                winnerEntry.bounty = null;
                winnerEntry.bountyName = null;
                rewardBounty(server, info.winner());
            }
            if (info.winner().equals(victimEntry.bounty)) {
                victimEntry.bounty = null;
                victimEntry.bountyName = null;
                protectedByBounty = true;
            }
            data.save();
        }
        if (!info.combat() || info.duel() || protectedByBounty) return;

        setLives(server, id, victimEntry.lives - 1);
        server.getPlayerList().broadcastSystemMessage(Component.literal(config.chatBesiegt
                .replace("{opfer}", victim.getScoreboardName())
                .replace("{sieger}", info.winnerName())), false);
    }

    /** Kopfgeld erfuellt: ein echtes, dauerhaftes Leben. */
    private void rewardBounty(MinecraftServer server, UUID winner) {
        Data.Entry e = entry(winner);
        if (e.lives <= 0) return;
        setLives(server, winner, e.lives + 1);
        ServerPlayer p = server.getPlayerList().getPlayer(winner);
        if (p != null) {
            p.sendSystemMessage(Component.literal("Kopfgeld erfuellt: +1 Herz!")
                    .withStyle(ChatFormatting.GOLD));
        }
    }

    /** Setzt die Leben, bei 0 Ban + Kick. */
    void setLives(MinecraftServer server, UUID id, int value) {
        Data.Entry e = entry(id);
        e.lives = Math.max(0, value);
        data.save();
        if (e.lives == 0) {
            server.getPlayerList().getBans().add(new UserBanListEntry(
                    new NameAndId(id, e.name), new Date(), "Three Lives", null, config.banGrund));
            pendingKicks.add(id);
        }
    }

    void unban(MinecraftServer server, UUID id) {
        Data.Entry e = entry(id);
        e.lives = config.startLeben;
        data.save();
        pendingKicks.remove(id);
        server.getPlayerList().getBans().remove(new NameAndId(id, e.name));
    }

    void endDuel(UUID id) {
        UUID other = duels.remove(id);
        if (other == null) return;
        duels.remove(other);
        challenges.remove(id);
    }

    private void setFrozen(ServerPlayer p, boolean frozen) {
        for (var attribute : List.of(Attributes.MOVEMENT_SPEED, Attributes.JUMP_STRENGTH)) {
            var instance = p.getAttribute(attribute);
            if (instance == null) continue;
            if (frozen) {
                instance.addOrUpdateTransientModifier(new AttributeModifier(
                        DOWNED_ID, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            } else {
                instance.removeModifier(DOWNED_ID);
            }
        }
    }

    private void onDisconnect(ServerPlayer player) {
        UUID id = player.getUUID();
        if (!stopping && player.isAlive()) {
            Downed info = downed.get(id);
            if (info != null) {
                finishOff(player, info.source());
            } else if (inCombat(id)) {
                finishOff(player, player.damageSources().genericKill());
            }
        }
        combat.remove(id);
        downed.remove(id);
        revives.remove(id);
        challenges.remove(id);
        endDuel(id);
    }

    private InteractionResult onUseEntity(Player player, Entity target) {
        if (downed.containsKey(player.getUUID())) return InteractionResult.FAIL;
        if (!(player instanceof ServerPlayer helper) || !(target instanceof ServerPlayer patient)
                || !downed.containsKey(patient.getUUID()) || !helper.isShiftKeyDown()) {
            return InteractionResult.PASS;
        }
        long now = System.currentTimeMillis();
        Revive r = revives.get(helper.getUUID());
        if (r == null || !r.target.equals(patient.getUUID())) {
            revives.put(helper.getUUID(), new Revive(patient.getUUID(), now));
        } else {
            r.lastClick = now;
        }
        return InteractionResult.SUCCESS;
    }

    private void tickRevives(MinecraftServer server, long now) {
        for (var it = revives.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Revive r = e.getValue();
            ServerPlayer helper = server.getPlayerList().getPlayer(e.getKey());
            ServerPlayer patient = server.getPlayerList().getPlayer(r.target);
            double range = config.reviveReichweite;
            // Gehaltener Rechtsklick sendet alle 4 Ticks ein neues Paket
            if (helper == null || patient == null || !downed.containsKey(r.target)
                    || !helper.isShiftKeyDown() || helper.level() != patient.level()
                    || helper.distanceToSqr(patient) > range * range || now - r.lastClick > 600) {
                it.remove();
            } else if (now - r.start >= config.reviveSekunden * 1000L) {
                it.remove();
                downed.remove(r.target);
                setFrozen(patient, false);
                patient.setHealth(config.reviveHalbeHerzen);
                patient.sendSystemMessage(Component.literal("Du wurdest wiederbelebt!"));
                helper.sendSystemMessage(Component.literal(patient.getScoreboardName() + " wiederbelebt!"));
            }
        }
    }

    private void onTick(MinecraftServer server) {
        long now = System.currentTimeMillis();
        for (UUID id : List.copyOf(downed.keySet())) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            Downed d = downed.get(id);
            if (p == null || d == null) continue;
            p.setPose(Pose.SWIMMING);
            if (now >= d.until() || isVoid(p)) finishOff(p, d.source());
        }
        tickRevives(server, now);

        for (UUID id : List.copyOf(pendingKicks)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            pendingKicks.remove(id);
            if (p != null) p.connection.disconnect(Component.literal(config.banGrund));
        }

        if (++ticks % 5 == 0) {
            combat.values().removeIf(c -> c.until() <= now);
            challenges.values().removeIf(c -> c.until() <= now);
            for (ServerPlayer p : server.getPlayerList().getPlayers()) showHud(server, p, now);
        }
    }

    private static long seconds(long millis) {
        return Math.max(0, (millis + 999) / 1000);
    }

    private void showHud(MinecraftServer server, ServerPlayer player, long now) {
        UUID id = player.getUUID();
        Data.Entry e = entry(id);

        ResolvableProfile head = null;
        if (e.bounty != null) {
            ServerPlayer target = server.getPlayerList().getPlayer(e.bounty);
            head = target != null
                    ? ResolvableProfile.createResolved(target.getGameProfile())
                    : ResolvableProfile.createUnresolved(e.bountyName);
        }

        Downed d = downed.get(id);
        Revive r = revives.get(id);
        String status = null;
        if (d != null) status = "<Am Boden - " + seconds(d.until() - now) + " sec>";
        else if (r != null) status = "<Wiederbeleben - " + seconds(r.start + config.reviveSekunden * 1000L - now) + " sec>";
        else if (inCombat(id)) status = "<Im Kampf - " + seconds(combat.get(id).until() - now) + " sec>";

        Hud.send(player, e.lives, head, e.bounty != null ? e.bountyName : null, config.kopfgeldPlatzhalter, status);
    }
}
