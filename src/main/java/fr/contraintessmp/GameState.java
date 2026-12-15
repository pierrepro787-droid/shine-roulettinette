package fr.contraintessmp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.contraintessmp.net.ShineNet;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Contrôleur de partie, autoritaire côté serveur : le serveur décide de chaque tirage et de chaque
 * attribution. Les clients ne font qu'afficher (HUD + animation de roulette).
 *
 * Phases : WAITING (chrono) → COUNTDOWN (3, 2, 1) → ROULETTE (animation ~10 s) → attribution → WAITING.
 */
public final class GameState {
    private static final GameState INSTANCE = new GameState();

    public static final int TPS = 20;
    public static final int DRAW_INTERVAL = 10 * 60 * TPS;
    private static final int COUNTDOWN_TICKS = 3 * TPS;
    /** Doit rester aligné sur la durée de l'animation côté client (RouletteOverlay.REVEAL_MS). */
    private static final int ROULETTE_TICKS = 10 * TPS;
    private static final int AUTOSAVE_INTERVAL = 30 * TPS;
    private static final int POOL_SIZE = 14;
    private static final String SAVE_FILE = "shine_roulettinette.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static GameState get() { return INSTANCE; }

    private enum Phase { WAITING, COUNTDOWN, ROULETTE }

    private record Pending(UUID target, String targetName, Rule rule) {}

    private boolean running;
    private boolean started;
    private Phase phase = Phase.WAITING;
    private int phaseTicks;
    private int ticksUntilDraw = DRAW_INTERVAL;
    private long elapsedTicks;
    private long totalDraws;
    private final Map<UUID, List<Rule>> assigned = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();
    private final Random random = new Random();
    private Pending pending;
    private Rule lastDrawnRule;
    private UUID lastTarget;

    /** Un tirage terminé : sert à l'historique (HUD + sauvegarde). */
    private record DrawRecord(String playerName, String ruleId, int level, long atTicks) {}
    private static final int HISTORY_MAX = 100;
    private static final int HISTORY_SYNC = 8;
    /** Si la partie est sauvegardée pendant un tirage non terminé, on relance un compte à rebours court à la reprise. */
    private static final int RESUME_DELAY_TICKS = 5 * TPS;
    private final List<DrawRecord> history = new ArrayList<>();
    private int announcedLevel = 1;
    /** Numéro du tirage en cours : les clients ignorent un paquet déjà reçu avec le même numéro. */
    private long drawSeq;

    private GameState() {}

    public boolean isRunning() { return running; }

    // ------------------------------------------------------------------ cycle de vie

    private void clearAll() {
        running = false;
        started = false;
        phase = Phase.WAITING;
        phaseTicks = 0;
        ticksUntilDraw = DRAW_INTERVAL;
        elapsedTicks = 0;
        totalDraws = 0;
        assigned.clear();
        names.clear();
        pending = null;
        lastDrawnRule = null;
        lastTarget = null;
        history.clear();
        announcedLevel = 1;
        drawSeq = 0;
    }

    /** Sauvegarde puis vide l'état en mémoire (évite toute fuite vers un autre monde dans la même JVM). */
    public void onServerStopping(MinecraftServer server) {
        save(server);
        clearAll();
    }

    public void start(MinecraftServer server) {
        boolean resumed = started;
        if (!started) {
            clearAll();
            started = true;
        }
        running = true;
        phase = Phase.WAITING;
        pending = null;
        announcedLevel = unlockedLevel();
        if (resumed) {
            int s = ticksUntilDraw / TPS;
            broadcast(server, "SHINE ROULETTINETTE",
                "La partie reprend ! Prochain tirage dans " + String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60) + ".",
                Formatting.LIGHT_PURPLE);
        } else {
            broadcast(server, "SHINE ROULETTINETTE", "La partie commence ! Premier tirage dans 10 minutes.", Formatting.LIGHT_PURPLE);
        }
        playSound(server, ShineSounds.VOICE_START, 1.0f);
        sendEvent(server, "start", unlockedLevel());
        syncHud(server);
        save(server);
    }

    public void stop(MinecraftServer server) {
        doStop(server, true);
    }

    /** @param announce true pour une pause « normale » (bannière + voix), false quand un autre événement l'annonce déjà. */
    private void doStop(MinecraftServer server, boolean announce) {
        running = false;
        phase = Phase.WAITING;
        pending = null;
        broadcast(server, "SHINE ROULETTINETTE",
            "La partie est en pause. Les contraintes sont sauvegardées avec le monde ; /shine start pour reprendre.",
            Formatting.RED);
        if (announce) {
            playSound(server, ShineSounds.VOICE_PAUSE, 1.0f);
            sendEvent(server, "pause", unlockedLevel());
        }
        sendRouletteCancel(server);
        syncHud(server);
        save(server);
    }

    public void reset(MinecraftServer server) {
        clearAll();
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.removeStatusEffect(StatusEffects.SLOWNESS);
            player.removeStatusEffect(StatusEffects.BLINDNESS);
        }
        try {
            Files.deleteIfExists(savePath(server));
        } catch (IOException e) {
            ContraintesSmp.LOGGER.error("Impossible de supprimer la sauvegarde Shine Roulettinette", e);
        }
        broadcast(server, "SHINE ROULETTINETTE", "Partie réinitialisée. Toutes les contraintes sont effacées.", Formatting.YELLOW);
        sendRouletteCancel(server);
        syncHud(server);
    }

    // ------------------------------------------------------------------ boucle serveur

    public void tick(MinecraftServer server) {
        if (!running) return;
        if (server.getPlayerManager().getPlayerList().isEmpty()) return;

        elapsedTicks++;
        enforce(server);

        int levelNow = unlockedLevel();
        if (levelNow > announcedLevel) {
            announcedLevel = levelNow;
            onLevelUp(server, levelNow);
        }

        switch (phase) {
            case WAITING -> {
                if (ticksUntilDraw > 0) ticksUntilDraw--;
                if (ticksUntilDraw == 0) {
                    phase = Phase.COUNTDOWN;
                    phaseTicks = COUNTDOWN_TICKS;
                }
            }
            case COUNTDOWN -> {
                if (phaseTicks % TPS == 0 && phaseTicks > 0) {
                    int n = phaseTicks / TPS;
                    broadcastFallback(server, "NOUVELLE CONTRAINTE DANS", Integer.toString(n), Formatting.YELLOW);
                    if (n == COUNTDOWN_TICKS / TPS) playSound(server, ShineSounds.VOICE_COUNTDOWN, 1.0f);
                    syncHud(server);
                }
                if (--phaseTicks <= 0) startRoulette(server);
            }
            case ROULETTE -> {
                if (--phaseTicks <= 0) reveal(server);
            }
        }

        if (elapsedTicks % TPS == 0) syncHud(server);
        if (elapsedTicks % AUTOSAVE_INTERVAL == 0) save(server);
    }

    // ------------------------------------------------------------------ tirage

    /** Choisit le joueur et la contrainte (sans rien attribuer), ou null si plus rien n'est disponible. */
    private Pending pickDraw(MinecraftServer server) {
        List<ServerPlayerEntity> online = server.getPlayerManager().getPlayerList();
        if (online.isEmpty()) return null;
        int maxLevel = unlockedLevel();

        List<ServerPlayerEntity> eligible = online.stream().filter(candidate -> {
            Set<String> owned = ownedIds(candidate.getUuid());
            return RuleCatalog.ALL.stream().anyMatch(rule -> rule.level() <= maxLevel && !owned.contains(rule.id()));
        }).toList();
        if (eligible.isEmpty()) return null;

        ServerPlayerEntity target = eligible.get(random.nextInt(eligible.size()));
        Set<String> owned = ownedIds(target.getUuid());
        List<Rule> available = RuleCatalog.ALL.stream()
            .filter(rule -> rule.level() <= maxLevel && !owned.contains(rule.id()))
            .toList();
        Rule rule = available.get(random.nextInt(available.size()));
        return new Pending(target.getUuid(), target.getName().getString(), rule);
    }

    private void startRoulette(MinecraftServer server) {
        Pending p = pickDraw(server);
        if (p == null) {
            broadcast(server, "ROULETTE ÉPUISÉE",
                "Plus aucune contrainte disponible pour les joueurs connectés dans les niveaux débloqués.", Formatting.RED);
            playSound(server, ShineSounds.VOICE_EXHAUSTED, 1.0f);
            sendEvent(server, "exhausted", unlockedLevel());
            doStop(server, false);
            return;
        }
        pending = p;
        drawSeq++;
        phase = Phase.ROULETTE;
        phaseTicks = ROULETTE_TICKS;

        broadcastFallback(server, "SHINE ROULETTINETTE", "LA ROUE TOURNE !", Formatting.LIGHT_PURPLE);
        playSound(server, ShineSounds.VOICE_SELECT, 1.0f);

        String json = rouletteJson(server, p, false, null);
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (ServerPlayNetworking.canSend(player, ShineNet.RoulettePayload.ID)) {
                ServerPlayNetworking.send(player, new ShineNet.RoulettePayload(json));
            }
        }
        syncHud(server);
    }

    /** Fin de l'animation : on attribue réellement la contrainte. */
    private void reveal(MinecraftServer server) {
        Pending p = pending;
        pending = null;
        phase = Phase.WAITING;
        ticksUntilDraw = DRAW_INTERVAL;
        if (p == null) return;

        Rule rule = p.rule();
        assigned.computeIfAbsent(p.target(), id -> new ArrayList<>()).add(rule);
        names.put(p.target(), p.targetName());
        lastDrawnRule = rule;
        lastTarget = p.target();
        totalDraws++;
        history.add(new DrawRecord(p.targetName(), rule.id(), rule.level(), elapsedTicks));
        while (history.size() > HISTORY_MAX) history.remove(0);

        broadcastTitleLine(server, "LE JOUEUR SÉLECTIONNÉ EST...", p.targetName(), Formatting.GOLD);
        playSound(server, ShineSounds.voiceForLevel(rule.level()), 1.0f);
        for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
            viewer.sendMessage(Text.literal("✦ " + p.targetName() + " reçoit une nouvelle contrainte !")
                .formatted(Formatting.LIGHT_PURPLE, Formatting.BOLD), false);
            viewer.sendMessage(Text.literal("➜ " + rule.name() + "  •  " + RuleCatalog.levelName(rule.level()))
                .formatted(colorFor(rule.level()), Formatting.BOLD), false);
            String label = rule.enforcement() == Rule.Enforcement.MANUAL ? "[DÉFI À RESPECTER] " : "[AUTOMATIQUE] ";
            viewer.sendMessage(Text.literal(label + rule.description()).formatted(Formatting.GRAY), false);
        }

        ServerPlayerEntity target = server.getPlayerManager().getPlayer(p.target());
        if (target != null) applyRule(target, rule);
        syncHud(server);
        save(server);
    }

    public void forceDraw(MinecraftServer server) {
        if (!running) {
            broadcast(server, "SHINE ROULETTINETTE", "Lance d'abord la partie avec /shine start.", Formatting.RED);
            return;
        }
        if (phase != Phase.WAITING) return; // jamais deux tirages en même temps
        startRoulette(server);
    }

    /** Joue l'animation uniquement pour un joueur, sans rien attribuer (test du rendu / préparation du tournage). */
    public void preview(MinecraftServer server, ServerPlayerEntity viewer) {
        List<Rule> all = RuleCatalog.ALL;
        Rule rule = all.get(random.nextInt(all.size()));
        Pending fake = new Pending(viewer.getUuid(), viewer.getName().getString(), rule);
        String json = rouletteJson(server, fake, true, all);
        if (ServerPlayNetworking.canSend(viewer, ShineNet.RoulettePayload.ID)) {
            ServerPlayNetworking.send(viewer, new ShineNet.RoulettePayload(json));
        } else {
            viewer.sendMessage(Text.literal("Le mod doit être installé côté client pour voir la roulette.").formatted(Formatting.RED), false);
        }
    }

    private String rouletteJson(MinecraftServer server, Pending p, boolean preview, List<Rule> poolSource) {
        JsonObject o = new JsonObject();
        o.addProperty("target", p.targetName());
        o.addProperty("rule", p.rule().id());
        o.addProperty("level", p.rule().level());
        o.addProperty("preview", preview);
        o.addProperty("id", preview ? -1L : drawSeq);

        JsonArray players = new JsonArray();
        for (ServerPlayerEntity pl : server.getPlayerManager().getPlayerList()) players.add(pl.getName().getString());
        o.add("players", players);

        List<Rule> source;
        if (poolSource != null) {
            source = new ArrayList<>(poolSource);
        } else {
            int maxLevel = unlockedLevel();
            Set<String> owned = ownedIds(p.target());
            source = new ArrayList<>(RuleCatalog.ALL.stream()
                .filter(r -> r.level() <= maxLevel && !owned.contains(r.id())).toList());
        }
        source.removeIf(r -> r.id().equals(p.rule().id()));
        Collections.shuffle(source, random);
        List<Rule> pool = new ArrayList<>(source.subList(0, Math.min(POOL_SIZE - 1, source.size())));
        pool.add(random.nextInt(pool.size() + 1), p.rule());
        JsonArray poolJson = new JsonArray();
        for (Rule r : pool) poolJson.add(r.id());
        o.add("pool", poolJson);
        return o.toString();
    }

    private void sendRouletteCancel(MinecraftServer server) {
        String json = "{\"cancel\":true}";
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (ServerPlayNetworking.canSend(player, ShineNet.RoulettePayload.ID)) {
                ServerPlayNetworking.send(player, new ShineNet.RoulettePayload(json));
            }
        }
    }

    private Set<String> ownedIds(UUID playerId) {
        Set<String> ids = new HashSet<>();
        for (Rule rule : assigned.getOrDefault(playerId, List.of())) ids.add(rule.id());
        return ids;
    }

    private int unlockedLevel() {
        long minutes = elapsedTicks / (60L * TPS);
        if (minutes < 20) return 1;
        if (minutes < 40) return 2;
        if (minutes < 60) return 3;
        if (minutes < 80) return 4;
        return 5;
    }

    // ------------------------------------------------------------------ application des règles

    private void applyRule(ServerPlayerEntity player, Rule rule) {
        switch (rule.enforcement()) {
            case SLOWNESS -> player.addStatusEffect(new StatusEffectInstance(
                StatusEffects.SLOWNESS, StatusEffectInstance.INFINITE, 0, false, false, true));
            case BLINDNESS -> player.addStatusEffect(new StatusEffectInstance(
                StatusEffects.BLINDNESS, 5 * TPS, 0, false, false, true));
            case LOW_HEALTH -> clampHealth(player);
            default -> { /* la description indique clairement les règles à respecter soi-même */ }
        }
        if (rule.id().equals("drop_held") && !player.getMainHandStack().isEmpty()) {
            player.dropSelectedItem(true);
        }
    }

    private void enforce(MinecraftServer server) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            List<Rule> rules = assigned.getOrDefault(player.getUuid(), List.of());
            if (rules.isEmpty()) continue;
            if (has(rules, Rule.Enforcement.NO_SPRINT) && player.isSprinting()) player.setSprinting(false);
            if (has(rules, Rule.Enforcement.NO_JUMP) && player.getVelocity().y > 0.0 && !player.isTouchingWater()
                && !player.isClimbing() && !player.isFallFlying() && !player.hasVehicle()
                && !player.hasStatusEffect(StatusEffects.LEVITATION)) {
                player.setVelocity(player.getVelocity().x, 0.0, player.getVelocity().z);
            }
            if (has(rules, Rule.Enforcement.NO_SHIELD) && player.isUsingItem()
                && player.getActiveItem().isOf(net.minecraft.item.Items.SHIELD)) player.clearActiveItem();
            if (has(rules, Rule.Enforcement.LOW_HEALTH)) clampHealth(player);
            if (has(rules, Rule.Enforcement.SLOWNESS) && !player.hasStatusEffect(StatusEffects.SLOWNESS)) {
                player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.SLOWNESS, StatusEffectInstance.INFINITE, 0, false, false, true));
            }
        }
    }

    private boolean has(List<Rule> rules, Rule.Enforcement enforcement) {
        return rules.stream().anyMatch(rule -> rule.enforcement() == enforcement);
    }

    private void clampHealth(ServerPlayerEntity player) {
        List<Rule> rules = assigned.getOrDefault(player.getUuid(), List.of());
        float cap = rules.stream().anyMatch(rule -> rule.id().equals("three_hearts")) ? 6.0f
            : rules.stream().anyMatch(rule -> rule.id().equals("five_hearts")) ? 10.0f : 20.0f;
        if (player.getHealth() > cap) player.setHealth(cap);
    }

    // ------------------------------------------------------------------ infos / commandes

    public String statusSummary() {
        return (running ? "En cours" : (started ? "En pause" : "Non démarrée")) + " | niveau " + unlockedLevel()
            + " | joueurs suivis : " + assigned.size() + " | contraintes attribuées : "
            + assigned.values().stream().mapToInt(List::size).sum() + " | tirages : " + totalDraws;
    }

    public List<Text> assignmentLines(MinecraftServer server) {
        List<Text> result = new ArrayList<>();
        result.add(Text.literal("✦ CONTRAINTES ACTIVES — SHINE ROULETTINETTE ✦").formatted(Formatting.LIGHT_PURPLE, Formatting.BOLD));
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            List<Rule> rules = assigned.getOrDefault(player.getUuid(), List.of());
            result.add(Text.literal(player.getName().getString() + " — " + rules.size() + " contrainte(s)")
                .formatted(Formatting.YELLOW, Formatting.BOLD));
            if (rules.isEmpty()) {
                result.add(Text.literal("  Aucune contrainte.").formatted(Formatting.GRAY));
            } else {
                for (Rule rule : rules) {
                    String marker = rule.enforcement() == Rule.Enforcement.MANUAL ? "[MANUEL] " : "[AUTO] ";
                    result.add(Text.literal("  • " + marker + rule.name() + " — " + rule.description())
                        .formatted(colorFor(rule.level())));
                }
            }
        }
        if (server.getPlayerManager().getPlayerList().isEmpty()) result.add(Text.literal("Aucun joueur connecté.").formatted(Formatting.GRAY));
        return result;
    }

    // ------------------------------------------------------------------ synchronisation HUD client

    public void syncHud(MinecraftServer server) {
        JsonObject o = new JsonObject();
        o.addProperty("started", started);
        o.addProperty("running", running);
        o.addProperty("phase", phase.name());
        o.addProperty("ticksLeft", ticksUntilDraw);
        o.addProperty("countdownTicks", phase == Phase.COUNTDOWN ? phaseTicks : 0);
        o.addProperty("level", unlockedLevel());
        o.addProperty("draws", totalDraws);
        o.addProperty("elapsed", elapsedTicks);
        o.addProperty("interval", DRAW_INTERVAL);
        JsonArray hist = new JsonArray();
        for (int i = history.size() - 1; i >= 0 && hist.size() < HISTORY_SYNC; i--) {
            DrawRecord d = history.get(i);
            JsonObject ho = new JsonObject();
            ho.addProperty("name", d.playerName());
            ho.addProperty("rule", d.ruleId());
            ho.addProperty("level", d.level());
            ho.addProperty("at", d.atTicks());
            hist.add(ho);
        }
        o.add("history", hist);
        JsonArray players = new JsonArray();
        for (ServerPlayerEntity pl : server.getPlayerManager().getPlayerList()) {
            names.put(pl.getUuid(), pl.getName().getString());
            JsonObject po = new JsonObject();
            po.addProperty("name", pl.getName().getString());
            JsonArray ids = new JsonArray();
            for (Rule r : assigned.getOrDefault(pl.getUuid(), List.of())) ids.add(r.id());
            po.add("rules", ids);
            players.add(po);
        }
        o.add("players", players);
        String payload = o.toString();

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (ServerPlayNetworking.canSend(player, ShineNet.HudPayload.ID)) {
                ServerPlayNetworking.send(player, new ShineNet.HudPayload(payload));
            } else if (running) {
                // Repli pour un client sans le mod : petite ligne d'actionbar.
                int s = Math.max(0, ticksUntilDraw / TPS);
                player.sendMessage(Text.literal("§d✦ SHINE §e" + String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
                    + " §8| §f" + RuleCatalog.levelName(unlockedLevel())), true);
            }
        }
    }

    // ------------------------------------------------------------------ sauvegarde

    private Path savePath(MinecraftServer server) {
        return server.getSavePath(WorldSavePath.ROOT).resolve(SAVE_FILE);
    }

    /** Écrit l'état dans le dossier du monde (écriture atomique : fichier temporaire puis renommage). */
    public void save(MinecraftServer server) {
        if (!started) return;
        try {
            JsonObject o = new JsonObject();
            o.addProperty("version", 2);
            o.addProperty("state", running ? "RUNNING" : "PAUSED");
            o.addProperty("unlockedLevel", unlockedLevel());
            o.addProperty("elapsedTicks", elapsedTicks);
            // Tirage en cours (compte à rebours ou roulette) non terminé : on le rejouera peu après la reprise.
            o.addProperty("ticksUntilDraw", phase == Phase.WAITING ? ticksUntilDraw : RESUME_DELAY_TICKS);
            o.addProperty("totalDraws", totalDraws);
            if (lastDrawnRule != null) o.addProperty("lastRule", lastDrawnRule.id());
            if (lastTarget != null) o.addProperty("lastTarget", lastTarget.toString());
            JsonObject players = new JsonObject();
            Set<UUID> all = new HashSet<>(assigned.keySet());
            all.addAll(names.keySet());
            for (UUID id : all) {
                JsonObject po = new JsonObject();
                po.addProperty("name", names.getOrDefault(id, ""));
                JsonArray ids = new JsonArray();
                for (Rule r : assigned.getOrDefault(id, List.of())) ids.add(r.id());
                po.add("rules", ids);
                players.add(id.toString(), po);
            }
            o.add("players", players);

            JsonArray hist = new JsonArray();
            for (DrawRecord d : history) {
                JsonObject ho = new JsonObject();
                ho.addProperty("name", d.playerName());
                ho.addProperty("rule", d.ruleId());
                ho.addProperty("level", d.level());
                ho.addProperty("at", d.atTicks());
                hist.add(ho);
            }
            o.add("history", hist);

            Path file = savePath(server);
            Path tmp = file.resolveSibling(SAVE_FILE + ".tmp");
            Files.writeString(tmp, GSON.toJson(o), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            ContraintesSmp.LOGGER.error("Échec de la sauvegarde Shine Roulettinette", e);
        }
    }

    /** Recharge la partie au démarrage du serveur. La partie reste EN PAUSE : /shine start pour reprendre. */
    public void load(MinecraftServer server) {
        clearAll();
        Path file = savePath(server);
        if (!Files.exists(file)) return;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            elapsedTicks = o.get("elapsedTicks").getAsLong();
            ticksUntilDraw = o.get("ticksUntilDraw").getAsInt();
            totalDraws = o.get("totalDraws").getAsLong();
            if (o.has("lastRule")) lastDrawnRule = RuleCatalog.byId(o.get("lastRule").getAsString());
            if (o.has("lastTarget")) lastTarget = UUID.fromString(o.get("lastTarget").getAsString());
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("players").entrySet()) {
                UUID id = UUID.fromString(e.getKey());
                JsonObject po = e.getValue().getAsJsonObject();
                String name = po.get("name").getAsString();
                if (!name.isEmpty()) names.put(id, name);
                List<Rule> rules = new ArrayList<>();
                for (JsonElement r : po.getAsJsonArray("rules")) {
                    Rule rule = RuleCatalog.byId(r.getAsString());
                    if (rule != null) rules.add(rule);
                }
                if (!rules.isEmpty()) assigned.put(id, rules);
            }
            if (o.has("history")) {
                for (JsonElement he : o.getAsJsonArray("history")) {
                    JsonObject ho = he.getAsJsonObject();
                    if (RuleCatalog.byId(ho.get("rule").getAsString()) == null) continue;
                    history.add(new DrawRecord(ho.get("name").getAsString(), ho.get("rule").getAsString(),
                        ho.get("level").getAsInt(), ho.get("at").getAsLong()));
                }
            }
            started = true;
            running = false;
            announcedLevel = unlockedLevel();
            ContraintesSmp.LOGGER.info("Partie Shine Roulettinette restaurée : {} tirage(s), {} joueur(s). En pause jusqu'à /shine start.",
                totalDraws, assigned.size());
        } catch (IOException | RuntimeException e) {
            ContraintesSmp.LOGGER.error("Sauvegarde Shine Roulettinette illisible, partie ignorée", e);
            clearAll();
        }
    }

    // ------------------------------------------------------------------ événements de partie

    private void onLevelUp(MinecraftServer server, int level) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.sendMessage(Text.literal("✦ NIVEAU " + level + " DÉBLOQUÉ : " + RuleCatalog.levelName(level))
                .formatted(colorFor(level), Formatting.BOLD), false);
        }
        sendEvent(server, "levelup", level);
        save(server);
    }

    /** Envoie un événement (bannière + son) aux clients qui ont le mod. */
    private void sendEvent(MinecraftServer server, String type, int level) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("level", level);
        String json = o.toString();
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (ServerPlayNetworking.canSend(player, ShineNet.EventPayload.ID)) {
                ServerPlayNetworking.send(player, new ShineNet.EventPayload(json));
            }
        }
    }

    /** Message de chat réservé aux joueurs sans le mod (les autres voient l'animation à l'écran). */
    private void broadcastFallback(MinecraftServer server, String title, String subtitle, Formatting color) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (ServerPlayNetworking.canSend(player, ShineNet.HudPayload.ID)) continue;
            player.sendMessage(Text.literal("━━━━━━━━ " + title + " ━━━━━━━━").formatted(color, Formatting.BOLD), false);
            player.sendMessage(Text.literal("                 " + subtitle).formatted(color, Formatting.BOLD), false);
        }
    }

    // ------------------------------------------------------------------ utilitaires de messages

    private void broadcastTitleLine(MinecraftServer server, String title, String subtitle, Formatting color) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.sendMessage(Text.literal("━━━━━━━━ " + title + " ━━━━━━━━").formatted(color, Formatting.BOLD), false);
            player.sendMessage(Text.literal("                 " + subtitle).formatted(color, Formatting.BOLD), false);
        }
    }

    private void broadcast(MinecraftServer server, String title, String message, Formatting color) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.sendMessage(Text.literal("━━━━━━━━ " + title + " ━━━━━━━━").formatted(color, Formatting.BOLD), false);
            player.sendMessage(Text.literal(message).formatted(Formatting.GRAY), false);
        }
    }

    private void playSound(MinecraftServer server, SoundEvent sound, float pitch) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.playSoundToPlayer(sound, SoundCategory.MASTER, 0.8f, pitch);
        }
    }

    private Formatting colorFor(int level) {
        return switch (level) {
            case 1 -> Formatting.GREEN;
            case 2 -> Formatting.YELLOW;
            case 3 -> Formatting.GOLD;
            case 4 -> Formatting.RED;
            default -> Formatting.DARK_RED;
        };
    }
}
