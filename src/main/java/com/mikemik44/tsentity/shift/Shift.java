package com.mikemik44.tsentity.shift;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Slab;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.java.JavaPlugin;

import com.mikemik44.tsentity.culling.Culling;
import com.mikemik44.tsentity.shift.ShiftRules.Direction;
import com.mikemik44.tsentity.shift.ShiftRules.Move;
import com.mikemik44.tsentity.solid.Moves;
import com.mikemik44.tsentity.solid.Rigid;
import com.mikemik44.tsentity.solid.Surroundings;
import com.mikemik44.tsentity.solid.Sweep;

/**
 * /tsentity shift [up|down|center] | undo: put a display's ENTITY where it belongs under its model, with the model staying
 * exactly where it is in the world. The model moves from its entity by its translation and the entity teleports the other
 * way by as much (displays riding it are corrected the same way, so a whole stack stays in place).
 * <p>
 * Up is what "/tsentity look shift" always did (a model too far beneath its entity); down is its inverse (a model too far
 * above); center is "/tsentity center". In 1.6.0 shift moved the model and left the entity; since 1.6.1 nothing visible moves.
 * <p>
 * Blocks around the model never matter, as it doesn't move. The one thing that stops a shift is a full block (double slabs
 * too) where the entity would end up: a display in there is lit as if buried, so its model goes dark. Anything else, such as
 * slabs, stairs, heads and barriers, lets the light through and is ignored ({@link #full}).
 * <p>
 * What each direction does, and how no direction picks one, is all in {@link ShiftRules}. This class finds the display
 * (the wand's selection, else the one looked at), says why it can't be shifted if so, makes the move and fits the culling
 * box again ({@link Moves}, which also keeps the undo).
 */
public final class Shift {

    private final Culling culling;
    private final Surroundings around;
    private final Moves moves;

    public Shift(JavaPlugin plugin, Culling culling, Surroundings around) {
        this.culling = culling;
        this.around = around;
        this.moves = new Moves(plugin, culling, "shift");
    }

    /** @param selected the wand's current selection (null for none) */
    public void command(Player p, String[] a, Entity selected) {
        String word = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
        if (a.length > 2 || !List.of("", "up", "down", "center", "centre", "undo").contains(word)) {
            p.sendMessage(ChatColor.RED + "/tsentity shift [up|down|center]  |  /tsentity shift undo");
            return;
        }
        if (word.equals("undo")) {
            moves.undo(p);
            return;
        }
        boolean wand = selected instanceof Display && selected.isValid();
        Display d = wand ? (Display) selected : culling.looked(p, Display.class);
        if (d == null) {
            p.sendMessage(ChatColor.RED + "Look at an item or block display within 8 blocks, or select one with the wand.");
            return;
        }
        // the selection can be far from where the player looks by now, so say which one it is
        String name = around.name(List.of(d)) + (wand ? " (the wand's selection, at " + Surroundings.where(d) + ")" : "");
        String why = cant(d);
        Surroundings.Local l = why == null ? around.local(d) : null;
        if (why == null && (l == null || l.corners().length == 0)) why = "nothing is known about its shape (no model in the packs)";
        if (why != null) {
            p.sendMessage(ChatColor.YELLOW + name + " not shifted: " + why + ".");
            return;
        }
        Move move = word.startsWith("cent") ? ShiftRules.center(l.corners()) : switch (word) {
            case "up" -> ShiftRules.up(l.corners(), Culling.PAD);
            case "down" -> ShiftRules.down(l.corners(), Culling.PAD);
            default -> ShiftRules.auto(l.corners(), Culling.PAD);
        };
        if (!move.moves()) {
            p.sendMessage(ChatColor.YELLOW + name + " not shifted: " + move.why() + ".");
            return;
        }
        Location from = d.getLocation(), to = from.clone().subtract(move.dx(), move.dy(), move.dz());
        if (!to.isChunkLoaded()) {
            p.sendMessage(ChatColor.YELLOW + name + " not shifted: the chunk its entity would move to isn't loaded.");
            return;
        }
        Block in = to.getBlock();
        if (full(in) && !full(from.getBlock())) {
            p.sendMessage(ChatColor.YELLOW + name + " not shifted: its entity would end up inside a full block ("
                    + (in.getBlockData() instanceof Slab ? "double " : "") + in.getType().getKey().getKey().replace('_', ' ') + " at " + in.getX() + " " + in.getY() + " " + in.getZ()
                    + "), which makes the model dark.");
            return;
        }
        // the whole stack: riders follow the entity, so their models are put back by the same amount
        List<Display> stack = Surroundings.stack(d);
        List<Moves.Entry> entries = new ArrayList<>();
        for (Display x : stack) {
            boolean base = x == d;
            entries.add(moves.entry(x, base, base ? -move.dx() : 0, base ? -move.dy() : 0, base ? -move.dz() : 0, kept(x, move)));
        }
        if (!moves.remember(entries)) {
            p.sendMessage(ChatColor.RED + "Couldn't write the undo file (see the server log), so nothing was moved.");
            return;
        }
        if (!Moves.teleport(d, to)) {
            moves.forget();
            p.sendMessage(ChatColor.RED + name + " not shifted: the server didn't let its entity move (another plugin?).");
            return;
        }
        Culling.Fit f = null;
        for (int i = 0; i < stack.size(); i++) {
            Culling.Fit g = moves.set(stack.get(i), entries.get(i).after(), 0);
            if (i == 0) f = g;
        }
        double far = from.distance(to);
        String how = move.dir() == Direction.CENTER ? "sideways" : move.dir() == Direction.UP ? "down" : "up";
        int others = others(stack);
        p.sendMessage(ChatColor.GREEN + name + ": entity moved " + how + " " + Sweep.fmt(far) + ", the model stayed in place; " + move.why() + "."
                + (others > 0 ? ChatColor.GRAY + " " + others + " other entit" + (others == 1 ? "y" : "ies") + " riding it moved along." : ""));
        if (f != null) culling.outline(p, d, f);
        moves.offerUndo(p);
    }

    /**
     * A full block that shuts the light out: stone, planks, a double slab; not a single slab, stairs, a head, a barrier.
     * It takes both of the server's answers, as each is wrong alone: the state's is true of single slabs and stairs too, the
     * material's is true of barriers and, being for the block's usual state, false for a double slab (hence its shape).
     */
    private static boolean full(Block b) {
        if (!b.getBlockData().isOccluding()) return false;
        if (b.getType().isOccluding()) return true;
        var boxes = b.getCollisionShape().getBoundingBoxes();
        return boxes.size() == 1 && boxes.iterator().next().getVolume() > 0.999;
    }

    /** A display's transformation with its model moved by {@code move} from where its entity is. */
    private static float[] kept(Display d, Move move) {
        Location l = d.getLocation();
        return Rigid.translation(move.dx(), move.dy(), move.dz())
                .rebase(l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(), Moves.floats(d.getTransformation()), 0);
    }

    /** How many entities that aren't displays (interactions, players...) ride the stack: those can't be put back. */
    private static int others(List<Display> stack) {
        int n = 0;
        for (Display d : stack) for (Entity e : d.getPassengers()) if (!(e instanceof Display)) n++;
        return n;
    }

    /** Why this display is never shifted, or null. The same ones "look shift" leaves alone, and those without a shape. */
    private String cant(Display d) {
        if (d instanceof TextDisplay) return "text displays have no model";
        if (!Surroundings.draws(d)) return "it shows nothing";
        if (d instanceof BlockDisplay b && !around.optedIn(b.getBlock())) {
            return "block displays are left where they are unless their block is listed under collision.block-displays (config)";
        }
        if (culling.ignored(d)) return "its model is on the ignore list (/tsentity ignore list), so it keeps its offset";
        if (d.isInsideVehicle()) return "it rides another entity, which decides where it stands";
        // A tilted display (pitch) is fine since 1.6.2: the entity moves straight up or down and Rigid.rebase turns that
        // move into its tilted frame, so the model stays exactly in place (ShiftRulesTest checks pitch 30).
        if (d.getBillboard() != Display.Billboard.FIXED) return "it turns to face the viewer (billboard), so it has no fixed shape";
        return null;
    }
}
