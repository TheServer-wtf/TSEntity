package com.mikemik44.tsentity;

import java.util.List;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Particle markers for the dry runs of /tsentity removeclone, fixcmd and settle: a short column of coloured dust at
 * each display, shown only to the player who ran the command, for a few seconds (like the culling box outline that
 * /tsentity look draws). Nothing about the displays themselves changes, so other players see nothing.
 */
public final class Markers {

    /** At most this many displays are marked per run, so a big radius doesn't flood the client with particles. */
    static final int MAX = 300;

    private Markers() {
    }

    /**
     * Mark these spots for {@code seconds} seconds (redrawn every half second).
     *
     * @param points where to draw a column (usually the middle of each display's model)
     * @param color  the dust colour (red: will be removed, green: kept, yellow: will change)
     */
    public static void show(JavaPlugin plugin, Player p, List<Location> points, Color color, int seconds) {
        if (points.isEmpty()) return;
        List<Location> shown = points.size() > MAX ? points.subList(0, MAX) : points;
        Particle.DustOptions dust = new Particle.DustOptions(color, 1.0f);
        int[] runs = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (runs[0]++ >= seconds * 2 || !p.isOnline()) {
                task.cancel();
                return;
            }
            for (Location l : shown) {
                if (l.getWorld() != p.getWorld()) continue;
                for (int i = 0; i < 4; i++) p.spawnParticle(Particle.DUST, l.clone().add(0, -0.3 + i * 0.2, 0), 1, 0, 0, 0, 0, dust);
            }
        }, 0, 10);
    }
}
