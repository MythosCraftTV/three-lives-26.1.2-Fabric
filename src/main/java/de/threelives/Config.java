package de.threelives;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class Config {
    public int startLeben = 3;
    public int kampfSekunden = 60;
    public boolean angreiferAuchImKampf = true;
    public int bleedoutSekunden = 300;
    public int reviveSekunden = 3;
    public int reviveHalbeHerzen = 1;
    public double reviveReichweite = 3.5;
    public int duellMaxProSpieler = 2;
    public int duellAnfrageSekunden = 60;
    public int duellCooldownSekunden = 0;
    public boolean kopfgeldPlatzhalter = false;
    public int voidBloeckeUnterWelt = 0;
    public String banGrund = "Du hast alle deine Herzen verloren und bist damit aus dem Projekt ausgeschieden!";
    public String chatBesiegt = "{opfer} wurde im Kampf von {sieger} besiegt";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("three_lives_config.json");

    /** Liest die Config (fehlende Werte = Standard) und schreibt sie vollstaendig zurueck. */
    public static Config load() throws IOException {
        Config config = new Config();
        if (Files.exists(FILE)) {
            Config read = GSON.fromJson(Files.readString(FILE, StandardCharsets.UTF_8), Config.class);
            if (read != null) {
                config = read;
            }
        }
        config.startLeben = Math.max(1, config.startLeben);
        config.reviveHalbeHerzen = Math.max(1, config.reviveHalbeHerzen);
        Files.createDirectories(FILE.getParent());
        Files.writeString(FILE, GSON.toJson(config), StandardCharsets.UTF_8);
        return config;
    }
}
