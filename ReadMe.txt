Important information and notes Nathan:

I have not read much through the documentation provided by the AI below (you'll see the notice). I have, however, tested the update it provided (or at least the previous one).
The original version of this plugin was designed for one purpose: optimization, which we started long before AI came into the picture. That goal has been maintained to the best of my ability and that of the AI involved, however some features do not function properly. For example, i know for an absolute fact that the view distance automaton does not function well.
Until such a time that it does function, you must use the Range Wand. Below i have provided information as to why certain functions are the way they are, and how to achieve the correct results when done manually.
Should you decide to edit the plugin, or wish to fix certain issues the plugin cannot do itself, please read through these.
If you do not like that AI had been used to code, feel free to download TSEntity 1.2.2. My only goal here is to ensure we have a functional tool for optimization, so we can focus on creativity.

VIEW DISTANCE:

A Display Entity's View Distance is based on a mix of the "Render Distance" and "Entity Distance" Settings. For this case, we will assume your Entity Distance is set to 100%. 

A View Range of 1 starts at a distance of 64 blocks by default, and this number is static until it reaches beyond the threshold of 8 render distance.

Each proceeding number in render distance increases the DEFAULT distance it can be viewed at by 8 blocks, rather than increasing the MAXIMUM distance.
On a personal note, I find this rather ridiculous as it makes it impossible for a uniform method of optimization for all players, so it's best to stick with the assumption of 8 Render Distance.

Display Entity Distance Default:
1=64 blocks

Maximum Distance in Vanilla:
1=80 blocks

Fabric Mods Distance Maximum:
1=160 blocks (HARD LIMIT)

[Edit: Values for maximum distance seem to have changed around 1.21 (Original test run on 1.20.6), but i will leave these noted down
as old posts on forums make claims of the values, and i want you to understand why people have come to false conclusions on these values]

It is for these reasons that it is HIGHLY RECOMMENDED you have your render distance at 8 (or lower, if necessary) for setup.


I'm noting these because I believe it is critical that correct information is known, as many players have conflicting information about the range, one even suggesting it's 1=160 blocks.
I have yet to determine what mod specifically at this time, but I know it's a mod I myself also have installed


Finally, Keep in mind that jumping can greatly affect range. always double check your setup by jumping. to simulate jumping, use the highest level of snow you can jump onto.
If you have plugins that allow for player scaling or crawling, these can also affect range, so be sure to check these too.

CULLING WIDTH AND HEIGHT:

Making sure your models cull correctly is paramount. While some say "it can be left alone", I argue anyone saying that has no idea what
they are talking about. A display entity that does not have culling set will ALWAYS render even if the camera doesn't face it.
That is something I find completely unacceptable, and irresponsible advice. Now, while the plugin can perfectly set culling for resource pack
models,it cannot understand vanilla models, and therefor has a default setting that may, or may not, reflect the actual setting it requires.
With this in mind, some Display Entities must be done manually, and to do that, you must understand how they work.

Here are the measurements you will need, Height is a little different, so continue reading after.

Width= X-1

Height= Y-1*

The thing to note about how a display entity renders: 0 means it's always rendering, but any number above it, 0.0001 for example, means it's
rendering at a width of 1.0001. The reason for that is it renders out in all directions, X(Z) and Y(up and down) by 0.5 directly from the center.
This means, much like view range, it is impossible to set perfect culling for everything. In this case, for an item the size of, or smaller, than 1 block.
*With height, you need to make sure your model's bottom is within this base range. The actual culling you can set begins above the model. With these 
details in mind, that means must be exactly 0.5 beneath the physical entity's center, and NO LOWER. You can achieve this through translating the entity.
At this time, for a model too far underneath, run [/tsentity shift] on it, which will translate it up. for a model above, [/tsentity settle] will be an
option for an entity that is too far above it. in the future, [/tsentity shift] should account for up and down, but that is what we have for now.
We'll have that changed eventually, but my primary worry is the model being too far beneath than being too far above. You are responsible for modeling with the
object appropriately on the floor rather than somewhere in-between. It just so happens that people on our team have had this habit, and i doubt they're the only ones.

----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
Original Documentation (Provided by Mike, minor edits by Nathan who is too lazy to fix the rest)

To use This plugin do /tsentity wand to get the wand and right click to select an entity
then left click to set the view distance



With the wand in your main hand, Right-click selects the display you look at, and left-click
sets its range, even when the click lands on another entity: a prop's click spot (an interaction entity), an NPC, a
mob. That entity's own action doesn't run. Which display gets selected is still decided by where you look (the
display closest to your line of sight within 10 blocks), not by what the click lands on. Without the wand, clicks
work as normal. Other plugins' click actions skip the click if they follow the usual Bukkit rule for cancelled events
(ignoreCancelled = true); the server's own reactions (an interaction entity recording the click for a datapack or
command block, a door opening, a mob being hit) always stop.

------------------------------------------------------------
Note: all documentation from this point is from the AI. Errors may be present, please report them.
------------------------------------------------------------


Converting item frames into item displays (/tsentity frames)
-------------------------------------------------------------
/tsentity frames [radius] [tidy] [confirm]   item frames holding a prop become item displays (maps stay frames)
/tsentity frames undo [radius]               puts the frames back

Each display draws its item exactly as its frame did, for every model, without reading the resource pack:

  - Where it stands: the centre of the frame's block (the frame entity stands 0.46875 short of it, against the
    wall), unturned. Same block as the frame, so it gets the same light.
  - Mode: FIXED. That is the context an item frame draws its item in, so the client applies each model's own
    frame settings ("display" -> "fixed" in the model file: the size, turn and position its author gave it for
    item frames) exactly as it did in the frame.
  - Transformation: the frame's own placement, as the 26.3 client's ItemFrameRenderer does it:
        turn for the facing    up: X -90, down: X +90 (both Y 180); walls: Y 180 minus the facing's yaw
                               (south 0, west 90, north 180, east 270)
        0.4375 toward the wall (0.5 for an invisible frame: no board, so the item sits 1/16 closer)
        the frame's rotation   0-7 steps of 45 degrees around the facing
        half size              (scale 0.5)
        a half turn back       the item display renderer turns every item 180 degrees; this cancels it
    Written out:  frame:   T(block centre) * Rx * Ry * T(0, 0, depth) * Rz(45 * steps) * S(0.5) * F * model
                  display: T(block centre) * transformation * Ry(180) * F * model     (F = the model's "fixed")
    so transformation = Rx * Ry * T(0, 0, depth) * Rz(45 * steps) * S(0.5) * Ry(-180).
  - Glow item frames draw their item full bright: the display gets brightness 15/15.
  - The display remembers its frame (tsentity:from_frame: facing, rotation, visible, fixed, glow, invulnerable,
    position, and "2" for this exact conversion; older records stop at the position), which is what undo and
    TSUpdater's update13 use.

The maths and its tests: src/main/java/com/mikemik44/tsentity/FramePlacement.java and
src/test/java/com/mikemik44/tsentity/FramePlacementTest.java (every facing, every 45 degree step, visible and
invisible frames, models with and without their own frame settings, checked against a step-by-step copy of the client).

Options (config.yml):
  frames-mode: fixed   (default) as above.
  frames-mode: none    mode NONE instead: the client then skips the model's "fixed" settings, so the plugin reads them
                       from the packs and multiplies them into the transformation (transformation * Ry(180) * F *
                       Ry(-180)). Only done where the packs give them exactly; others stay FIXED. Not done where the
                       settings come from a vanilla parent the packs don't include (block/block halves every block,
                       item/generated turns sprites 180 degrees), where the item can show several models, or where it
                       shows another model by display context.
  frames-tidy: false   (default) true, or the word "tidy" in the command: a model whose side toward its wall or floor
                       is within 0.1 block of it is moved onto it. Only a move; the size and turn stay the frame's.

Earlier versions (before 2026-12) always switched converted displays to mode NONE ("tidied") and so had to rebuild
every model's frame settings from the packs; that went wrong for the cases listed under frames-mode: none (blocks at
twice their size, sprites turned around, props moved). TSUpdater's update13 puts those displays back to the exact
look of their frame (each keeps a record, so it can be undone). Install this TSEntity before running it: a refit of a
display made from a frame now only resizes its culling box and never moves it.


Custom model data onto the pack's thresholds (/tsentity fixcmd)
----------------------------------------------------------------
/tsentity fixcmd [radius] [confirm]   item displays whose custom_model_data sits between two thresholds
/tsentity fixcmd undo                 puts the last run back

A range_dispatch on custom_model_data shows the entry with the HIGHEST THRESHOLD AT OR UNDER the item's value, not
the nearest one (that is how the 26.3 client picks: thresholds sorted, the last one at or under the value). With
thresholds 5 and 10, an item with custom_model_data 9 shows 5's model. Such in-between values work, but they hide
which model a prop really is, and they change model as soon as someone adds a threshold between them.

For each item display within the radius (default 32, at most 128) the command reads the item's definition from the
culling packs (assets/<ns>/items/<path>.json, from its item_model, else its item type). Every range_dispatch on
custom_model_data that the item goes through counts: the float it reads (its "index", divided by its "scale") moves
onto the threshold the client already shows. Nothing changes on screen.

  - 9 with thresholds 5 and 10 becomes 5. 10 stays 10. 57.5 becomes 10.
  - Under every threshold (4 with thresholds 5 and 10): left alone and listed. The client shows the fallback there,
    and no threshold would show it.
  - A float that another dispatch of the same item reads exactly (a composite of two parts), or that two dispatches
    want on different thresholds, is left alone and listed.
  - Legacy packs: with no item definition but models/item/<item>.json "overrides" with a custom_model_data
    predicate, the client took the LAST override in file order whose value is at or under the item's; float 0
    moves onto that override's value. (26.3 clients don't read overrides any more; this is for packs that still
    carry them.)

Without "confirm" it lists what would change (old -> new and the model), marks those displays with yellow particles
for a few seconds and offers [Apply]. With "confirm" it changes them, fits each culling box again (the same model,
so normally the same box; a display that was never fitted gets one) and offers [Undo]. Undo remembers the last run
until the server restarts.

Examples:
  /tsentity fixcmd               dry run, 32 blocks around you
  /tsentity fixcmd 64 confirm    apply within 64 blocks
  /tsentity fixcmd undo          put the last run back

Why weren't in-between values "fitted correctly"? The culling part already picks the model the client shows for an
in-between value (Models.pick: highest threshold at or under, later entry wins a tie, NaN takes the fallback);
there is no exact-match lookup in Culling, Models, Variants, Report or the fitted_for signature. The one case that
was sized wrong: a dispatch with NO fallback and a value under every threshold. The client then draws its missing
model (a full cube); the plugin treated it as "no model" and gave it the smallest box, so it was culled while the
cube was on screen. Since 1.4.0 that counts as a full cube.


Removing duplicate displays (/tsentity removeclone)
---------------------------------------------------
/tsentity removeclone [radius] [confirm]   item and block displays that are exact copies of another in the same place
/tsentity removeclone undo                 puts the last removal back

A prop pasted twice, a schematic placed over itself or an editor's leftover duplicate costs as much to draw as the
prop itself and flickers against it. Within the radius (default 16, at most 128; only entities near you are looked
at) two displays are clones when they are:
  - in the same world at the same position (within 0.0001 block on each axis);
  - posed the same: the same billboard and the same effective transform. For a fixed billboard that is the entity's
    yaw and pitch together with its transformation (translation, rotations, scale), so a prop turned 90 degrees by
    its yaw and the same prop turned 90 degrees by its left rotation count as the same. Compared within 0.0001;
  - the same kind of display drawing the same thing: item displays a similar item (same type and components:
    model, custom model data, tint...) in the same item display mode; block displays the same block state.
The same prop anywhere else, or turned or scaled differently, is never a clone. Displays showing air (often anchors
other entities ride on) and text displays are never touched.

One display of each group stays: the first that carries passengers, else the one with the most scoreboard tags and
other plugins' data on it, else the one with the lowest entity id (usually the one loaded first). A clone is only
removed if it carries no passengers and no tag or data the kept one lacks; otherwise it is left alone and counted.

Without "confirm" it reports the groups and how many would go, lists up to 10 of them, and marks them with particles
for a few seconds (green: stays, red just above it: would be removed), with a clickable [Remove]. With "confirm" it
removes them after saving every one whole (an entity snapshot: type, place, rotation, transformation, item or block,
brightness, view range, shadow, glow colour, billboard, width and height, persistent data and scoreboard tags) and
the entity it rode. Undo puts them back exactly as they were (loading their chunks if needed) without refitting or
recolouring them, and puts riders back on their vehicle. The last removal is kept in memory and in
plugins/TSEntity/removeclone-undo.txt, so undo also works after a restart; a new removal replaces it.

Examples:
  /tsentity removeclone              dry run, 16 blocks around you
  /tsentity removeclone 48 confirm   remove the clones within 48 blocks
  /tsentity removeclone undo         put the last removal back

Culling boxes without a custom model: block displays and vanilla items (1.4.0)
-------------------------------------------------------------------------------
Automatic (new displays, and fitted ones whose look changes), and on request with the usual commands:
/tsentity near [radius]   fit every item and block display around you
/tsentity look            fit the item or block display you look at, show the numbers and draw its box
/tsentity fit             the wand's selection and its passengers
/tsentity cullrange       traces block displays and vanilla items from their real shape too

Block displays draw their block from the entity's corner (0..1 in the display's own frame, then its transformation
and yaw/pitch), not centred like an item. The box is worked out the same way as for item displays (the same margin,
padding and square-box rules) from the block's shape, found once per block state and kept:
  - slabs, stairs, doors, trapdoors, fences, walls, panes, gates, beds: Bukkit's collision shape, cut to the block
    (a fence's collision is 1.5 high, its model 1; an open gate has none and gets the full block)
  - carpets one pixel high, snow by its layers
  - models that reach out of their block in the 26.3 client (standing signs, crops, coral fans, fire, campfires,
    levers, repeaters, the piston head...): the two-block cube around the block
  - blocks a pack redraws: with the pack's block state, every model it shows for that state as the cube around the
    block's middle that holds them however the state turns them; with only the pack's models/block/<name>, the
    vanilla shape plus that cube
  - anything else: the full block (every other vanilla block model fits in its block)
  - blocks the client draws in code or not at all (chests, banners, heads and skulls, shulker boxes, decorated pots,
    air, fluids, barriers, light): left alone, as before
These commands only size block displays, never move them: "look shift" and "center" leave them where they are and say
so. /tsentity shift (below) does shift one whose block is listed under collision.block-displays.

Item displays showing a plain vanilla item (no pack has its item definition, it shows a minecraft: model and it has
no custom model data) are fitted in modes NONE and FIXED to a stand-in for what vanilla can draw: its block (for
block items) through vanilla block/block's transform, and a flat 16x16 sprite through item/generated's. Items vanilla
draws bigger (shields, tridents, beds, banners, spyglasses, decorated pots, conduits, some heads) and other modes
(gui, ground, head, hands) are left alone. If a pack redraws the item's vanilla model, only mode NONE is fitted.

Nothing that was already fitted changes: item displays with a pack model are measured exactly as before (a test
checks the boxes bit for bit).

Options (config.yml): fit-block-displays (default true), fit-vanilla-items (default true). Off: those displays are
left as before 1.4.0.

Examples:
  /tsentity near 16           fit everything within 16 blocks, block displays included
  /tsentity look              look at a block display: "minecraft:oak_stairs: width 1.00, height 0.50", its
                              block state and shape, and its box in particles


Exporting a build as a Blockbench model (/tsentity export, 1.5.0)
-------------------------------------------------------------------
/tsentity export [name] [radius]   a build made of block and item displays becomes ONE Java block model (.json)

Which displays, in this order:
  1. the wand's selection, if you have one: the selected display and its whole stack (what it rides on and every
     rider), as /tsentity fit takes it. A radius is ignored then; /tsentity cancel clears the selection.
  2. with a radius: every block and item display within that many blocks of you (at most 64).
  3. otherwise: the build you look at, i.e. the display in your line of sight (within 12 blocks) and every display
     joined to it (each within 1.6 blocks of another, counted from the middle of what it draws; up to 4000).
Text displays are never exported.

The name is optional: without one the export is called build_YYYYMMDD_HHMMSS. Names are lower-cased and anything but
a-z, 0-9 and _ becomes _. A lone number is the radius: "/tsentity export 8" exports everything within 8 blocks under a
dated name. The same name again writes over the earlier export. Tab completion offers earlier exports' names and some
radii. Needs the permission tsentity.export, which tsentity.admin includes since 1.6.1 (before, only ops had it unless it
was given by itself, so builders with tsentity.admin were refused).

/tsentity export --vanilla         once per Minecraft version: gets Minecraft's own models (1.6.1)

A server doesn't have the models of vanilla blocks and items; they are in the game's client jar. Without them an export
leaves those out, and a build of only vanilla blocks says "Nothing to export". Since 1.6.1 the chat then offers
[Get them from Mojang], which is the command above: it downloads the client jar of the server's version from Mojang
(about 40 MB), checks it and keeps it in plugins/TSEntity/vanilla/. Run the export again after it. Needs tsentity.admin.
Nothing is downloaded unless somebody asks for it, and export.client-jar (below) is used instead when it is set.

Every display is drawn the way the game draws it: a block display's block state model (with its x/y turn), an item
display's item definition model with its display context (fixed, head, gui...), the entity's yaw/pitch and its
transformation (translation, rotations, scale). Each cube of each model becomes one element of the export, with any
angle as a rotation (Minecraft 26.x models take x, y and z angles, so nothing has to snap to 22.5 degrees). Faces keep
their texture, UV and rotation. Colours are baked in: a face the game tints (custom model data colours, dyed items,
grass, leaves, water: vanilla's plains colours) gets a tinted copy of its texture instead. The model's elements must
lie within -16..32, so a build bigger than 3 blocks is scaled down to fit and the model's "display" scales it back up
(up to 4x). Billboarded displays (which turn to face the viewer) are drawn as they are placed.

Chat says how many displays and elements went in, how many textures were copied and tinted, and what couldn't be
drawn and why: blocks the game draws in code (chests, banners, heads, shulker boxes), displays of air, and, without a
client jar, vanilla blocks and items.

What it writes, in plugins/TSEntity/exports/<name>/:
  <name>.json                                       a copy of the model, to send or drop anywhere
  assets/<namespace>/models/exported/<name>.json    the model
  assets/<namespace>/items/exported/<name>.json     an item definition: in game it's item model <namespace>:exported/<name>
  assets/<ns>/textures/...                          every texture it uses (from the packs or the client jar), and the
                                                    tinted copies under assets/<namespace>/textures/exported/<name>/

Opening it in Blockbench: File > Open Model and pick assets/<namespace>/models/exported/<name>.json (the one inside
assets, so Blockbench finds the textures next to it). It opens as a Java Block/Item model. A texture shown as missing
(purple and black) wasn't found in the packs or the client jar; chat lists those. To use the model in game, copy the
assets folder into a resource pack and give a display or item the item model <namespace>:exported/<name>.

Options (config.yml, under export:):
  namespace: tsentity   the namespace the model, its item definition and the tinted textures go in.
  client-jar: ""        the Minecraft client jar (minecraft-<version>-client.jar from your launcher's libraries or
                        versions folder), or a folder with its assets unpacked. Models and textures are read from the
                        packs first (the packs: list, in order, URL packs as their downloaded copy) and from this
                        after, so vanilla blocks, vanilla parent models (block/cube_all...) and vanilla textures need
                        it. Empty (default): the jar /tsentity export --vanilla fetched, if it did. Without either
                        the export still works with what the packs have; vanilla blocks and
                        items, and pack models built on a vanilla parent that holds their cubes, are left out and
                        listed, and vanilla textures aren't copied (Blockbench shows them as missing). The vanilla
                        block/block and item/generated display settings are known without it.


Putting an entity where it belongs (/tsentity shift, 1.6.1)
-----------------------------------------------------------
/tsentity shift up       the model is too far beneath its entity: up to 0.5 under it
/tsentity shift down     the model is too far above its entity: down to 0.5 under it
/tsentity shift center   the model is off to one side of its entity: onto it; the height stays
/tsentity shift          up or down by itself, whichever the model needs
/tsentity shift undo     puts the last shift back

The model STAYS IN PLACE: nothing moves on screen. Its translation goes up (down, sideways) and the entity moves the
other way by exactly as much. Afterwards the model's lowest point is exactly 0.5 beneath the entity, which is the bottom
of its culling box (the padding the client adds, Culling.PAD), and no lower. Displays riding it stay in place too.

It takes the display selected with the wand, else the one you look at (within 8 blocks). Needs tsentity.admin.

Blocks: the only block that stops a shift is a FULL block where the entity would end up, because a display inside one is
lit as if it were buried and its model goes dark. Stone, planks and DOUBLE slabs are full blocks. Slabs, stairs, heads,
barriers, glass and anything else that isn't a full block (or lets the light through) never stop it.

Left alone, with the reason: displays riding another entity, models on the ignore list, block
displays whose block isn't listed under collision.block-displays, displays that turn to face the viewer (billboard),
text displays, and models no pack has. After a move the culling box is fitted again and drawn for a few seconds.

"/tsentity look shift" and "/tsentity near shift" (and the shift-below option) are "shift up" for a whole look or radius,
as before. In 1.6.0 "/tsentity shift" moved the model instead and left the entity; 1.6.1 puts that right.

Undo is the server's last shift (not per player), kept in memory and in plugins/TSEntity/shift-undo.txt so it works
after a restart; a new shift replaces it. A display edited since is left as it is.


Settling props onto what's under them (/tsentity settle, 1.6.0)
----------------------------------------------------------------
/tsentity settle [radius] [confirm]   props in the air or sunk come to rest on what's under them
/tsentity settle undo                 puts the last settle back
/tsentity settle boxes                draws the collision boxes settle uses for one prop

"/tsentity settle withphysics" is the same command; the word changes nothing.

Permission: tsentity.settle (default op; tsentity.admin includes it). Builders only: ordinary players can't run it.

Which props: with a radius, every prop within it around you (at most 64). Without one, the prop selected with the
wand (its whole stack), else every prop within settle.radius (default 8). At most settle.max-props (default 200),
the nearest first. A prop is a display at the base of a stack and every display riding it, moved as one.
  - Item displays with a known model (a pack model, or a vanilla stand-in) take part.
  - Block displays take part only when listed under collision.block-displays (a block display is lit by the block it
    is in, and usually sits on the grid on purpose). Without it a block display (and its stack) is left alone.
  - Text displays only ride along.
  - Left alone, with the reason in the listing: displays made from item frames, models on the ignore-offset list,
    item or block displays turned to face the viewer (billboard), props riding a mob or other entity, props more than
    8 blocks across, props that reach into chunks that aren't loaded.

Each prop goes where it would really rest. It drops onto what is under it (up to max-drop), or rises out of what it is
sunk into (up to max-lift), and turns to lie on it: a book on a sloped prop, a plank across two steps (it tips about the
edge it rests on until a second support holds it, as a rigid body does). Steeper than max-tilt, or with its middle over
nothing (it would tip off), it is left alone. The turn goes into the transformation (translation and left rotation). The
entity follows the model down inside its own block (a teleport), so the culling box moves with the model; it never moves
into another block, where its light would change. No model ever ends up below its culling box: if that would take the
entity into another block, the prop is left alone and the listing says so. A prop with a part that turns to face the
viewer (a text label riding it) settles straight down but isn't turned. A prop touching a wall or a block above it with
nothing within 0.25 under it looks mounted (a shelf, a wall lamp, a picture) and is left alone; a prop pressed up to 1/16
block into a wall only touches it.

Without "confirm" it lists what would move (how far, onto what, turned, entity moved), up to 10 props, and what is
left alone and why, and marks them for a few seconds: yellow on props that would move, green outlines where they end
up, red on props left alone. [Apply] runs it again with confirm (around where you stand then). With "confirm" it
moves them, fits each moved display's culling box again and grows view ranges below 1 by the blocks moved / 64 (never
past 1), so one lowered by the wand or /tsentity cullrange still reaches as far from the model as before. A display
changed between the run's reading and the move is left alone. Undo works as shift's, with its own file
(plugins/TSEntity/settle-undo.txt); displays that aren't loaded stay in it for a later undo.

/tsentity settle boxes (the wand's selection, else the display you look at) draws the collision boxes in green and the
bottom of each display's culling box in blue, and says how many boxes each display has and how far its lowest model
point is above (or below) its culling box bottom.

Examples:
  /tsentity settle                  dry run: the wand's selection, else 8 blocks around you
  /tsentity settle 16 confirm       settle every prop within 16 blocks
  /tsentity settle undo             put the last settle back


How settle sees shapes (1.6.0)
------------------------------
A display's collision boxes come from the same model data the culling fit reads. A model with at most
collision.max-boxes elements (default 6) uses each element exactly (turned elements stay turned); a bigger one is merged
into that many boxes, each holding the elements it stands for, so a merged prop can rest a little high, never sunk.
Exact elements are cheap (a few thousand box tests per prop), so raising max-boxes to 12 or 16 is fine for detailed
props. Block collision boxes are the blocks' own, cut to their block (a fence counts as 1 high, as it looks).

Cost: nothing while idle (nothing ticks). A run reads only the display (shift) or the props near you (settle) and the
blocks and props around each, never a whole world, and never loads chunks. Settle solves off the main thread and applies
the moves back on it.

Options (config.yml):
  collision:
    max-boxes: 6          collision boxes per display (see above)
    block-displays: []    block ids that may be moved (minecraft:oak_slab ...), or "*" for all
    ignore-blocks:        blocks props never rest on: they go through to what's below
      - minecraft:barrier
  settle:
    radius: 8             radius without one given and nothing selected (at most 64)
    max-props: 200        props per run, the nearest first
    max-drop: 2.0         how far a model may move down (blocks)
    max-lift: 0.5         how far it may move up, out of what it's sunk in
    max-tilt: 30          the steepest slope it turns to lie on (degrees)

The maths, and its tests, are under src/main/java/com/mikemik44/tsentity: solid (Box: the separating axis test; Shapes:
the boxes; Sweep: straight up and down), shift (ShiftRules: how far each direction goes) and settle (Solver). The design:
docs/physics-plan.md.

Building
--------
gradle build (Gradle 9, Java 25). The plugin jar is build/libs/TSEntity-<version>.jar; the tests run with the build.

Old models into their remakes, by model and colour (/tsentity variant)
----------------------------------------------------------------------
/tsentity variant old                        the wand's selection is the old model
/tsentity variant new                        the wand's selection is its remake, placed exactly over it
/tsentity variant convert [radius] [confirm] swaps the old ones; without "confirm" it only counts them
/tsentity variant undo [radius] | list | remove <model>

An untinted display and a tinted or dyed one of the same model are different (since 1.6.3):
  - Both halves of the pair in the same colour (base and base, red and red): the pair is about the model. Displays in
    any colour are swapped and keep their own, slot 1 to slot 1, whether a slot is a dye or a custom_model_data colour.
  - The colour changes (base to a dyed remake): only displays in the colour it was taught with. Teach one per colour;
    the exact colour always wins over the pair for any colour.
  - No pair for a display's colour, or more colours than the remake has slots: left alone and listed.
A colour equal to the slot's default counts as untinted. The rule: src/main/java/com/mikemik44/tsentity/VariantTint.java.
