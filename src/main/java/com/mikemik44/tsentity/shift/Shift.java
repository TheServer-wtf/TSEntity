package com.mikemik44.tsentity.shift;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.java.JavaPlugin;

import com.mikemik44.tsentity.culling.Culling;
import com.mikemik44.tsentity.shift.ShiftRules.Direction;
import com.mikemik44.tsentity.shift.ShiftRules.Model;
import com.mikemik44.tsentity.shift.ShiftRules.Move;
import com.mikemik44.tsentity.solid.Box;
import com.mikemik44.tsentity.solid.Moves;
import com.mikemik44.tsentity.solid.Rigid;
import com.mikemik44.tsentity.solid.Surroundings;
import com.mikemik44.tsentity.solid.Sweep;
import com.mikemik44.tsentity.solid.Sweep.Obstacle;

/**
 * /tsentity shift [up|down|center] | undo (1.6.0): move a display's MODEL into place by its translation, with the entity
 * (and so its light, its block and anything riding it) staying where it is. The inverse of {@code /tsentity look shift},
 * which moves the entity and keeps the picture.
 * <p>
 * What each direction does, and how no direction picks one, is all in {@link ShiftRules}. This class finds the display
 * (the wand's selection, else the one looked at), says why it can't be shifted if so, reads what is around it
 * ({@link Surroundings}), makes the move and fits the culling box again ({@link Moves}, which also keeps the undo).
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
        Location at = d.getLocation();
        Model m = new Model(l.corners(), l.at(at), l.sink());
        Move move;
        if (word.startsWith("cent")) {
            move = ShiftRules.center(m);
        } else {
            List<Obstacle> obs = obstacles(d, m);
            if (obs == null) {
                p.sendMessage(ChatColor.YELLOW + name + " not shifted: some of what is around it isn't loaded, or it is too big.");
                return;
            }
            move = switch (word) {
                case "up" -> ShiftRules.up(m, obs, Culling.PAD);
                case "down" -> ShiftRules.down(m, obs, Culling.PAD);
                default -> ShiftRules.auto(m, obs, Culling.PAD);
            };
        }
        if (!move.moves()) {
            p.sendMessage(ChatColor.YELLOW + name + " not shifted: " + move.why() + ".");
            return;
        }
        float[] t = Rigid.translation(move.dx(), move.dy(), move.dz())
                .rebase(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(), Moves.floats(d.getTransformation()), 0);
        if (!moves.remember(List.of(moves.entry(d, true, 0, t)))) {
            p.sendMessage(ChatColor.RED + "Couldn't write the undo file (see the server log), so nothing was moved.");
            return;
        }
        double far = Math.sqrt(move.dx() * move.dx() + move.dy() * move.dy() + move.dz() * move.dz());
        Culling.Fit f = moves.set(d, t, far);
        String how = move.dir() == Direction.CENTER ? "sideways" : move.dir() == Direction.UP ? "up" : "down";
        int riders = Surroundings.stack(d).size() - 1;
        p.sendMessage(ChatColor.GREEN + name + ": model moved " + how + " " + Sweep.fmt(far) + " " + move.why() + "."
                + ChatColor.GRAY + " Its entity stayed put, so its light is the same."
                + (riders > 0 ? " The " + riders + " display(s) riding it stayed where they were." : ""));
        if (f != null) culling.outline(p, d, f);
        moves.offerUndo(p);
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
        if (Math.abs(d.getLocation().getPitch()) >= 0.01) {
            return String.format(Locale.ROOT, "it is tilted (pitch %.1f°); only upright displays are shifted", d.getLocation().getPitch());
        }
        if (d.getBillboard() != Display.Billboard.FIXED) return "it turns to face the viewer (billboard), so it has no fixed shape";
        return null;
    }

    /**
     * The blocks and other props the model could meet: from the bottom of its culling box to as far up as it may be
     * raised. Null when part of that isn't loaded, or is too much to read.
     */
    private List<Obstacle> obstacles(Display d, Model m) {
        double[] r = Sweep.bounds(m.boxes());
        double toBox = ShiftRules.toBoxBottom(m, Culling.PAD), side = Sweep.NUDGE + 0.05;
        double[] region = {r[0] - side, r[1] + Math.min(0, toBox) - 0.1, r[2] - side, r[3] + side,
                r[4] + ShiftRules.MAX_RISE + Math.max(0, toBox) + 0.1, r[5] + side};
        World w = d.getWorld();
        Surroundings.Scan scan = around.scan();
        if (!scan.loaded(w, region)) return null;
        List<Obstacle> blocks = scan.blocks(w, region);
        if (blocks == null) return null;
        List<Obstacle> out = new ArrayList<>(blocks);
        // the displays of its own stack are part of the same prop, not in its way
        for (UUID id : scan.props(w, region, Surroundings.stack(Surroundings.root(d)))) {
            for (Box b : scan.props.get(id)) out.add(new Obstacle(b, true));
        }
        return out;
    }
}
