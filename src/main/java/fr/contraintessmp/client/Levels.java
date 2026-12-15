package fr.contraintessmp.client;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;

import java.util.HashMap;
import java.util.Map;

/** Identité visuelle des cinq niveaux : couleur, ton, accroche et emblème (objet Minecraft). */
final class Levels {
    private Levels() {}

    private static final Map<Integer, ItemStack> EMBLEMS = new HashMap<>();

    /** Couleur principale. Le niveau Chaos « respire » (pulsation rouge sombre). */
    static int color(int level) {
        return switch (clamp(level)) {
            case 1 -> 0xFF3DDC5A;   // Facile : vert
            case 2 -> 0xFFC6E03A;   // Modéré : jaune-vert
            case 3 -> 0xFFFF9A1F;   // Difficile : orange
            case 4 -> 0xFFFF3B3B;   // Extrême : rouge
            default -> {            // Chaos : rouge foncé pulsant
                float p = (float) (Math.sin(System.currentTimeMillis() / 260.0) + 1.0) / 2f;
                yield Gfx.lerp(0xFF8E0F1A, 0xFFD2434F, p * 0.6f);
            }
        };
    }

    static int dark(int level) {
        return switch (clamp(level)) {
            case 1 -> 0xFF14602B;
            case 2 -> 0xFF5E6C0E;
            case 3 -> 0xFF8A4600;
            case 4 -> 0xFF7A0F0F;
            default -> 0xFF2E0307;
        };
    }

    static int light(int level) {
        return switch (clamp(level)) {
            case 1 -> 0xFFA6F5B5;
            case 2 -> 0xFFE8F59A;
            case 3 -> 0xFFFFD08A;
            case 4 -> 0xFFFF9A9A;
            default -> 0xFFE8707B;
        };
    }

    static String tagline(int level) {
        return switch (clamp(level)) {
            case 1 -> "Tranquille, on s'échauffe";
            case 2 -> "Ça commence à se corser";
            case 3 -> "Aïe, ça va piquer !";
            case 4 -> "Danger : sortez les mouchoirs";
            default -> "C'EST LE CHAOS TOTAL !";
        };
    }

    static ItemStack emblem(int level) {
        return EMBLEMS.computeIfAbsent(clamp(level), l -> new ItemStack(emblemItem(l)));
    }

    private static Item emblemItem(int level) {
        return switch (level) {
            case 1 -> Items.EMERALD;
            case 2 -> Items.LIME_DYE;
            case 3 -> Items.BLAZE_POWDER;
            case 4 -> Items.TNT;
            default -> Items.WITHER_SKELETON_SKULL;
        };
    }

    private static int clamp(int level) { return Math.max(1, Math.min(5, level)); }
}
