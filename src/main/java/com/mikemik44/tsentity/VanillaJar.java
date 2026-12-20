package com.mikemik44.tsentity;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Minecraft's own models and textures for /tsentity export (1.6.1). A server doesn't have them: they are in the client
 * jar, so without it every vanilla block display is left out of an export. This fetches that jar from Mojang, the way the
 * launcher does (version list, the version's own file, its client download), checks it against Mojang's SHA-1, and keeps it
 * in plugins/TSEntity/vanilla/. Only ever on request (/tsentity export --vanilla); export.client-jar in the config wins.
 */
final class VanillaJar {

    static final String VERSIONS = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

    private VanillaJar() {
    }

    /** Where a version's jar is kept. */
    static File file(File dataFolder, String version) {
        return new File(dataFolder, "vanilla/minecraft-" + version + "-client.jar");
    }

    /**
     * Download a version's client jar to {@code target} (blocking: never on the main thread). The old file is only replaced
     * by a complete one that has the right checksum.
     */
    static void fetch(String versions, String version, File target) throws IOException {
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();
        String url = null;
        for (JsonElement v : json(http, versions).getAsJsonArray("versions")) {
            if (v.getAsJsonObject().get("id").getAsString().equals(version)) url = v.getAsJsonObject().get("url").getAsString();
        }
        if (url == null) throw new IOException("Mojang's version list has no Minecraft " + version);
        JsonObject client = json(http, url).getAsJsonObject("downloads").getAsJsonObject("client");
        Files.createDirectories(target.getParentFile().toPath());
        Path part = Path.of(target.getPath() + ".part");
        try {
            send(http, client.get("url").getAsString(), HttpResponse.BodyHandlers.ofFile(part));
            String sha1 = client.get("sha1").getAsString();
            if (!sha1(part).equalsIgnoreCase(sha1)) throw new IOException("the download is damaged (wrong checksum)");
            Files.move(part, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static JsonObject json(HttpClient http, String url) throws IOException {
        return JsonParser.parseString(send(http, url, HttpResponse.BodyHandlers.ofString())).getAsJsonObject();
    }

    private static <T> T send(HttpClient http, String url, HttpResponse.BodyHandler<T> to) throws IOException {
        try {
            HttpResponse<T> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(5)).build(), to);
            if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " from " + URI.create(url).getHost());
            return r.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    static String sha1(Path p) throws IOException {
        try (var in = Files.newInputStream(p)) {
            MessageDigest d = MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) d.update(buf, 0, n);
            return HexFormat.of().formatHex(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
