# Allium Menus • interactive world displays

Implementation proposal, 30 December 2026. The Menus runtime is unchanged. The types, paths and commands proposed below are future work.

## Decision

Start with a fixed, one-sided world sign made of text, an item and two actions. Let an administrator place several instances of one definition. Let each player see a different sign at the same anchor. A click can open an existing Menus view. Once targeting and cleanup work, add a map wall for detailed images and reuse the same interaction plane over it. Keep the existing inventory and dialog renderers as fallbacks.

Use display entities for labels, icons and motion. Use maps for photos and detailed 2D artwork. A resource pack may improve typography or supply a static background later. It must remain optional. Do not allocate a text display for every pixel of an imported image.

## Where to extend the current addon

The paths in this section are relative to the repository root.

* `addons/menus/src/main/java/codes/castled/menus/MenusPlugin.java` already owns addon lifecycle, configuration swaps, `Entry`, inventory holders, short-lived dialog sessions and command dispatch. Keep the current `reload(boolean publish)` validation boundary. Build a candidate screen catalog with the other candidates and publish all of them in one revision. Existing `/menus validate` must leave the running catalog untouched on errors. Invalidate sessions belonging to a replaced revision.
* `MenuConfig.java` merges `dialogs/` with `guis/`, compiles Allium conditions and validates actions and destinations. A button already has a permission, conditional predicate, label, action, slot and icon. Extract its action parser and authorization checks. A screen button should refer to this same action model. Keep command, first-join, join and Escape triggers unchanged. Use a separate world anchor index instead of registering a join trigger per hologram.
* `MenuViews.java` and `MenuData` own dynamic views and permissions. Continue to call `views.allowedView`, `data().canRun` and `data().canToggle` immediately before an action. Keep `MenuForms`, `DialogRenderer` and `PaperDialogs` available for text editing, confirmation and clients that cannot use projected controls. Keep `EscapeMenuPack` independent. Its datapack does not provide client textures.
* `MenuIcons` and `MenuItemText` already resolve item references and rendered names. Adapt those outputs to a display item by copying a single preview stack. No inventory movement should be associated with a visual icon.
* `allium-api/.../AddonConnection` already exposes conditions, text and owner scheduling. `AddonText.legacy` formats text. It does not resolve per-player PlaceholderAPI values itself. Add an optional, versioned service in Allium API implemented by core around `src/main/java/codes/castled/allium/placeholder/PlayerPlaceholders.fill` and `.relational`. This preserves Allium's native placeholders with PlaceholderAPI absent. Do not cast an addon connection to the core plugin or link the addon directly to an optional expansion.
* The existing addon targets Java 21 and separates Paper-specific sources. Keep that boundary. Stall targets Java 25. A common geometry library would need to build for the lowest target and be free of server classes.

## Suggested components

| Location | Responsibility |
| --- | --- |
| `menus.display.model` | Immutable ScreenDefinition, Element, Rect, Anchor, Visibility, Keyframe and ActionRef records. No live Player, world, inventory or callback in a saved definition. |
| `menus.display.config` | Parse versioned definitions, reject duplicate IDs, invalid actions, missing images and cycles in nested menus. Compile conditions and animation timelines once. |
| `menus.display.world` | AnchorStore, ChunkIndex and WorldDisplayService. Persist individual placements independently from reusable templates. |
| `menus.display.layout` | Plane, local coordinates, clipping, text measurement, z-order, pagination, focus traversal and hit testing. Pure JVM tests. |
| `menus.display.session` | Per-viewer attachment, spawned IDs, last sent state, distance, focus, locale, resource-pack state and expiration. Reverse index by viewer and by anchor. |
| `menus.display.render` | Scene compiler, diff, display transport, map transport and inventory/dialog fallback. Version-specific metadata and packet constructors live in adapters. |
| `menus.display.assets` | Bounded image decoder, resampling, palette conversion, tile cache, map ID leases and per-connection dirty rectangles. |
| `menus.display.input` | Aim samples, click routing, debounce, occlusion, nearest-hit arbitration, interaction hand and per-player action cooldowns. |
| `menus.display.editor` | Drafts, selection, private preview, undo/redo, permissions, validation and atomic publish. |

Use one registry owned by the addon, with lifecycle methods for load, reconfigure and close. No repeating task per component. A service exported to other addons should take stable IDs and immutable requests.

### Proposed API

| Operation | Result and contract |
| --- | --- |
| `compile(ScreenDefinition, Assets, ActionRegistry)` | A compiled screen or diagnostics carrying source file, element ID and field. |
| `place(ScreenId, WorldAnchor, expectedRevision)` | A durable placement ID. Validate the world, bounds and editor permission before publishing. |
| `show(ViewerId, PlacementId, RenderContext)` | An idempotently closeable session handle. Resolve visibility before allocating transport IDs. |
| `invalidate(ViewerId, DependencyKey)` | Re-evaluate just the elements subscribed to a changed value. |
| `pick(Plane, Ray, Layout)` | Optional nearest enabled hotspot plus local coordinates. No game state mutation. |
| `dispatch(ViewerId, SessionId, Revision, ElementId, Gesture)` | A validated action result. Never accept a command, target player or price from a client click. |
| `registerAction(namespace, validator, authorizer, executor)` | Scoped registration handle. Close on addon unload and invalidate referencing sessions. |
| `dispose(PlacementId)` | Remove the record and all per-viewer visuals. Chunk unloading closes a view without deleting the record. |

The caller supplies IDs. The server resolves the current player on the owner scheduler and rereads permissions, distance, conditions and action registration. A purchase, teleport or moderation action still goes through its owning service. A cooldown alone is insufficient protection for a non-repeatable operation. Reuse the owning service's operation ID or confirmation token.

## Format to prototype

Use `plugins/Allium/addons/Menus/screens/` for templates, `placements/` for world instances and `images/` for local source artwork. Define logical pixels from the top left. Width and height are in logical pixels, the anchor is the screen centre in blocks and the normal points toward the intended audience. Store the persistent world UUID and an optional readable world key. A mismatched world stays dormant until explicitly rebound.

```yaml
schema: 1
id: travel_board
canvas: {width: 384, height: 256, width-blocks: 3}
fallback: "menu:settings"
view: {range: 24, interact-range: 5, occlusion: blocks, facing: fixed}
elements:
  - id: art
    kind: image
    rect: [0, 0, 384, 256]
    file: harbor.png
    fit: cover
    renderer: map
  - id: shade
    kind: panel
    rect: [12, 140, 360, 104]
    argb: "#DC122331"
    z: 1
  - id: greeting
    kind: text
    rect: [24, 152, 336, 18]
    text: "Welcome, {viewer_name}"
    overflow: ellipsis
    z: 2
  - id: compass
    kind: item
    rect: [28, 188, 32, 32]
    item: minecraft:compass
    z: 3
  - id: routes
    kind: button
    rect: [76, 182, 136, 44]
    label: "Travel"
    permission: allium.warp
    action: "view:warps"
    hover: {scale: 1.035, ticks: 3, background: "#FF216B6B"}
    z: 3
  - id: homes
    kind: button
    rect: [224, 182, 132, 44]
    label: "Homes"
    action: "view:homes"
    z: 3
---
schema: 1
id: spawn_harbor
template: travel_board
world-uuid: "00000000-0000-0000-0000-000000000001"
position: [14.5, 72.0, -38.5]
normal: [0, 0, 1]
up: [0, 1, 0]
revision: 7
```

Save the two documents in separate files in the first implementation. An unanchored, viewer-relative menu uses the same template with a temporary eye-relative plane. A floating hologram can omit the canvas dimensions and stack text, item and block lines vertically. Support fixed yaw, vertical billboard and camera-facing text. Interactive surfaces must use the same facing basis for rendering and picking. A physical map wall initially supports only axis-aligned anchors, with whole-block tile sizes. Validate that the artwork projection and hotspot aspect ratio agree. Keep half-open rectangles, stable IDs and an explicit z-index. Ties resolve in reverse paint order. Reject unknown fields and impossible rectangles during validation.

## Rendering, input and lifetime

1. On chunk load, visit only the placement index for that world and chunk. Spawn nothing until an eligible player is within range and knows the chunk. No forced chunk loads. Use hysteresis at the view boundary. Re-evaluate nearby anchors after movement across cells and periodically for permissions. Keep the last relevant player world and connection identity.
2. Compile public static elements once. Resolve personal values on the viewer's owning scheduler. Cache personal text by viewer, locale, template revision and dependency version. Use event invalidation for balances, homes and permissions, then a bounded refresh interval for external placeholders. Apply relational values only with an explicit subject. Treat dynamic output as text and cap its length. Never parse expanded text as actions, selectors, markup or configuration.
3. Prefer per-viewer packet entities. Lease unique numeric IDs and UUIDs, send spawn plus initial metadata, then diff by element ID and value. Dismiss with a batched removal packet. Keep packet work on an appropriate connection context and world access on the owning region. A persistent world placement is data on disk. Its transient display entities must never be written to chunk NBT. If using Bukkit entities for a shared public sign, make them non-persistent and tag them for cleanup. Avoid real entities for private UI.
4. Use display interpolation for hover, translation, scale, rotation, opacity and page transitions. Send only the target state, duration and start. Reuse the last sampled pose when interrupted. Keep the hitbox stable through hover enlargement. Move the hitbox with the actual panel for a moving surface or suspend clicks for the transition. Avoid rewriting map tiles to animate a button.
5. For camera ray origin O, direction D, centre C and normalized normal N, compute `t = dot(C - O, N) / dot(D, N)`. Ignore parallel rays, back-face hits, non-finite values and hits outside reach. Set P to `O + tD - C`. Project P onto orthonormal right and up. Convert to `x = W × (0.5 + dot(P, right) / widthBlocks)` and `y = H × (0.5 - dot(P, up) / heightBlocks)`. A fixed plane uses world units. FOV and aspect affect what fits in view, not which point the ray intersects. Use a scale preset, paging and an inventory escape for narrow screens.
6. For a click, recompute aim from server-accepted orientation. Ray-trace only through loaded blocks to test occlusion. Pick the nearest visible plane, then the highest enabled hotspot. Deduplicate main/offhand, use and swing events from one gesture. Reserve a reliable secondary gesture for empty-hand air and accessibility. A vanilla interaction entity can supply a shared coarse click target when a platform lacks an input hook. Check claim rules and avoid cancelling unrelated block use. Keep callbacks off packet decoder threads.
7. Check the same action and permission rules as inventories and dialogs at click time. Allow typed actions such as `view:warps`, `menu:settings`, close, back and registered toggles. Add player commands only via explicit validated templates. Privileged console actions require a separate allowlist, fixed argument types and audit logging. Player text and placeholders never select commands. Reject stale session IDs after editing or reload.
8. On quit, death, teleport, world change, chunk unload, permission loss, reload or disable, close visible sessions, release map references and discard queued diffs and hover state. A reconnect gets fresh IDs and a full baseline. Cross-region changes use immutable snapshots and revision checks. Keep disk reads and image decoding off tick threads.

## Image import tradeoffs

| Approach | Quality and transparency | Bandwidth and entity count | Animation, compatibility and server cost |
| --- | --- | --- | --- |
| Tiled maps | 128 × 128 indexed pixels per tile. Palette conversion and dithering affect gradients. Transparent pixels are limited and the backing frame or wall matters. No continuous alpha. | One visible frame per tile, one map ID per distinct live tile unless intentionally shared. Full tile is 16,384 color bytes before packet overhead and compression. Send dirty rectangles and retain static tiles across viewers. | Vanilla Java clients. Axis-aligned walls are easiest. Precise control of map IDs and packet differences needs a platform adapter. Expensive for full-frame video. Test proxy and Bedrock translation separately. |
| Colored text backgrounds | Arbitrary panel colors and opacity. Rectangles have clean edges, fine photographs require many primitives. | A naïve 128 × 128 raster needs 16,384 entities. Merge runs and rectangles and reject imports above a hard budget. Even static packet entities cost client draw work. | Good for bars, icons and sparse diagrams. Per-component interpolation is inexpensive for a few primitives. Requires display-compatible clients. Avoid for dense images. |
| Pack bitmap fonts or custom models | Authored textures can retain detailed artwork and alpha within the chosen model/render pipeline. Verify scale, sampling, tint, clipping and glyph ascent on each supported client. | A glyph or item model can cover a large area with one display. Pack distribution and texture memory are the main fixed costs. | Good for repeated branded assets and sprite animation. Updates require asset publishing and acceptance. Supply the pack-free path for decline, download failure and translated clients. |
| Hybrid | Map mosaic supplies the static image. Display text stays legible and personal, with independent hover panels and item previews. | One set of tiles plus a small overlay. Static art changes rarely. Hover updates only the affected viewer and element. | Recommended first image mode. Keep one shared transform, a small depth separation and a single input plane. Check depth ordering, alignment and culling from oblique angles. |

For the example 384 × 256 board, six tiles carry 98,304 raw color bytes per full send. Ten full updates per second to 20 players would send 19,660,800 raw color bytes per second before headers, transport compression and entity traffic. A 32 × 24 dirty rectangle inside one tile needs 768 color bytes. These calculations estimate payload size. Measure actual traffic separately. Confirmed against the local 26.4.1 `MapItemSavedData.MAP_SIZE` and its `MapPatch` byte array. Validate the on-wire encoding per supported version.

### Asset pipeline

* Start with administrator-provided local PNG and JPEG files. Resolve real paths underneath the image folder, refuse traversal and symlinks outside it, validate format and dimensions before allocating the full raster, and bound encoded bytes, decoded pixels, frames, memory and decode time. Start with proposals of 8 MiB encoded, 4 megapixels decoded and one frame. Reject animated or malformed input with an actionable diagnostic. Keep remote fetching out of the first version.
* Decode to a normalized color space on a bounded worker pool. Apply cover, contain or stretch explicitly. Resample once at final canvas size. Quantize with the actual target palette and optional ordered dithering across the entire board before slicing, so tile boundaries do not introduce seams. Allow a matte color or binary transparency threshold for maps.
* Cache immutable tiles by source digest, crop, dimensions, palette version, alpha mode and dither settings. Keep one budget for decoded assets and another for per-viewer last-sent state. Persist world map allocations through the server's map allocator or an isolated coordinated packet ID service. Never guess unused global map IDs. Stop the vanilla renderer from rewriting plugin-owned canvases and reconcile leases after restart.
* Compare tile generations first, then bounding rectangles or fixed dirty regions. Queue full baselines ahead of animations, throttle per viewer, collapse superseded frames and expire requests after a world change. Do not continuously send static frames. Start with static map support and measure before allowing animation.

## Administrator experience

Propose `/menus display create <id>`, `edit`, `place`, `move`, `list` and `remove` under a dedicated editor permission. Use Menus' existing inventory or dialog controls even when the display backend is unavailable. Pick the target block face and snap to its centre. Show a private ghost preview and corner handles. Provide nudges in pixels and blocks, yaw, scale, line spacing, layers, duplicate, delete, alignment, image crop, placeholder preview, action, permission and animation editors. Show computed tile and element counts before saving. Let administrators preview as a regular viewer without actually executing privileged actions. Keep a revisioned draft, undo stack, per-placement edit lock, cancel path and compare-and-swap publish. Validate, persist a temporary file and atomically replace it before broadcasting the new revision. Keep the old revision available on failed edits.

## Milestones and acceptance tests

1. **Geometry and schema.** Unit-test known hit points at yaw 0°, 90° and 180°, tilted planes, FOV presets, exact edges, occlusion, competing panels, mirrored axes and invalid values. Reject broken references and verify a failed candidate reload leaves the visible old revision usable.
2. **World hologram.** Place one text, one block and one item line. Test restart, teleport, world replacement, movement across chunks, unloaded anchors, repeated edit/disable cycles and two regions. Verify no forced chunk loads, orphan entities or duplicate IDs. After initial packets, a static scene sends zero redundant metadata.
3. **Personal screen.** Two viewers see different names, balances and allowed actions. Revoke permission while hovering. Confirm the old target cannot execute. Test missing PlaceholderAPI, failed expansion, translated client, declined pack and inventory fallback. Confirm duplicate hand events cause one action and an expired session triggers none.
4. **Image proof.** Import a six-tile image containing transparency, gradients and sharp boundaries. Compare palette error, tile seams, initial bytes, dirty rectangle bytes and idle traffic. Test a boundary-spanning update, client reconnect, normal map ID collision, invalid images and overload cancellation. Verify a static image never refreshes solely because a label changed.
5. **Editor and performance.** Two editors race on the same placement. Reload while a decode is pending. Profile 1, 20 and 100 viewers and 1, 10 and 100 nearby anchors. Record p50/p95 tick impact, wire bytes per viewer, client FPS, heap after repeated joins and render queue depth. Set budgets from these measurements. Make idle packet counts and bounded cleanup regression tests.
6. **Reuse decision.** Compare the pure geometry tests with Stall's `Screen`, the per-viewer metadata diff in `PacketSurface` and session lifecycle in `FabricDisplays`. Share the math and adapters only after confirming licenses, Java target, mappings and packaging. Keep Stall shop permissions, inventory mutations and transaction state out of the display library.

## Reference points

[GlacierTabletop](https://github.com/AkilaWasTaken/GlacierTabletop/tree/ba56bea13ca8e6719edb5b69284f8ad911ff1db2) separates screen geometry, hotspot routing and runtime state. Its MIT license requires preserving notices if implementation code is reused. This handoff proposes independent components. [Paper's display entity documentation](https://docs.papermc.io/paper/dev/display-entities/) covers transformations, interpolation and display lifetime. [Spigot MapCanvas](https://hub.spigotmc.org/javadocs/bukkit/org/bukkit/map/MapCanvas.html) is the baseline for the raster adapter. Use the local server implementation to check version-specific packet behavior. ExcellentShop's chest showcases were a visual and management reference for Stall. No ExcellentShop source is needed for this proposal.
