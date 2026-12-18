# Physics for display props: plan and decision

Status: **option A (settle) chosen; phases 0 and 1 built in 1.6.0**, as two commands: `/tsentity shift` (one model
straight up, down or sideways) and `/tsentity settle` (props come to rest, turned onto what is under them). Option B
(falling props) is out of scope for TSEntity; option C was ruled out from the start. How to use them: the ReadMe.

The ask (team feedback, 2026-12): "physics simulation, to realistically move and rotate the entity based on
dimensions of models nearby". This doc turned that into concrete options and their cost on a Paper server; it now
also records what was decided and what was built.

## 1. What it could mean

Display entities (item and block displays) have no hitbox, no gravity and no collision. Everything below is
server-side movement of the entity: its position (teleport) and its turn (the transformation's rotation). It has to
work without a client mod, so a client-only effect is not an option.

| Meaning | What players see | When it costs anything |
|---|---|---|
| **A. Settle** (static, one-shot) | A prop placed slightly in the air or sunk into a table drops onto what is under it (blocks or another prop's model) and turns to lie flat on it: a book on a sloped prop, a plank across two steps. | Only when asked (a command). |
| **B. Short-lived bodies** (dynamic) | A prop that loses its support falls with gravity, hits things, tips over and comes to rest. | Only while it moves, and capped. |
| **C. Always-on world physics** | Every prop collides and stacks all the time. | Every tick, for every prop. |

## 2. Decision

**A, and only A, in TSEntity.** No ticking physics and no falling props: both commands are one-shot solves, run when a
builder asks, that cost nothing while idle. B is out of scope for this plugin (it would need a per-tick step, wake/sleep
rules and an event for other plugins' attachments); if it is ever wanted it belongs in a separate plugin that can reuse
the boxes and solver built here. C was never an option: big builds carry tens of thousands of displays, and props
already cost tick time in entity tracking alone.

**The straight move became `/tsentity shift`** (before 1.6.0 was released). Settle first had a plain mode that only
translated models down to their culling box. The team asked for that as a rework of shift, "an inversion of" what it
did: the old shift (still `/tsentity look shift`) moves the entity and keeps the model in place; the new one moves the
model and keeps the entity in place, "up or down dependent on if the model was in the ground, or too far above it",
plus center. Settle keeps the full solve only.

## 3. What was built (1.6.0)

**Shared** (`com.mikemik44.tsentity.solid`):
- **Collision boxes per display** (`Shapes`, `Box`), from the same model data the culling fit reads
  (`Culling.parts`). `Models` already emits every element as exactly 8 corners in `Models.box` order (the
  missing-model cube and the vanilla stand-ins too), so no change to `Models` was needed: each run of 8 corners is
  one element. A model with at most `collision.max-boxes` elements (default 6) keeps every element exactly, as the
  parallelepiped its corners make (turned elements stay turned); a bigger one is merged greedily (the pair whose
  merger adds the least empty room first; models over 64 elements are binned on a 4x4x4 grid first) down to that
  many axis-aligned boxes in model space, then taken through the display's matrix. Merged boxes are never smaller
  than what they hold. Block displays use their block's collision shape.
- **The vertical sweep** (`Sweep`): for each model box and each obstacle, the exact range of heights at which they
  overlap (from the separating axis test), so a move is exact and never passes through anything thin.
- **What is around a display** (`Surroundings`): shapes cached by the display's culling signature and per block state,
  started over when the packs are read again.
- **Moving and undo** (`Moves`): the new transformation, the culling box fitted again, the view range, and the last
  run of each command kept in a file.

**`/tsentity shift [up|down|center] | undo`** (`shift/Shift`, `shift/ShiftRules`): one display, at once. Only the
translation changes. Each direction is one method in `ShiftRules`, and nothing about the directions is anywhere else:
- **down:** to the culling box bottom, stopping early on a block or another prop. Never raises.
- **up:** out of the ground and at least to the culling box bottom. Never lowers. "The ground" is what the model's
  underside is in. Not ground: a wall it is pushed into by up to 0.25 (a short sideways push would free it), a prop it
  is more than 0.5 deep in (a chair under a table), and, for models on tilted feet, the floor their leaning legs dip
  into. A block above in the way, or more than 4 blocks to get out of: left alone, with the reason.
- **center:** the model's middle onto the entity, sideways only.
- **no word:** up when up has something to fix, else down.

**`/tsentity settle [radius] [confirm] | undo | boxes`** (`settle/Settle`, `settle/Solver`, `settle/Hull2`), in
removeclone's style (dry run with particles and a clickable [Apply], confirm, undo). Also on the wand's selection. Drop
onto what is under it (up to max-drop), then turn to lie on it: the support points under the base are found exactly
(every upward face under the base's outline, clipped to it, gives its corners), and the body comes to rest on the facet
of their upper convex hull that lies under its centre of mass, turning about the point it already rests on. Steeper than
max-tilt, or its centre outside every support (it would tip off): left alone. The entity follows the model down inside
its own block (teleport); it never moves into another block. `withphysics` is accepted as an extra word and changes
nothing. `settle boxes` draws a prop's collision boxes (green) and the bottom of each display's culling box (blue).
Settle is self-contained: its class comment lists what to delete if it goes.

**The culling box rule** (both commands): no part of a moved model may end up below its culling box. The box starts
`Culling.PAD` (0.5) under the entity, the padding the client adds to the box on every side. Settle may move the entity
down within its block to keep the model inside its box, and leaves the prop alone when even the bottom of the block isn't
low enough (that would need the entity in another block cell, with other light).

**Settle's limits:** max-drop 2 blocks, max-lift 0.5, max-tilt 30 degrees (config); props touching a wall or a block
above with nothing just under them look mounted and are left alone; block displays only by opt-in (light); props riding
non-displays, made from item frames, on the ignore-offset list, billboarded, over 8 blocks across or reaching into
unloaded chunks are left alone.

**Cost rules kept:**
1. No full scans: only the display shifted, or the displays near the player (or the selection), at most
   `settle.max-props`, and the blocks around each (at most 200,000 block cells a run).
2. Never load chunks: a prop reaching into an unloaded chunk is left alone.
3. Shapes cached by signature; block collision boxes cached per block state.
4. Settle solves off the main thread; entity changes are applied on the main thread, after checking each display
   is unchanged since it was read.
5. Idle cost is zero: nothing ticks.

**Knock-on effects, handled:**
- **Culling.** Each moved display is fitted again once, as a newly placed one (same corners, margin and padding;
  the optional shift-below / shift-sideways entity moves left out, since the command decides where the entity stands).
- **View range.** A range below 1 grows by the blocks moved / 64, never past 1, so ranges lowered by the wand or
  `cullrange` still reach as far as before.
- **Stacks.** Settle moves a display and every display riding it as one; riders follow their base's teleport. Shift
  moves one display's model, and its riders stay.
- **Undo.** The last run of each command (server-wide, like removeclone's), in memory and in
  `plugins/TSEntity/shift-undo.txt` and `settle-undo.txt`.

**Tests:** `BoxTest`, `ShapesTest`, `RigidTest` and `MovesTest` (shapes, the separating axis test including the
edge-edge case a face-only test misses, rebasing a transformation, the undo record), `ShiftRulesTest` and `SolverTest`.

## 4. Phases

0. Groundwork: **built** (1.6.0).
1. On request: **built** (1.6.0), `/tsentity shift` and `/tsentity settle`.
2. On placement (config, off by default): not built; possible later on the same code.
3. Short-lived bodies (B): **out of scope** for TSEntity.
4. Pushing or throwing props, impact sounds: out of scope.

## 5. Questions, as answered

1. Settle (A) or falling props (B)? **A.** "Rotate" means lying on what's below (settle), not tumbling.
2. Which props? **All item displays with a known model;** block displays only by opt-in (`collision.block-displays`).
3. Exact elements or simplified boxes? **Simplified, a few per model** (exact up to `collision.max-boxes` elements).
   Exact elements turned out cheap, so raising `max-boxes` to 12-16 for detailed props is fine.
4. Mass and "decorative": volume of the boxes (centre of mass); no decorative flag yet: barriers are ignored
   (`collision.ignore-blocks`).
5. What moves along: in settle, riders (displays riding the prop). Other plugins' attachments are not moved (no event
   yet).
6. May a settled prop move into another block? **No:** the entity stays in its block cell.
7. After a move: refit once, as a newly placed prop; view ranges kept reaching as far.
8. Undo: **last run only**, kept across restarts in a file, server-wide like removeclone.
9. Servers and budget: it costs nothing until a builder runs it; a run is bounded by radius, prop cap and cell cap.
10. Who may run it: settle **builders only** (`tsentity.settle`, default op; `tsentity.admin` includes it); shift
    `tsentity.admin`, as before.
11. Own solver or a library: **own solver**, no native code, no new dependencies.

Still open:
- Does settle stay, now that shift covers the straight move?
- A model that stands on a floor more than 0.5 under its entity hangs below its culling box, so `shift up` (and `shift`
  by itself) raises it off that floor. Is that wanted, or should such a model be left on its floor?
- The limits in `ShiftRules` (walls 0.25, props 0.5, ground 4 blocks) are first guesses.
- May settle move an entity into another block cell when that's the only way to keep the model inside its box (it
  changes the light)?
- Settle doesn't know tilted feet yet: it rests such models on their leaning legs' lowest corners.
- On placement (phase 2).
