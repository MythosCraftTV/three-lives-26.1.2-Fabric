package de.threelives;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class Data {
    public static class Entry {
        public String name = "";
        public int lives;
        public int duelsUsed;
        public UUID bounty;
        public String bountyName;
    }

    public Map<UUID, Entry> players = new HashMap<>();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("three_lives.json");

    public static Data load() {
        if (!Files.exists(FILE)) {
            return new Data();
        }
        try {
            String json = Files.readString(FILE, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.has("players")) {
                return GSON.fromJson(root, Data.class);
            }
            // Altes Format (UUID -> Leben) uebernehmen
            Data data = new Data();
            for (var e : root.entrySet()) {
                Entry entry = new Entry();
                entry.lives = e.getValue().getAsInt();
                data.players.put(UUID.fromString(e.getKey()), entry);
            }
            return data;
        } catch (IOException e) {
            throw new UncheckedIOException("Konnte three_lives.json nicht lesen", e);
        }
    }

    public void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Path temp = FILE.resolveSibling("three_lives.json.tmp");
            Files.writeString(temp, GSON.toJson(this), StandardCharsets.UTF_8);
            Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            System.err.println("[Three Lives] Speichern fehlgeschlagen: " + e.getMessage());
        }
    }
}
