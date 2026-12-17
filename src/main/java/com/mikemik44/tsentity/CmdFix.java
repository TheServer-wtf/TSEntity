package com.mikemik44.tsentity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import com.mikemik44.tsentity.culling.Culling;
import com.mikemik44.tsentity.culling.Models;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;

/**
 * /tsentity fixcmd [radius] [confirm] | undo (1.4.0, a builder's request): puts item displays' custom_model_data
 * exactly on a value the pack defines.
 * <p>
 * A range_dispatch on custom_model_data shows the entry with the highest threshold at or under the item's value (the
 * 26.3 client's RangeSelectItemModel: thresholds sorted, lastIndexLessOrEqual), not the nearest one: with thresholds 5
 * and 10, an item with 9 shows 5's model. Such in-between values work, but they hide which model a prop really is and
 * break the moment someone adds a threshold between them (say 8). This command moves each one onto the threshold the
 * client already shows (9 becomes 5), so nothing changes on screen. A value under every threshold is left alone and
 * reported: the client shows the fallback for it, and no threshold would.
 * <p>
 * For each item display in the radius, the item's definition (assets/ns/items/path.json, from its item_model, else
 * its item type) is read from the culling packs; every custom_model_data range_dispatch it goes through with the
 * item's current data counts (Models.dispatches), each moving the float it reads (its "index", divided by its
 * "scale"). A float two dispatches disagree about, or that one of them already reads exactly, is left alone.
 * Without an item definition, legacy overrides in models/item/x.json are used if the packs have them: there the client
 * took the last override in file order whose value is at or under the item's (26.3 clients no longer read overrides).
 * <p>
 * Without "confirm" it lists what would change (old -> new and the model) and marks those displays with yellow
 * particles; with it, it changes them, fits their culling box again (Culling.refit) and remembers the old items for
 * "/tsentity fixcmd undo" (the last run only, until a restart, like /tsentity cullrange).
 */
final class CmdFix {
    static final int DEFAULT_RADIUS = 32;
    static final int MAX_RADIUS = 128;

    private final JavaPlugin plugin;
    private final Culling culling;
    /** The last applied run: display -> its item before. */
    private final Map<UUID, ItemStack> undo = new LinkedHashMap<>();

    CmdFix(JavaPlugin plugin, Culling culling) {
        this.plugin = plugin;
        this.culling = culling;
    }

    /** The custom_model_data floats after snapping, and why any were left alone. */
    record Snapped(List<Float> floats, List<String> notes) {}

    /**
     * Move every float a range_dispatch reads onto the threshold the client shows for it (pure; see the class comment).
     *
     * @param floats     the item's custom_model_data floats
     * @param dispatches the range_dispatches its definition goes through (Models.dispatches)
     */
    static Snapped snap(List<Float> floats, List<Models.Dispatch> dispatches) {
        List<String> notes = new ArrayList<>();
        Map<Integer, Float> target = new HashMap<>();
        Set<Integer> exact = new HashSet<>(), conflict = new HashSet<>(), under = new HashSet<>();
        for (Models.Dispatch d : dispatches) {
            int i = d.index();
            if (i >= floats.size()) continue;              // not set: the client reads 0, nothing here to move
            float value = floats.get(i) * d.scale();
            boolean hit = false;
            for (float t : d.thresholds()) hit |= t == value;
            if (hit) { exact.add(i); continue; }
            Float t = Models.atOrUnder(value, d.thresholds());
            if (t == null) {
                if (under.add(i)) {
                    notes.add(String.format(Locale.ROOT, "float %d = %s is under every threshold%s: the client shows the"
                            + " fallback, left alone", i, fmt(floats.get(i)), d.thresholds().isEmpty() ? ""
                            : " (lowest " + fmt(d.thresholds().stream().min(Float::compare).get()) + ")"));
                }
                continue;
            }
            // stored * scale has to give the threshold back exactly, or the client still lands between two
            float stored = d.scale() == 1 ? t : t / d.scale();
            if (stored * d.scale() != t) {
                notes.add(String.format(Locale.ROOT, "float %d: threshold %s can't be stored exactly with scale %s, left"
                        + " alone", i, fmt(t), fmt(d.scale())));
                conflict.add(i);
                continue;
            }
            Float had = target.putIfAbsent(i, stored);
            if (had != null && had != stored) conflict.add(i);
        }
        List<Float> out = new ArrayList<>(floats);
        for (var e : target.entrySet()) {
            int i = e.getKey();
            if (exact.contains(i) || conflict.contains(i)) {
                notes.add("float " + i + ": another dispatch reads it " + (exact.contains(i) ? "exactly" : "differently")
                        + ", left alone");
                continue;
            }
            out.set(i, e.getValue());
        }
        return new Snapped(out, notes);
    }

    /**
     * The same for legacy overrides: float 0 (the old integer custom_model_data) moves onto the value of the last
     * override in file order at or under it, which is the one the client used; that override stays the last one at
     * or under the new value, so the model doesn't change.
     */
    static Snapped snapLegacy(List<Float> floats, List<Models.LegacyOverride> overrides) {
        List<String> notes = new ArrayList<>();
        if (floats.isEmpty() || overrides.isEmpty()) return new Snapped(floats, notes);
        List<Float> values = new ArrayList<>();
        for (Models.LegacyOverride o : overrides) values.add(o.value());
        Float t = Models.lastAtOrUnder(floats.get(0), values);
        if (t == null) {
            notes.add("float 0 = " + fmt(floats.get(0)) + " is under every legacy override: the client shows the base"
                    + " model, left alone");
            return new Snapped(floats, notes);
        }
        List<Float> out = new ArrayList<>(floats);
        out.set(0, t);
        return new Snapped(out, notes);
    }

    static String fmt(float f) {
        return f == Math.rint(f) && Math.abs(f) < 1e9 ? String.valueOf((long) f) : String.valueOf(f);
    }

    /** What fixcmd would do to one display. */
    record Plan(ItemDisplay display, List<Float> before, List<Float> after, String model, List<String> notes, boolean legacy) {
        boolean changes() {
            return !before.equals(after);
        }
    }

    /** The plan for one display, or null when there's nothing to check (no floats, no dispatch on them). */
    Plan plan(ItemDisplay d) {
        ItemStack item = d.getItemStack();
        if (item == null || item.getType().isAir()) return null;
        CustomModelData data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        List<Float> floats = data == null ? List.of() : data.floats();
        if (floats.isEmpty()) return null;
        List<Models.Dispatch> ds = culling.dispatches(item);
        if (ds != null) {
            if (ds.isEmpty()) return null;
            Snapped s = snap(floats, ds);
            return new Plan(d, floats, s.floats(), culling.modelKey(item), s.notes(), false);
        }
        List<Models.LegacyOverride> overrides = culling.legacyOverrides(item);
        if (overrides.isEmpty()) return null;
        Snapped s = snapLegacy(floats, overrides);
        String model = "fallback";
        for (Models.LegacyOverride o : overrides) if (o.value() <= s.floats().get(0)) model = o.model();
        return new Plan(d, floats, s.floats(), model, s.notes(), true);
    }

    @SuppressWarnings("deprecation")
    void command(Player p, String[] a) {
        if (a.length >= 2 && a[1].equalsIgnoreCase("undo")) {
            undo(p);
            return;
        }
        int radius = DEFAULT_RADIUS;
        boolean confirm = false;
        for (int i = 1; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("confirm")) confirm = true;
            else {
                try {
                    radius = Integer.parseInt(a[i]);
                } catch (NumberFormatException e) {
                    p.sendMessage(ChatColor.RED + "/tsentity fixcmd [radius] [confirm]  |  /tsentity fixcmd undo");
                    return;
                }
            }
        }
        radius = Math.max(1, Math.min(MAX_RADIUS, radius));
        World w = p.getWorld();
        Location at = p.getLocation();
        List<Plan> changes = new ArrayList<>(), noted = new ArrayList<>();
        int checked = 0;
        for (Entity e : w.getNearbyEntities(at, radius, radius, radius)) {
            if (!(e instanceof ItemDisplay d) || e.getLocation().distanceSquared(at) > (double) radius * radius) continue;
            Plan plan = plan(d);
            if (plan == null) continue;
            checked++;
            if (plan.changes()) changes.add(plan);
            if (!plan.notes().isEmpty()) noted.add(plan);
        }
        p.sendMessage(ChatColor.GOLD + "Custom model data" + ChatColor.GRAY + " within " + radius + " blocks: "
                + ChatColor.YELLOW + checked + ChatColor.GRAY + " displays read a custom_model_data threshold, "
                + ChatColor.GREEN + changes.size() + (confirm ? " moved" : " would move") + ChatColor.GRAY
                + " onto the threshold the client shows" + (noted.isEmpty() ? "." : ", " + noted.size() + " with notes."));
        int shown = 0;
        for (Plan c : changes) {
            if (shown++ >= 10) {
                p.sendMessage(ChatColor.GRAY + " ... and " + (changes.size() - 10) + " more");
                break;
            }
            Location l = c.display().getLocation();
            p.sendMessage(ChatColor.YELLOW + " " + c.model() + ChatColor.GRAY + "  " + list(c.before()) + " -> "
                    + ChatColor.GREEN + list(c.after()) + ChatColor.DARK_GRAY + (c.legacy() ? " (legacy override)" : "")
                    + String.format(Locale.ROOT, "  at %.1f %.1f %.1f", l.getX(), l.getY(), l.getZ()));
        }
        shown = 0;
        for (Plan c : noted) {
            if (shown++ >= 5) {
                p.sendMessage(ChatColor.GRAY + " ... and " + (noted.size() - 5) + " more with notes");
                break;
            }
            Location l = c.display().getLocation();
            p.sendMessage(ChatColor.GRAY + " " + c.model() + String.format(Locale.ROOT, " at %.1f %.1f %.1f: ", l.getX(),
                    l.getY(), l.getZ()) + String.join("; ", c.notes()));
        }
        if (!confirm) {
            if (changes.isEmpty()) return;
            List<Location> marks = new ArrayList<>();
            for (Plan c : changes) marks.add(middle(c.display()));
            Markers.show(plugin, p, marks, Color.fromRGB(255, 220, 40), 6);
            TextComponent go = new TextComponent(ChatColor.GRAY + "[" + ChatColor.GREEN + ChatColor.BOLD + "Apply"
                    + ChatColor.GRAY + "]");
            go.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tsentity fixcmd " + radius + " confirm"));
            go.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder(
                    "Move them (marked yellow); undo afterwards with /tsentity fixcmd undo").create()));
            p.spigot().sendMessage(go);
            return;
        }
        if (changes.isEmpty()) return;
        undo.clear();
        for (Plan c : changes) {
            ItemDisplay d = c.display();
            ItemStack item = d.getItemStack();
            CustomModelData data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
            ItemStack out = item.clone();
            out.setData(DataComponentTypes.CUSTOM_MODEL_DATA, CustomModelData.customModelData().addFloats(c.after())
                    .addFlags(data.flags()).addStrings(data.strings()).addColors(data.colors()).build());
            undo.put(d.getUniqueId(), item.clone());
            d.setItemStack(out);
            culling.refit(d);       // same model as before, so normally the same box; fits it if it never was
        }
        TextComponent u = new TextComponent(ChatColor.GRAY + "[" + ChatColor.RED + "Undo" + ChatColor.GRAY + "]");
        u.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tsentity fixcmd undo"));
        u.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder("Put their old custom model data back").create()));
        p.spigot().sendMessage(u);
    }

    private void undo(Player p) {
        if (undo.isEmpty()) {
            p.sendMessage(ChatColor.YELLOW + "Nothing to undo.");
            return;
        }
        int n = 0;
        for (Map.Entry<UUID, ItemStack> e : undo.entrySet()) {
            if (Bukkit.getEntity(e.getKey()) instanceof ItemDisplay d && d.isValid()) {
                d.setItemStack(e.getValue());
                culling.refit(d);
                n++;
            }
        }
        undo.clear();
        p.sendMessage(ChatColor.GREEN + "Put back the custom model data of " + n + " displays.");
    }

    /** The middle of a display's model (where the packs know it), else its position: where its marker goes. */
    Location middle(Display d) {
        Location l = d.getLocation();
        float[] b = culling.modelBox(d);
        return b == null ? l : l.clone().add((b[0] + b[3]) / 2, (b[1] + b[4]) / 2, (b[2] + b[5]) / 2);
    }

    private static String list(List<Float> floats) {
        List<String> s = new ArrayList<>();
        for (float f : floats) s.add(fmt(f));
        return "[" + String.join(", ", s) + "]";
    }
}
