# Bedrock Item & Block Rendering Notes

This document covers how Hydraulic renders modded items and blocks on Bedrock, the
limitations that remain, and why they exist.

## Item icons

Bedrock items need an `icon` texture. Hydraulic resolves one per item in this order
(later sources win):

1. **Builtin texture** — vanilla namespace textures (`itemBuiltinTexture`).
2. **2D icon** — models whose parent chain reaches `item/generated`, `item/handheld`
   or `builtin/generated` render as a flat icon, like the game does.
3. **Fallback texture icon** (`fallbackIcons`) — for items whose model is a modded 3D
   type that creative can't parse, or a model with no elements. The model's layer0
   texture is used as the icon. If the model has no layer0 at all but does have a
   `particle` texture (the texture the game uses for breaking effects), the particle
   texture is used instead.

### Modded item model types

Minecraft looks up item model types in a registry, so a mod can define its own type
(e.g. `create:model/wrench`, `alexscaves:istack`). Creative hardcodes the vanilla
types and throws for anything else, which used to drop the whole item definition.

`ItemSerializerMixin` reshapes these into something creative can parse:

- **Nested references** — a modded type's nested `model`/`base` reference is used
  when present; otherwise the outer `base` is used.
- **No model field** — the type id itself names the model folder, so
  `create:model/wrench` resolves to `create:item/wrench/item`. This matches the
  convention used by the mods tested (create-fly and others bake a sibling layer
  set per name; only the main `item.json` is referenced — the extra baked layers
  are lost on Bedrock, which is acceptable).
- **`minecraft:condition` on a modded property** — the condition can't be matched,
  so the `on_false` branch is used.
- **`minecraft:range_dispatch` on a modded property** — no observable value, so the
  `fallback` is used.
- **`minecraft:select` on a modded property** — the fallback is used, but only when
  it is itself a plain model reference; a modded fallback would fail the same way.
- **`minecraft:special` with a modded nested type** — reshaped like a top-level
  modded type, preferring the nested reference then falling back to the outer
  `base`.
- **`minecraft:composite`** — children are reshaped recursively; unparseable ones
  are dropped so one bad overlay can't kill the whole item. If every child is
  unparseable the composite is left for creative to reject, as before.
- **Tints** — a `minecraft:model` reference carrying a modded tint source is
  stripped of it rather than losing the model.

Items that still can't resolve a model are skipped with a warning
(`Item {} has no item model, skipping`).

## Component-based item variants

Java items can vary their appearance by data component (e.g. a dyed item, a
charged item). Bedrock's equivalent would be per-component icons via Geyser
predicates.

**This is not possible for modded items.** Geyser's predicate support only applies
to vanilla-override item definitions (`CustomItemTranslator` / the
`customItemDefinitions` multimap). For `NonVanillaCustomItemDefinition`, calling
`predicates()` on the API throws `UnsupportedOperationException`. Adding
`HasComponentPredicate` variants for modded items would therefore require a Geyser
core change, not a Hydraulic one.

The least-wrong fallback is a static icon (as above). When a modded item's
appearance depends on NBT/components that Bedrock can't distinguish, the item shows
one static icon for all variants and a debug log is emitted where detectable.

## Block states and properties

### Negative rotations

Some mods write blockstate variant rotations like `"x": -90`, which the game renders
fine but creative rejects ("X rotation must be a positive multiple of 90"), dropping
the whole blockstate. `BlockStateSerializerMixin` normalizes negative rotations into
`[0, 360)` before creative validates them. Every consumer in Hydraulic reduces
rotations mod 360 anyway, so the value is equivalent.

### Unknown property types

Block properties that are neither `IntegerProperty`, `BooleanProperty` nor
`EnumProperty` have no Bedrock property type equivalent. These are registered as
string properties with their serialized name, defaulting to the block's default
state value, with a warning. The block won't vary per state on Bedrock, but it will
at least render instead of failing the whole block registration.

### State sync

Runtime block state changes propagate through Geyser's existing
`JavaBlockUpdateTranslator` → `BlockMappings.getBedrockBlock(state)` →
`UpdateBlockPacket` path. Hydraulic registers a `JavaBlockState` per Java state
(see `BlockPackModule`), so simple state changes reach Bedrock clients. Complex
multi-state blocks (e.g. `create:encased_fluid_pipe` with its `facing`/`active`
combinations) rely on the per-state overrides registered here; the geometry and
rotation come from the matched blockstate variant, with uvlocked rotations baked
into the model where Bedrock has no uvlock equivalent (`UvLockBaker`).

## Item display orientation

Bedrock 1.21.30 changed the default `gui` `item_display_transforms` rotation from
`[30, 225, 0]` to `[30, 45, 0]`, so a block geometry that doesn't set the field
itself renders facing the wrong way in the inventory (and the wrong way when held,
since the same transforms drive the held model). Java's `block/block.json` default
is `[30, 225, 0]`, and a block's `display` section carries the same values in the
same units.

`BlockPackModule.addDisplayTransforms` walks the mod's own block models and
writes each model's Java `display` into the geometry's `item_display_transforms`,
so Bedrock matches Java regardless of the client's own defaults. The pack
library's geometry schema has no usable field for this (its
`ItemDisplayTransforms` type is an empty stub), so the geometry the converter
already built is re-serialised with the transform added and written as an extra
file; the pack writes extra files after the geometries, so the patched file wins.
The transform must go inside each `minecraft:geometry` entry — Bedrock rejects a
geometry file that carries an unknown root-level key, which would make the block
render as a missing-texture cube.

Walking the models directly, rather than the blockstates, matters because dynamic
renderers use models no blockstate references (EG ComputerCraft's modem) and those
still need their display.

The transform is copied from the *stitched* model, because a model only carries
its own `display` and inherits the rest from its parents the way Java resolves an
item's display. Geometries are skipped when the model has no elements (it renders
as Bedrock's `geometry.full_block`, which has no place for a transform) or when a
uvlock-baked variant of the model exists (the rotation is already baked into that
geometry, so a transform on top would rotate it twice). A geometry that already
carries `item_display_transforms` — written by a mod — is left alone.

Traveler's Backpack's backpack is a dynamic model with no blockstate, so
`addDisplayTransforms` never reaches it and the geometry keeps the client's
default gui rotation. `BlockPackModule.fixBackpackOrientation` writes the Java
default gui transform (`[30, 225, 0]`, scale `0.625`) into the backpack
geometries, undoing the half turn 1.21.30 added on top.

## 2D item texture layers

Java stacks an item model's texture layers when it draws a flat icon: layer0 is
the base and each further layer is drawn over it, EG a spawn egg's creature
sprite over the egg shell. Bedrock item textures are a single image, so
`ItemPackModule` bakes the stack into one PNG: for a 2D icon item with more
than one layer, the overlays are composited over layer0 with
`ImageUtil.composite` and written as `<name>_layers.png` (and
`<name>_layers_carried.png` when the item also carries a tint). The item's icon
then points at the composited texture, so the overlay is no longer invisible.
