package com.mikemik44.tsentity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Rotation;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

import com.mikemik44.tsentity.culling.Culling;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;

/**
 * {@code /tsentity frames}: turns item frames holding a prop into item displays that draw it exactly as the frame
 * did, for replacing old item-frame builds. The frame is removed; each display remembers its frame (the
 * {@code tsentity:from_frame} record), so {@code /tsentity frames undo} puts the frames back and TSUpdater's update13
 * can correct displays made by older versions.
 *
 * <p>How a frame maps to a display (the maths, checked against the 26.3 client, is in {@link FramePlacement}):
 * <ul>
 *   <li>the display stands at the centre of the frame's block (the frame entity's position plus 0.46875 along its
 *       facing), unturned, so it is lit by the same block the frame was;</li>
 *   <li>its item display mode is FIXED, the context a frame draws its item in, so the client applies each model's own
 *       frame transform (display.fixed: the size, turn and offset the model's author set for frames) exactly as it did
 *       in the frame, and nothing has to be read from the packs;</li>
 *   <li>its transformation is the frame's own placement: the turn for its facing, 0.4375 towards the wall (0.5 for an
 *       invisible frame), the frame's 45° steps, its half size, then a half turn that cancels the item display
 *       renderer's own;</li>
 *   <li>a glow frame draws its item full bright, so its display gets brightness 15/15.</li>
 * </ul>
 * Two optional steps change that on purpose. {@code frames-mode: none} (config) bakes the model's frame transform into
 * the transformation and switches to mode NONE, only for models whose transform the packs give exactly (the rest stay
 * FIXED). Tidy ({@code frames-tidy: true}, or the word {@code tidy} in the command) pulls a model whose side towards
 * the wall or floor is within 0.1 block of it onto it. Maps stay in their frames (they draw differently).
 */
final class Frames {

    /** How close the model's wall side has to be to a block line for the tidy step to pull it onto it. */
    private static final float FLUSH = 0.1f;
    /**
     * The from_frame record's 10th field: "2" = placed by this exact conversion. Records of earlier versions have 9
     * fields; their mode-NONE displays are the ones TSUpdater's update13 corrects.
     */
    static final String RECORD_VERSION = "2";

    private final JavaPlugin plugin;
    private final NamespacedKey fromFrame;
    private final Variants variants;
    private final Culling culling;

    Frames(JavaPlugin plugin, Variants variants, Culling culling) {
        this.plugin = plugin;
        this.variants = variants;
        this.culling = culling;
        this.fromFrame = new NamespacedKey(plugin, "from_frame");
    }

    /** `/tsentity frames [radius] [tidy] [confirm]` and `/tsentity frames undo [radius]`. */
    @SuppressWarnings("deprecation")
    void command(Player p, String[] a) {
        boolean undo = a.length > 1 && a[1].equalsIgnoreCase("undo");
        boolean confirm = false, tidyWord = false;
        double r = 16;
        for (int i = 1; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("confirm")) confirm = true;
            else if (a[i].equalsIgnoreCase("tidy")) tidyWord = true;
            else if (a[i].matches("[0-9.]+")) r = Double.parseDouble(a[i]);
        }
        if (undo) {
            int back = 0;
            for (Entity e : p.getNearbyEntities(r, r, r)) {
                if (e instanceof ItemDisplay d && d.getPersistentDataContainer().has(fromFrame)) {
                    variants.undo(d);                // a remake applied on conversion goes first: the frame's own item
                    if (restore(d)) back++;
                }
            }
            p.sendMessage(ChatColor.GREEN + "Put back " + back + " item frame(s) within " + (int) r + " blocks.");
            return;
        }
        List<ItemFrame> frames = new ArrayList<>();
        int maps = 0;
        for (Entity e : p.getNearbyEntities(r, r, r)) {
            if (!(e instanceof ItemFrame f) || f.getItem().getType().isAir()) continue;
            if (f.getItem().getType() == Material.FILLED_MAP) { maps++; continue; }   // maps draw differently: left alone
            frames.add(f);
        }
        boolean tidy = tidyWord || plugin.getConfig().getBoolean("frames-tidy", false);
        boolean none = "none".equalsIgnoreCase(plugin.getConfig().getString("frames-mode", "fixed"));
        if (!confirm) {
            p.sendMessage(ChatColor.GOLD + "" + frames.size() + " item frame(s) with an item within " + (int) r
                    + " blocks" + (maps > 0 ? ChatColor.GRAY + " (" + maps + " map(s) left alone)" : "") + ".");
            if (frames.isEmpty()) return;
            TextComponent go = new TextComponent(ChatColor.GREEN + "" + ChatColor.BOLD + "[Convert them]");
            go.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                    "/tsentity frames " + (int) r + (tidyWord ? " tidy" : "") + " confirm"));
            p.spigot().sendMessage(go);
            p.sendMessage(ChatColor.GRAY + "Each becomes an item display that draws exactly like its frame ("
                    + (none ? "mode none where the packs know the model's frame transform exactly, else fixed"
                            : "mode fixed, the frame's own")
                    + (tidy ? "; tidied: a model within 0.1 block of its wall or floor is pulled onto it" : "")
                    + "); the frame is removed. /tsentity frames undo " + (int) r + " puts them back.");
            return;
        }
        int made = 0, remade = 0, tidied = 0, baked = 0, keptFixed = 0;
        String why = null;
        for (ItemFrame f : frames) {
            BlockFace face = f.getFacing();
            ItemDisplay d = convert(f);
            if (d == null) continue;
            made++;
            // a taught remake for this model (maybe on another mode, better centred) replaces it straight away
            if (variants.hasPair(d) && variants.convert(d)) {
                remade++;
                continue;
            }
            // the model's frame transform, only when the packs give it exactly (needed by the optional steps only)
            Matrix4f fixed = tidy || none ? culling.exactFixed(d.getItemStack()) : null;
            if (tidy && fixed != null && tidy(d, face, fixed)) tidied++;
            if (none) {
                if (fixed != null) {
                    bakeNone(d, fixed);
                    baked++;
                } else {
                    keptFixed++;
                    if (why == null) why = culling.fixedProblem(d.getItemStack());
                }
            }
            // the culling part's first fit sizes its box and centres the entity on the model (the prop doesn't move)
            Culling.placedExactly.add(d.getUniqueId());
        }
        p.sendMessage(ChatColor.GREEN + "Converted " + made + " item frame(s) into item displays that draw exactly like"
                + " their frame" + (remade > 0 ? ", " + remade + " of them straight to their taught remake" : "")
                + (tidied > 0 ? ", " + tidied + " tidied onto their wall or floor" : "")
                + (baked > 0 ? ", " + baked + " in mode none" : "") + ".");
        if (keptFixed > 0) {
            p.sendMessage(ChatColor.GRAY + "" + keptFixed + " kept mode fixed: the packs don't give their model's frame"
                    + " transform exactly" + (why != null ? " (e.g. " + why + ")" : "") + ".");
        }
    }

    /**
     * The display for one frame (the frame is removed): FIXED mode, the frame's own placement (FramePlacement), at the
     * centre of the frame's block. Null for a frame with a facing no frame can have.
     */
    ItemDisplay convert(ItemFrame f) {
        BlockFace face = f.getFacing();
        if (!FramePlacement.isFrameFacing(face)) return null;
        Location frameAt = f.getLocation();
        Vector3d pos = FramePlacement.displayPosition(frameAt.getX(), frameAt.getY(), frameAt.getZ(), face);
        Location at = new Location(f.getWorld(), pos.x, pos.y, pos.z, 0, 0);
        // the client turns a frame's item by its facing alone (not by the entity's yaw/pitch), so the facing is used
        Matrix4f m = FramePlacement.fixedTransformation(face, f.getRotation().ordinal(), !f.isVisible());
        ItemStack item = f.getItem().clone();
        boolean glow = f instanceof GlowItemFrame;
        // the frame it was (for undo and TSUpdater's update13); the last field, RECORD_VERSION, says this display was
        // placed by the exact conversion (earlier records have 9 fields)
        String record = String.join(";", face.name(), f.getRotation().name(), String.valueOf(f.isVisible()),
                String.valueOf(f.isFixed()), String.valueOf(glow), String.valueOf(f.isInvulnerable()),
                fmt(frameAt.getX()), fmt(frameAt.getY()), fmt(frameAt.getZ()), RECORD_VERSION);
        ItemDisplay d = f.getWorld().spawn(at, ItemDisplay.class, x -> {
            x.setItemStack(item);
            x.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            x.setTransformationMatrix(m);
            if (glow) x.setBrightness(new Display.Brightness(15, 15));   // glow frames draw their item full bright
            x.getPersistentDataContainer().set(fromFrame, PersistentDataType.STRING, record);
        });
        f.setItem(null, false);
        f.remove();
        return d;
    }

    /**
     * The optional tidy step: the frame look copied exactly also copies a model's small placement mistakes (sunk
     * 0.07 into a floor, 1/4 px into a wall). If the model's side towards the wall or floor the frame hung on is within
     * 0.1 block of a block line, the model moves onto it (FramePlacement.flush; models on tilted feet rest on their
     * feet). Only a move: size and turn stay the frame's, the entity stays in the frame's block (same light). False
     * when there was nothing to move or the packs don't know the model's corners.
     *
     * @param fixed the model's frame transform, exactly as the packs give it (Culling.exactFixed)
     */
    boolean tidy(ItemDisplay d, BlockFace face, Matrix4f fixed) {
        List<Vector3f> corners = culling.corners(d.getItemStack());
        if (corners == null) return false;
        // where the model's centred geometry is drawn: placement, the item display's half turn, the frame transform
        Matrix4f drawn = Variants.placement(d).rotateY((float) Math.PI).mul(fixed);
        Vector3f move = FramePlacement.flush(corners, drawn, face, culling.feet(d.getItemStack()), FLUSH);
        if (move == null) return false;
        // the move is in world axes and the transformation sits inside the entity's own turn: undo that turn (none
        // after convert, but this stays right for any) and put the move in front of the transformation
        Location l = d.getLocation();
        Vector3f local = new Quaternionf().rotationYXZ(rad(-l.getYaw()), rad(l.getPitch()), 0).conjugate().transform(move);
        d.setTransformationMatrix(new Matrix4f().translation(local).mul(Variants.transformation(d)));
        return true;
    }

    /**
     * frames-mode: none. Same look in mode NONE: the client then skips the model's frame transform, so it goes into
     * the transformation (FramePlacement.noneTransformation). Only called with a transform the packs give exactly.
     */
    void bakeNone(ItemDisplay d, Matrix4f fixed) {
        d.setTransformationMatrix(FramePlacement.noneTransformation(Variants.transformation(d), fixed));
        d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
    }

    /** Put a converted display back as the frame it came from. */
    boolean restore(ItemDisplay d) {
        String rec = d.getPersistentDataContainer().get(fromFrame, PersistentDataType.STRING);
        if (rec == null) return false;
        String[] v = rec.split(";");
        try {
            BlockFace face = BlockFace.valueOf(v[0]);
            Rotation rot = Rotation.valueOf(v[1]);
            boolean visible = Boolean.parseBoolean(v[2]), fixed = Boolean.parseBoolean(v[3]);
            boolean glow = Boolean.parseBoolean(v[4]), invulnerable = Boolean.parseBoolean(v[5]);
            Location at = new Location(d.getWorld(), Double.parseDouble(v[6]), Double.parseDouble(v[7]),
                    Double.parseDouble(v[8]));
            ItemStack item = d.getItemStack();
            Class<? extends ItemFrame> type = glow ? GlowItemFrame.class : ItemFrame.class;
            d.getWorld().spawn(at, type, f -> {
                f.setFacingDirection(face, true);
                f.setItem(item, false);
                f.setRotation(rot);
                f.setVisible(visible);
                f.setFixed(fixed);
                f.setInvulnerable(invulnerable);
            });
            d.remove();
            return true;
        } catch (RuntimeException e) {
            plugin.getLogger().warning("couldn't put back the frame of " + d.getUniqueId() + ": " + e.getMessage());
            return false;
        }
    }

    private static float rad(float deg) {
        return (float) Math.toRadians(deg);
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.5f", v);
    }
}
