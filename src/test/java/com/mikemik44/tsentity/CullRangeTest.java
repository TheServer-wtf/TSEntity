package com.mikemik44.tsentity;

import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CullRangeTest {
    /** Chunk snapshots over chunks -2..1 whose blocks come from `block(x, y, z)` (world coordinates). */
    static Map<Long, ChunkSnapshot> world(TriFunction block) {
        Map<Long, ChunkSnapshot> m = new HashMap<>();
        for (int cx = -2; cx <= 1; cx++)
            for (int cz = -2; cz <= 1; cz++) {
                int ox = cx * 16, oz = cz * 16;
                ChunkSnapshot c = (ChunkSnapshot) Proxy.newProxyInstance(ChunkSnapshot.class.getClassLoader(), new Class<?>[]{ChunkSnapshot.class},
                        (proxy, method, args) -> method.getName().equals("getBlockType")
                                ? block.at(ox + (int) args[0], (int) args[1], oz + (int) args[2]) : null);
                m.put(CullRange.key(cx, cz), c);
            }
        return m;
    }

    interface TriFunction {
        Material at(int x, int y, int z);
    }

    static boolean[] opaque() {
        boolean[] o = new boolean[Material.values().length];
        o[Material.STONE.ordinal()] = true;
        return o;
    }

    /** A closed 9 x 5 x 9 stone room (inside x, z 0..8, y 0..4): a display in the middle needs only the room. */
    @Test
    void aClosedRoomLowersTheRange() {
        Map<Long, ChunkSnapshot> w = world((x, y, z) -> {
            boolean wall = (x == -1 || x == 9 || z == -1 || z == 9) && y >= -1 && y <= 5 && x >= -1 && x <= 9 && z >= -1 && z <= 9;
            boolean floorOrRoof = (y == -1 || y == 5) && x >= -1 && x <= 9 && z >= -1 && z <= 9;
            return wall || floorOrRoof ? Material.STONE : Material.AIR;
        });
        CullRange.Job j = new CullRange.Job(UUID.randomUUID(), 4.5, 1.5, 4.5, 1.0f, null);
        float r = CullRange.trace(j, w, opaque(), -64, 320);
        System.out.printf("closed room: %.3f (%.1f blocks)%n", r, r * 64);
        assertTrue(r < 0.25f, "lowered to the room: " + r);
    }

    /** The same room with a 1-wide doorway: rays get out, so it keeps a long range. */
    @Test
    void anOpenDoorKeepsItLong() {
        Map<Long, ChunkSnapshot> w = world((x, y, z) -> {
            boolean wall = (x == -1 || x == 9 || z == -1 || z == 9) && y >= -1 && y <= 5 && x >= -1 && x <= 9 && z >= -1 && z <= 9;
            boolean floorOrRoof = (y == -1 || y == 5) && x >= -1 && x <= 9 && z >= -1 && z <= 9;
            boolean door = x == 9 && z == 4 && (y == 0 || y == 1);
            return (wall || floorOrRoof) && !door ? Material.STONE : Material.AIR;
        });
        CullRange.Job j = new CullRange.Job(UUID.randomUUID(), 4.5, 1.5, 4.5, 1.0f, null);
        float r = CullRange.trace(j, w, opaque(), -64, 320);
        System.out.printf("room with a door: %.3f (%.1f blocks)%n", r, r * 64);
        assertTrue(r > 0.25f, "sees out of the door: " + r);
    }

    /** With a leak allowance the doorway's few escaping rays don't count: the room's size again. */
    @Test
    void aLeakAllowanceIgnoresTheDoorway() {
        Map<Long, ChunkSnapshot> w = world((x, y, z) -> {
            boolean wall = (x == -1 || x == 9 || z == -1 || z == 9) && y >= -1 && y <= 5 && x >= -1 && x <= 9 && z >= -1 && z <= 9;
            boolean floorOrRoof = (y == -1 || y == 5) && x >= -1 && x <= 9 && z >= -1 && z <= 9;
            boolean door = x == 9 && z == 4 && (y == 0 || y == 1);
            return (wall || floorOrRoof) && !door ? Material.STONE : Material.AIR;
        });
        CullRange.Job j = new CullRange.Job(UUID.randomUUID(), 4.5, 1.5, 4.5, 1.0f, null);
        float r = CullRange.trace(j, w, opaque(), -64, 320, 0.03);
        System.out.printf("room with a door, 3%% leak: %.3f (%.1f blocks)%n", r, r * 64);
        assertTrue(r < 0.3f, "the doorway's few rays ignored: " + r);
    }
}
