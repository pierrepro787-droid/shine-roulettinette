package fr.contraintessmp.client;

import fr.contraintessmp.Rule;
import fr.contraintessmp.RuleCatalog;
import fr.contraintessmp.ShineSounds;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * HUD graphique rose et jaune, style cartoon :
 * panneau chrono (timer + temps écoulé + niveau), joueurs et icônes de contraintes, historique des tirages,
 * onglet détaillé en maintenant la touche de liste des joueurs (Tab), annonce avant tirage, gros 3-2-1 et bannières.
 */
final class ShineHud {
    private ShineHud() {}

    private static final int PANEL_W = 224;
    private static final int PANEL_H = 60;
    private static final int LIST_W = 150;
    private static final int HIST_W = 150;

    static void render(DrawContext c, RenderTickCounter tick) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.options.hudHidden) return;
        TextRenderer tr = mc.textRenderer;
        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        String me = mc.player.getName().getString();

        if (ClientState.started) {
            boolean tab = mc.options.playerListKey.isPressed();
            audioCues();
            if (ClientState.showHud && !tab) {
                drawTimerPanel(c, tr, sw);
                drawPlayerList(c, tr, sw, me);
                drawHistory(c, tr, sw);
            }
            if (tab) drawTabPanel(c, tr, sw, sh, me, mc);
            boolean bannerShown = ClientState.banner != null && ClientState.banner.active();
            if (!bannerShown) drawPreDrawBanner(c, tr, sw);
            drawCountdown(c, tr, sw, sh);
        }
        drawEventBanner(c, tr, sw);
        RouletteOverlay.render(c, tr, sw, sh);
    }

    // ------------------------------------------------------------------ sons synchronisés avec l'affichage

    /** Bips du 3-2-1 et alertes « tirage imminent » (à 30 s et à 10 s). Jouées côté client, une seule fois chacune. */
    private static void audioCues() {
        if (!ClientState.running) {
            ClientState.lastRemSec = -1;
            ClientState.lastCountdownN = 0;
            return;
        }
        if (ClientState.phase.equals("COUNTDOWN")) {
            int n = (int) Math.ceil(ClientState.countdownMs() / 1000.0);
            if (n > 0 && n != ClientState.lastCountdownN) {
                ClientState.lastCountdownN = n;
                ShineAudio.play(ShineSounds.SFX_COUNTDOWN, 0.85f + (3 - n) * 0.2f);
            }
            ClientState.lastRemSec = -1;
            return;
        }
        ClientState.lastCountdownN = 0;
        if (ClientState.phase.equals("WAITING")) {
            int cur = (int) (ClientState.remainingMs() / 1000);
            int prev = ClientState.lastRemSec;
            if (prev >= 0) {
                if (prev > 30 && cur <= 30) ShineAudio.play(ShineSounds.SFX_ANNOUNCE, 1.0f);
                else if (prev > 10 && cur <= 10) ShineAudio.play(ShineSounds.SFX_ANNOUNCE, 1.25f);
            }
            ClientState.lastRemSec = cur;
        } else {
            ClientState.lastRemSec = -1;
        }
    }

    // ------------------------------------------------------------------ panneau principal

    private static void drawTimerPanel(DrawContext c, TextRenderer tr, int sw) {
        int x = (sw - PANEL_W) / 2;
        int y = 4;
        int lvl = ClientState.level;
        int lc = Levels.color(lvl);
        Gfx.cartoonBox(c, x, y, PANEL_W, PANEL_H, Gfx.alpha(Gfx.PLUM, 0.92f), Gfx.PINK);
        c.fill(x + 4, y + 5, x + PANEL_W - 4, y + 7, Gfx.YELLOW); // liseré jaune du haut

        // Mascotte dans un cadre à la couleur du niveau
        Gfx.box(c, x + 6, y + 10, 38, 38, Gfx.PLUM_LIGHT, lc);
        Gfx.mascot(c, x + 9, y + 13, 32, panelMood(), false, 1f);

        Gfx.text(c, tr, "SHINE ROULETTINETTE", x + 50, y + 10, 0.8f, Gfx.PINK_LIGHT, true);

        // Niveau (emblème + nom + losanges)
        Gfx.item(c, Levels.emblem(lvl), x + PANEL_W - 20, y + 8, 12);
        Gfx.textRight(c, tr, RuleCatalog.levelName(lvl), x + PANEL_W - 22, y + 11, 0.75f, lc, true);
        Gfx.levelPips(c, x + PANEL_W - 8, y + 21, lvl, 1f);

        String label = "PROCHAIN TIRAGE";
        String main;
        int mainColor = Gfx.YELLOW;
        if (!ClientState.running) {
            main = "EN PAUSE";
            mainColor = Gfx.PINK;
            label = "PARTIE SUSPENDUE";
        } else if (ClientState.phase.equals("COUNTDOWN")) {
            main = "TIRAGE !";
            label = "ÇA Y EST";
        } else if (ClientState.phase.equals("ROULETTE")) {
            main = "ROULETTE";
            mainColor = Gfx.PINK_LIGHT;
            label = "EN COURS";
        } else {
            long s = ClientState.remainingMs() / 1000;
            main = String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60);
        }
        Gfx.text(c, tr, label, x + 50, y + 21, 0.62f, Gfx.GRAY, false);
        Gfx.outlined(c, tr, main, x + 50, y + 29, 1.6f, mainColor, Gfx.OUTLINE);

        // Temps écoulé + prochain niveau, à droite
        Gfx.textRight(c, tr, "Partie  " + Gfx.time(ClientState.elapsedNowTicks()), x + PANEL_W - 8, y + 31, 0.75f, Gfx.WHITE, true);
        String next = ClientState.level >= 5 ? "NIVEAU MAXIMUM"
            : "Niveau suivant  " + Gfx.time(ClientState.ticksToNextLevel());
        Gfx.textRight(c, tr, next, x + PANEL_W - 8, y + 41, 0.62f, Gfx.GRAY, false);

        // Rappel de la cadence + barre de progression
        Gfx.text(c, tr, "Nouvelle contrainte toutes les " + ClientState.intervalMinutes() + " min", x + 50, y + 44, 0.62f,
            Gfx.PINK_LIGHT, false);
        int bx = x + 50, by = y + PANEL_H - 9, bw = PANEL_W - 50 - 8;
        c.fill(bx - 1, by - 1, bx + bw + 1, by + 5, Gfx.OUTLINE);
        c.fill(bx, by, bx + bw, by + 4, Gfx.PLUM_LIGHT);
        float ratio;
        if (ClientState.running && ClientState.phase.equals("WAITING")) {
            ratio = 1f - ClientState.remainingMs() / (float) (ClientState.intervalTicks * 50L);
        } else if (!ClientState.running) {
            ratio = 1f - ClientState.ticksLeft / (float) ClientState.intervalTicks;
        } else {
            ratio = 1f;
        }
        int filled = Math.round(bw * Gfx.clamp01(ratio));
        if (filled > 0) Gfx.gradientBar(c, bx, by, filled, 4, 1f);
    }

    /** Expression de la mascotte dans le panneau, selon l'état de la partie. */
    private static Gfx.Mood panelMood() {
        if (!ClientState.running) return Gfx.Mood.ANGRY;           // partie en pause : elle s'impatiente
        return switch (ClientState.phase) {
            case "COUNTDOWN" -> Gfx.Mood.MISCHIEVOUS;
            case "ROULETTE" -> Gfx.Mood.SURPRISED;
            default -> ClientState.level >= 5 ? Gfx.Mood.CHAOS : Gfx.Mood.HAPPY;
        };
    }

    // ------------------------------------------------------------------ liste des joueurs + icônes de contraintes

    private static void drawPlayerList(DrawContext c, TextRenderer tr, int sw, String me) {
        if (ClientState.players.isEmpty()) return;
        int x = 6;
        int y = (sw - PANEL_W) / 2 < x + LIST_W + 8 ? PANEL_H + 10 : 6;
        int rows = Math.min(ClientState.players.size(), 8);
        int rowH = 26;
        int h = 18 + rows * rowH + 3;

        Gfx.cartoonBox(c, x, y, LIST_W, h, Gfx.alpha(Gfx.PLUM, 0.86f), Gfx.PINK_DARK);
        Gfx.text(c, tr, "JOUEURS", x + 7, y + 6, 0.8f, Gfx.PINK, true);
        Gfx.textRight(c, tr, "[" + ShineClient.hudKeyLabel() + "] masquer  [Tab] détail", x + LIST_W - 6, y + 7, 0.55f, Gfx.GRAY, false);
        c.fill(x + 5, y + 15, x + LIST_W - 5, y + 16, Gfx.YELLOW_DARK);

        int ly = y + 19;
        for (int i = 0; i < rows; i++) {
            ClientState.PlayerEntry p = ClientState.players.get(i);
            boolean isMe = p.name().equals(me);
            if (isMe) c.fill(x + 3, ly - 1, x + 5, ly + rowH - 5, Gfx.YELLOW);
            String name = tr.trimToWidth(p.name(), (int) ((LIST_W - 44) / 0.85f));
            Gfx.text(c, tr, name, x + 8, ly, 0.85f, isMe ? Gfx.YELLOW : Gfx.WHITE, true);
            Gfx.textRight(c, tr, p.rules().size() + (p.rules().size() > 1 ? " contraintes" : " contrainte"),
                x + LIST_W - 7, ly + 1, 0.62f, Gfx.PINK_LIGHT, true);

            if (p.rules().isEmpty()) {
                Gfx.text(c, tr, "Aucune contrainte", x + 8, ly + 12, 0.65f, Gfx.GRAY, false);
            } else {
                drawIconRow(c, tr, p.rules(), x + 8, ly + 11, (LIST_W - 16), 10);
            }
            ly += rowH;
        }
        if (ClientState.players.size() > rows) {
            Gfx.text(c, tr, "+" + (ClientState.players.size() - rows) + " joueur(s)", x + 8, ly - 2, 0.6f, Gfx.GRAY, false);
        }
    }

    /** Rangée d'icônes de contraintes : fond et base à la couleur du niveau ; « +n » si trop nombreuses. */
    private static void drawIconRow(DrawContext c, TextRenderer tr, List<String> ids, int x, int y, int maxW, int size) {
        int step = size + 3;
        int fit = Math.max(1, maxW / step);
        boolean overflow = ids.size() > fit;
        int shown = overflow ? fit - 1 : ids.size();
        for (int j = 0; j < shown; j++) {
            String id = ids.get(j);
            Rule rule = RuleCatalog.byId(id);
            int lvl = rule != null ? rule.level() : 1;
            int ix = x + j * step;
            c.fill(ix - 1, y - 1, ix + size + 1, y + size + 1, Gfx.OUTLINE);
            c.fill(ix, y, ix + size, y + size, Levels.dark(lvl));
            Gfx.item(c, RuleIcons.stack(id), ix, y, size);
            c.fill(ix, y + size - 1, ix + size, y + size + 1, Levels.color(lvl));
        }
        if (overflow) {
            Gfx.text(c, tr, "+" + (ids.size() - shown), x + shown * step + 1, y + 1, 0.8f, Gfx.YELLOW, true);
        }
    }

    // ------------------------------------------------------------------ historique des derniers tirages

    private static void drawHistory(DrawContext c, TextRenderer tr, int sw) {
        int w = HIST_W;
        int x = sw - w - 6;
        int y = (sw + PANEL_W) / 2 > x - 8 ? PANEL_H + 10 : 6;
        List<ClientState.HistoryEntry> hs = ClientState.history;
        int rows = Math.min(hs.size(), 5);
        int h = 18 + Math.max(1, rows) * 14 + 3;

        Gfx.cartoonBox(c, x, y, w, h, Gfx.alpha(Gfx.PLUM, 0.86f), Gfx.PINK_DARK);
        Gfx.text(c, tr, "DERNIERS TIRAGES", x + 7, y + 6, 0.8f, Gfx.PINK, true);
        c.fill(x + 5, y + 15, x + w - 5, y + 16, Gfx.YELLOW_DARK);

        int ly = y + 19;
        if (rows == 0) {
            Gfx.text(c, tr, "Aucun tirage pour l'instant", x + 8, ly + 2, 0.7f, Gfx.GRAY, false);
            return;
        }
        for (int i = 0; i < rows; i++) {
            ClientState.HistoryEntry e = hs.get(i);
            Rule rule = RuleCatalog.byId(e.ruleId());
            int lvl = rule != null ? rule.level() : e.level();
            c.fill(x + 6, ly - 1, x + 18, ly + 11, Gfx.OUTLINE);
            c.fill(x + 7, ly, x + 17, ly + 10, Levels.dark(lvl));
            Gfx.item(c, RuleIcons.stack(e.ruleId()), x + 7, ly, 10);
            String line = e.player() + " : " + (rule != null ? rule.name() : e.ruleId());
            Gfx.text(c, tr, tr.trimToWidth(line, (int) ((w - 30) / 0.7f)), x + 22, ly + 1, 0.7f, Levels.color(lvl), true);
            ly += 14;
        }
    }

    // ------------------------------------------------------------------ onglet détaillé (maintenir Tab)

    private static void drawTabPanel(DrawContext c, TextRenderer tr, int sw, int sh, String me, MinecraftClient mc) {
        int listed = mc.getNetworkHandler() != null ? mc.getNetworkHandler().getPlayerList().size() : 1;
        int w = Math.min(sw - 16, 340);
        int x = (sw - w) / 2;
        // Se place sous la liste des joueurs de Minecraft (qui s'affiche aussi en maintenant Tab)
        int y = Math.max(8, Math.min(16 + Math.min(listed, 20) * 9 + 10, sh - 130));

        List<String> mine = ClientState.rulesOf(me);
        List<ClientState.PlayerEntry> others = new ArrayList<>();
        int groupTotal = 0;
        for (ClientState.PlayerEntry p : ClientState.players) {
            groupTotal += p.rules().size();
            if (!p.name().equals(me)) others.add(p);
        }

        int avail = sh - y - 8;
        int othersRows = Math.min(others.size(), 4);
        int othersH = others.isEmpty() ? 0 : 14 + othersRows * 14;
        int rowH = 21;
        int maxMine = Math.max(1, (avail - 40 - othersH) / rowH);
        int shown = Math.min(mine.size(), maxMine);
        boolean cut = mine.size() > shown;
        int h = 38 + Math.max(1, shown) * rowH + (cut ? 10 : 0) + othersH + 6;

        Gfx.cartoonBox(c, x, y, w, h, Gfx.alpha(Gfx.PLUM, 0.95f), Gfx.PINK);
        c.fill(x + 4, y + 5, x + w - 4, y + 7, Gfx.YELLOW);
        Gfx.text(c, tr, "MES CONTRAINTES", x + 9, y + 10, 1.0f, Gfx.PINK, true);
        Gfx.text(c, tr, "(" + mine.size() + " cumulée" + (mine.size() > 1 ? "s" : "") + ")", x + 9 + tr.getWidth("MES CONTRAINTES") + 6, y + 11, 0.8f, Gfx.YELLOW, true);
        int lc = Levels.color(ClientState.level);
        Gfx.item(c, Levels.emblem(ClientState.level), x + w - 20, y + 9, 12);
        Gfx.textRight(c, tr, "NIVEAU " + ClientState.level + "  " + RuleCatalog.levelName(ClientState.level), x + w - 22, y + 12, 0.75f, lc, true);

        String timer;
        if (!ClientState.running) {
            timer = "Partie en pause";
        } else if (ClientState.phase.equals("WAITING")) {
            long s = ClientState.remainingMs() / 1000;
            timer = "Prochain tirage dans " + String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60);
        } else {
            timer = "Tirage en cours";
        }
        Gfx.text(c, tr, timer + "   •   nouvelle contrainte toutes les " + ClientState.intervalMinutes() + " min   •   partie "
            + Gfx.time(ClientState.elapsedNowTicks()), x + 9, y + 24, 0.7f, Gfx.PINK_LIGHT, true);
        c.fill(x + 5, y + 34, x + w - 5, y + 35, Gfx.YELLOW_DARK);

        int ry = y + 38;
        if (mine.isEmpty()) {
            Gfx.text(c, tr, "Aucune contrainte pour l'instant. Profites-en !", x + 12, ry + 6, 0.85f, Gfx.GRAY, false);
            ry += rowH;
        } else {
            for (int i = 0; i < shown; i++) {
                String id = mine.get(i);
                Rule rule = RuleCatalog.byId(id);
                int lvl = rule != null ? rule.level() : 1;
                int col = Levels.color(lvl);
                c.fill(x + 6, ry, x + 9, ry + rowH - 3, col);
                c.fill(x + 12, ry, x + 30, ry + 18, Gfx.OUTLINE);
                c.fill(x + 13, ry + 1, x + 29, ry + 17, Levels.dark(lvl));
                Gfx.item(c, RuleIcons.stack(id), x + 13, ry + 1, 16);
                String name = rule != null ? rule.name() : id;
                Gfx.text(c, tr, tr.trimToWidth(name, (int) ((w - 150) / 0.95f)), x + 35, ry + 1, 0.95f, col, true);
                boolean auto = rule != null && rule.enforcement() != Rule.Enforcement.MANUAL;
                Gfx.textRight(c, tr, "NIV." + lvl + "  " + (auto ? "AUTO" : "DÉFI"), x + w - 8, ry + 2, 0.68f, Levels.light(lvl), true);
                String desc = rule != null ? rule.description() : "";
                Gfx.text(c, tr, tr.trimToWidth(desc, (int) ((w - 45) / 0.7f)), x + 35, ry + 11, 0.7f, Gfx.GRAY, false);
                ry += rowH;
            }
            if (cut) {
                Gfx.text(c, tr, "… et " + (mine.size() - shown) + " autre(s) contrainte(s)", x + 12, ry, 0.7f, Gfx.YELLOW, true);
                ry += 10;
            }
        }

        if (!others.isEmpty()) {
            c.fill(x + 5, ry + 1, x + w - 5, ry + 2, Gfx.YELLOW_DARK);
            Gfx.text(c, tr, "GROUPE : " + groupTotal + " contrainte" + (groupTotal > 1 ? "s" : "") + " au total", x + 9, ry + 5, 0.72f, Gfx.PINK, true);
            int oy = ry + 15;
            for (int i = 0; i < othersRows; i++) {
                ClientState.PlayerEntry p = others.get(i);
                Gfx.text(c, tr, tr.trimToWidth(p.name(), 80), x + 9, oy + 2, 0.8f, Gfx.WHITE, true);
                if (p.rules().isEmpty()) {
                    Gfx.text(c, tr, "—", x + 95, oy + 2, 0.8f, Gfx.GRAY, false);
                } else {
                    drawIconRow(c, tr, p.rules(), x + 95, oy, w - 105, 10);
                }
                oy += 14;
            }
        }
    }

    // ------------------------------------------------------------------ annonce avant tirage + 3-2-1

    /** Bandeau clignotant dans les 30 dernières secondes avant le tirage. */
    private static void drawPreDrawBanner(DrawContext c, TextRenderer tr, int sw) {
        if (!ClientState.running || !ClientState.phase.equals("WAITING")) return;
        long s = ClientState.remainingMs() / 1000;
        if (s > 30 || ClientState.remainingMs() <= 0) return;
        boolean urgent = s <= 10;
        int w = 220, h = 24;
        int x = (sw - w) / 2;
        int y = ClientState.showHud ? PANEL_H + 10 : 8;
        float p = (float) (Math.sin(System.currentTimeMillis() / (urgent ? 110.0 : 240.0)) + 1.0) / 2f;
        int accent = Gfx.lerp(Gfx.PINK_DARK, urgent ? 0xFFFF3B3B : Gfx.YELLOW, p);
        Gfx.cartoonBox(c, x, y, w, h, Gfx.alpha(Gfx.PLUM, 0.92f), accent);
        Gfx.mascot(c, x + 5, y + 3, 18, urgent ? Gfx.Mood.SCARED : Gfx.Mood.MISCHIEVOUS, false, 1f);
        String msg = urgent ? "PRÉPAREZ-VOUS !  " + s + "s" : "TIRAGE DANS " + s + " SECONDES";
        Gfx.textCentered(c, tr, msg, x + w / 2f + 10, y + 8, 1.0f, urgent ? Gfx.YELLOW : Gfx.PINK_LIGHT, true);
    }

    /** Gros compte à rebours 3-2-1 plein écran avec contour, pulsation et onde de choc. */
    private static void drawCountdown(DrawContext c, TextRenderer tr, int sw, int sh) {
        if (!ClientState.running || !ClientState.phase.equals("COUNTDOWN")) return;
        long ms = ClientState.countdownMs();
        int n = (int) Math.ceil(ms / 1000.0);
        if (n <= 0) return;
        float frac = (ms % 1000) / 1000f; // 1 → 0 pendant chaque seconde
        if (ms % 1000 == 0) frac = 1f;

        c.fill(0, 0, sw, sh, Gfx.alpha(0xFF1A0715, 0.38f));

        int cx = sw / 2;
        int cy = sh / 2 - 36;
        int numColor = switch (n) {
            case 3 -> Gfx.YELLOW;
            case 2 -> 0xFFFF9A1F;
            default -> 0xFFFF4F7B;
        };

        // Onde de choc : un cadre qui grandit et s'efface à chaque seconde
        float grow = 1f - frac;
        int half = (int) (34 + grow * 120);
        int ringCol = Gfx.alpha(numColor, frac * 0.8f);
        c.drawBorder(cx - half, cy + 28 - half, half * 2, half * 2, ringCol);
        c.drawBorder(cx - half + 2, cy + 28 - half + 2, half * 2 - 4, half * 2 - 4, Gfx.alpha(ringCol, 0.6f));

        Gfx.outlinedCentered(c, tr, "NOUVELLE CONTRAINTE DANS", cx, cy - 30, 1.4f, Gfx.PINK_LIGHT, Gfx.OUTLINE);

        float scale = 6f + 4f * frac;
        String num = Integer.toString(n);
        float w = tr.getWidth(num) * scale;
        float h = 8f * scale;
        // ombre rose décalée puis chiffre contouré, centré en hauteur autour de cy + 28
        Gfx.text(c, tr, num, cx - w / 2f + scale * 0.6f, cy + 28 - h / 2f + scale * 0.6f, scale, Gfx.PINK_DARK, false);
        Gfx.outlinedCentered(c, tr, num, cx, cy + 28 - h / 2f, scale, numColor, Gfx.OUTLINE);

        Gfx.Mood mood = n == 1 ? Gfx.Mood.SURPRISED : Gfx.Mood.MISCHIEVOUS;
        int bob = (int) Math.round(Math.sin(System.currentTimeMillis() / 120.0) * 3.0);
        Gfx.mascot(c, cx + 70, cy + bob, 60, mood, true, 1f);
        Gfx.mascot(c, cx - 130, cy - bob, 60, mood, true, 1f);
    }

    // ------------------------------------------------------------------ bannière d'événement

    private static void drawEventBanner(DrawContext c, TextRenderer tr, int sw) {
        ClientState.Banner b = ClientState.banner;
        if (b == null) return;
        if (!b.active()) {
            ClientState.banner = null;
            return;
        }
        long t = System.currentTimeMillis() - b.start;
        float offset = 0f;
        if (t < 350) {
            float k = t / 350f;
            float eased = 1f - (float) Math.pow(1f - k, 3);
            offset = -(1f - eased) * 90f;
        } else if (t > b.durationMs - 400) {
            offset = -((t - (b.durationMs - 400)) / 400f) * 90f;
        }
        int w = 272, h = 58;
        int x = (sw - w) / 2;
        int y = (ClientState.showHud ? PANEL_H + 10 : 10) + Math.round(offset);
        if (b.shake) x += (int) Math.round(Math.sin(t / 28.0) * 2.0);

        Gfx.cartoonBox(c, x, y, w, h, Gfx.alpha(Gfx.PLUM, 0.96f), b.color);
        c.fill(x + 4, y + 5, x + w - 4, y + 7, b.color);
        Gfx.box(c, x + 8, y + 9, 42, 42, Gfx.PLUM_LIGHT, b.color);
        Gfx.mascot(c, x + 10, y + 11, 38, b.mood, true, 1f);
        float tx = x + 58;
        String title = tr.trimToWidth(b.title, (int) ((w - 66) / 1.1f));
        Gfx.outlined(c, tr, title, tx, y + 14, 1.1f, b.color, Gfx.OUTLINE);
        Gfx.text(c, tr, tr.trimToWidth(b.sub, (int) ((w - 66) / 0.85f)), tx, y + 32, 0.85f, Gfx.WHITE, true);
    }
}
