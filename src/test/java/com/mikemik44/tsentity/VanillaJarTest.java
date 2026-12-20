package com.mikemik44.tsentity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

/** The client jar's download, against a stand-in for Mojang's servers on this computer. */
class VanillaJarTest {

    @TempDir
    Path dir;
    private final Map<String, byte[]> pages = new ConcurrentHashMap<>();
    private HttpServer server;
    private String base;
    private final byte[] jar = "not really a jar".getBytes(StandardCharsets.UTF_8);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", x -> {
            byte[] b = pages.get(x.getRequestURI().getPath());
            x.sendResponseHeaders(b == null ? 404 : 200, b == null ? -1 : b.length);
            if (b != null) x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        Path tmp = Files.write(dir.resolve("sum"), jar);
        put("/list", "{\"versions\":[{\"id\":\"26.2\",\"url\":\"" + base + "/no\"},{\"id\":\"26.3\",\"url\":\"" + base + "/26.3\"}]}");
        put("/26.3", "{\"downloads\":{\"client\":{\"sha1\":\"" + VanillaJar.sha1(tmp) + "\",\"size\":16,\"url\":\"" + base + "/jar\"}}}");
        pages.put("/jar", jar);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void put(String path, String text) {
        pages.put(path, text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void fetchesTheServersVersion() throws IOException {
        File f = VanillaJar.file(dir.toFile(), "26.3");
        assertEquals("minecraft-26.3-client.jar", f.getName());
        VanillaJar.fetch(base + "/list", "26.3", f);
        assertArrayEquals(jar, Files.readAllBytes(f.toPath()));
        assertFalse(new File(f.getPath() + ".part").exists());
    }

    /** A damaged or missing download leaves the copy that was there. */
    @Test
    void aBadDownloadKeepsTheOldCopy() throws IOException {
        File f = VanillaJar.file(dir.toFile(), "26.3");
        VanillaJar.fetch(base + "/list", "26.3", f);
        put("/jar", "something else");
        assertTrue(assertThrows(IOException.class, () -> VanillaJar.fetch(base + "/list", "26.3", f)).getMessage().contains("checksum"));
        pages.remove("/jar");
        assertTrue(assertThrows(IOException.class, () -> VanillaJar.fetch(base + "/list", "26.3", f)).getMessage().contains("404"));
        assertArrayEquals(jar, Files.readAllBytes(f.toPath()));
        assertFalse(new File(f.getPath() + ".part").exists());
    }

    @Test
    void unknownVersion() {
        assertTrue(assertThrows(IOException.class, () -> VanillaJar.fetch(base + "/list", "1.0", new File(dir.toFile(), "x.jar")))
                .getMessage().contains("no Minecraft 1.0"));
    }
}
