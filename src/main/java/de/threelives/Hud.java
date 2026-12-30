package de.threelives;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.UUID;

/** Baut die Actionbar: oben Kopf und Timer, darunter die Herz-Grafik aus dem Resource Pack. */
final class Hud {
    private static final int[] STEPS = {256, 128, 64, 32, 16, 8, 4, 2, 1};
    private static final int GLYPH_ADVANCE = 23;

    static void send(ServerPlayer player, int lives, ResolvableProfile head, String bountyName,
                     boolean placeholder, String status) {
        boolean bedrock = isBedrock(player.getUUID());
        MutableComponent line = Component.empty();
        int width = 0;

        if (bountyName != null) {
            if (bedrock) {
                line.append("Kopfgeld: " + bountyName);
            } else {
                line.append(Component.object(new PlayerSprite(head, true)));
                width += 8;
            }
        } else if (placeholder) {
            line.append(Component.literal("?").withStyle(ChatFormatting.DARK_GRAY));
            width += 6;
        }
        if (status != null) {
            String text = "  " + status;
            line.append(Component.literal(text).withStyle(ChatFormatting.RED));
            width += textWidth(text);
        }
        if (lives > 3) {
            String extra = "  +" + (lives - 3);
            line.append(Component.literal(extra).withStyle(ChatFormatting.GOLD));
            width += textWidth(extra);
        }

        if (lives > 0) {
            String glyph = String.valueOf((char) (0xE300 + Math.min(lives, 3) - 1));
            Component hearts = Component.literal(glyph)
                    .withStyle(style -> style.withColor(ChatFormatting.WHITE).withShadowColor(0));
            if (bedrock) {
                if (!line.getString().isEmpty()) line.append("\n");
                line.append(hearts);
            } else {
                // Gesamtbreite 0, damit die Herzen immer exakt in der Mitte stehen
                int back = -11 - (width - width / 2);
                line.append(space(back)).append(hearts).append(space(-back - GLYPH_ADVANCE));
            }
        }
        player.sendOverlayMessage(line);
    }

    /** Verschiebe-Zeichen aus dem Resource Pack (U+E310.. links, U+E320.. rechts). */
    private static String space(int pixels) {
        StringBuilder result = new StringBuilder();
        int base = pixels < 0 ? 0xE310 : 0xE320;
        int rest = Math.abs(pixels);
        for (int i = 0; i < STEPS.length; i++) {
            while (rest >= STEPS[i]) {
                result.append((char) (base + i));
                rest -= STEPS[i];
            }
        }
        return result.toString();
    }

    /** Breite in der Standard-Schrift. */
    private static int textWidth(String text) {
        int width = 0;
        for (char c : text.toCharArray()) {
            width += switch (c) {
                case 'i', '!', '.', ':' -> 2;
                case 'l' -> 3;
                case ' ', 't', 'I' -> 4;
                case 'f', 'k', '<', '>' -> 5;
                default -> 6;
            };
        }
        return width;
    }

    /** Geyser/Floodgate ohne feste Abhaengigkeit erkennen. */
    private static boolean isBedrock(UUID id) {
        if (id.getMostSignificantBits() == 0) return true; // Floodgate-UUID
        try {
            Class<?> api = Class.forName("org.geysermc.geyser.api.GeyserApi");
            Object instance = api.getMethod("api").invoke(null);
            return instance != null && (boolean) api.getMethod("isBedrockPlayer", UUID.class).invoke(instance, id);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }
}
