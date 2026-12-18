# Physics for display props: plan and decision

Status: **option A (settle) chosen; phases 0 and 1 built in 1.6.0** (`/tsentity settle`). Option B (falling props)
is out of scope for TSEntity; option C was ruled out from the start. How to use it: the ReadMe, section "Settling
props onto what's under them".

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

**A, and only A, in TSEntity.** No ticking physics and no falling props: settle is a one-shot solve, run when a
builder asks for it, that costs nothing while idle. B is out of scope for this plugin (it would need a per-tick
step, wake/sleep rules and an event for other plugins' attachments); if it is ever wanted it belongs in a separate
plugin that can reuse the boxes and solver built here. C was never an option: big builds carry tens of thousands of
displays, and props already cost tick time in entity tracking alone.

## 3. What was built (1.6.0)

**Phase 0, groundwork:**
- **Collision boxes per display** (`settle/Shapes.java`, `settle/Box.java`), from the same model data the culling
  fit reads (`Culling.parts`). `Models` already emits every element as exactly 8 corners in `Models.box` order (the
  missing-model cube and the vanilla stand-ins too), so no change to `Models` was needed: each run of 8 corners is
  one element. A model with at most `settle.max-boxes` elements (default 6) keeps every element exactly, as the
  parallelepiped its corners make (turned elements stay turned); a bigger one is merged greedily (the pair whose
  merger adds the least empty room first; models over 64 elements are binned on a 4x4x4 grid first) down to that
  many axis-aligned boxes in model space, then taken through the display's matrix. Merged boxes are never smaller
  than what they hold. Block displays use their block's collision shape. Cached by the display's culling signature
  (`signatureOf`) and started over when the packs are read again.
- **`/tsentity settle boxes`** draws a prop's collision boxes (green) and the bottom of each display's culling box
  (blue) with particles, and says how the boxes were built (named under settle rather than the planned
  `/tsentity physics show`, since settle is the only physics there is).
- **Unit tests** for box building (`ShapesTest`, `BoxTest`), the separating axis test (including the edge-edge case
  a face-only test misses), the vertical sweep, and the solve (`SolverTest`).

**Phase 1, settle on request:** `/tsentity settle [withphysics] [radius] [confirm] | undo`, in removeclone's style
(dry run with particles and a clickable [Apply], confirm, undo of the last run kept in a file). Also on the wand's
selection. Two modes, decided in one place (`Solver.solve`):

- **Plain** (`/tsentity settle`): the model moves straight down to the bottom of its culling box, stopping on a block
  or another prop in the way (never through it, and nothing below the box bottom is looked for). A model hanging
  below its culling box, or sunk into what is under it, moves up. Only the translation changes; the entity never
  moves, so its light stays its original spot's.
- **withphysics**: the resting pose. Drop onto what is under it (up to max-drop), then turn to lie on it: the
  support points under the base are found exactly (every upward face under the base's outline, clipped to it, gives
  its corners), and the body comes to rest on the facet of their upper convex hull that lies under its centre of
  mass, turning about the point it already rests on. Steeper than max-tilt, or its centre outside every support
  (it would tip off): left alone. The entity follows the model down inside its own block (teleport); it never moves
  into another block.

**The culling box rule** (both modes): no part of a settled model may be below its culling box. The box starts
`Culling.PAD` (0.5) under the entity, the padding the client adds to the box on every side. Plain settles exactly
onto that bottom when nothing is in the way; withphysics may move the entity down within its block to keep the
model inside its box, and leaves the prop alone when even the bottom of the block isn't low enough (that would need
the entity in another block cell, with other light).

**Limits:** max-drop 2 blocks, max-lift 0.5, max-tilt 30 degrees (config); never through a block or another prop;
a settled entity never leaves its block cell; props touching a wall or a block above with nothing just under them
look mounted and are left alone; block displays only by opt-in (light); props riding non-displays, made from item
frames, on the ignore-offset list, billboarded, over 8 blocks across or reaching into unloaded chunks are left alone.

**Cost rules kept:**
1. No full scans: only displays near the player (or the selection), at most `settle.max-props`, and the blocks
   around each prop (at most 200,000 block cells a run).
2. Never load chunks: a prop reaching into an unloaded chunk is left alone.
3. Shapes cached by signature; block collision boxes cached per block state.
4. The solve runs off the main thread; entity changes are applied on the main thread, after checking each display
   is unchanged since it was read.
5. Idle cost is zero: nothing ticks.

**Knock-on effects, handled:**
- **Culling.** Each moved display is fitted again once, as a newly placed one (same corners, margin and padding;
  the optional shift-below / shift-sideways moves left out, since settle decides where the entity stands).
- **View range.** A range below 1 grows by how far the model moved, never past 1, so ranges lowered by the wand or
  `cullrange` still reach as far as before.
- **Stacks.** A display and every display riding it move as one; riders follow their base's teleport.
- **Undo.** The last run (server-wide, like removeclone's), in memory and in `plugins/TSEntity/settle-undo.txt`.

## 4. Phases

0. Groundwork: **built** (1.6.0).
1. Settle on request: **built** (1.6.0).
2. Settle on placement (config, off by default): not built; possible later on the same solver.
3. Short-lived bodies (B): **out of scope** for TSEntity.
4. Pushing or throwing props, impact sounds: out of scope.

## 5. Questions, as answered

1. Settle (A) or falling props (B)? **A.** "Rotate" means lying on what's below (withphysics), not tumbling.
2. Which props? **All item displays with a known model;** block displays only by opt-in (`settle.block-displays`).
3. Exact elements or simplified boxes? **Simplified, a few per model** (exact up to `settle.max-boxes` elements).
   Exact elements turned out cheap, so raising `max-boxes` to 12-16 for detailed props is fine.
4. Mass and "decorative": volume of the boxes (centre of mass); no decorative flag yet: barriers are ignored
   (`settle.ignore-blocks`).
5. What moves along: riders (displays riding the prop). Other plugins' attachments are not moved (no event yet).
6. May a settled prop move into another block? **No:** the entity stays in its block cell.
7. After a move: refit once, as a newly placed prop; view ranges kept reaching as far.
8. Undo: **last run only**, kept across restarts in a file, server-wide like removeclone.
9. Servers and budget: it costs nothing until a builder runs it; a run is bounded by radius, prop cap and cell cap.
10. Who may run it: **builders only** (`tsentity.settle`, default op; `tsentity.admin` includes it).
11. Own solver or a library: **own solver**, no native code, no new dependencies.

Still open: whether plain mode may let a model drop past its culling box (the entity would then have to move, which
plain never does), whether withphysics may move an entity into another block cell when that's the only way to keep
the model inside its box (it changes the light), and settle on placement (phase 2).
