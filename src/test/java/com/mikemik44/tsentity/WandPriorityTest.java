package com.mikemik44.tsentity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Method;
import java.util.List;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.junit.jupiter.api.Test;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;

/**
 * The wand's click precedence (the notes above TSEntity.onPlayerLeftClick): every kind of wand click, on air, on a
 * block or on an entity, is handled first (EventPriority.LOWEST), so the wand outranks other listeners' actions. The
 * clicks themselves need a running server and a player; this pins down the wiring that gives the wand its priority.
 */
class WandPriorityTest {

    /** TSEntity's event handler taking exactly this event, or null. */
    static Method handlerFor(Class<?> event) {
        for (Method m : TSEntity.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(EventHandler.class) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == event) {
                return m;
            }
        }
        return null;
    }

    @Test
    void everyKindOfWandClickIsHandledFirst() {
        // air or block clicks; right-clicks on an entity; left-clicks on an entity; an Interaction's own hit record
        for (Class<?> event : List.of(PlayerInteractEvent.class, PlayerInteractEntityEvent.class,
                PrePlayerAttackEntityEvent.class, EntityDamageByEntityEvent.class)) {
            Method m = handlerFor(event);
            assertNotNull(m, "no wand handler for " + event.getSimpleName());
            assertEquals(EventPriority.LOWEST, m.getAnnotation(EventHandler.class).priority(), m.getName());
        }
    }

    @Test
    void aRightClickOnAnEntityReachesTheEntityHandler() {
        // the server fires PlayerInteractAtEntityEvent for a right-click on an entity. It has no handler list of its
        // own, so listeners of PlayerInteractEntityEvent (onWandClickEntity) receive it. If Paper ever gives it its
        // own list, this fails and onWandClickEntity has to listen to it directly.
        assertSame(PlayerInteractEntityEvent.getHandlerList(), PlayerInteractAtEntityEvent.getHandlerList());
    }
}
