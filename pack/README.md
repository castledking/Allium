# Core resource pack

Allium bundles one `pack/allium-core-pack.zip`. It contains the hide module's unknown-command
completion message, seven Invsee slot icons, and the legacy power tool models.

| Tool | Legacy item model | Custom model data |
| --- | --- | --- |
| Lazy Axe | `nexo:tree_axe` | `1001` |
| Spawner Changer | `nexo:spawner_changer` | `1002` |
| Mob Disarmer | `nexo:mob_disarmer` and its charge variants | `1004–1007` |
| Phantom Obliterator | `nexo:phantom_obliterator` and its charge variants | `1008–1011` |
| Staff Handcuffs | `nexo:handcuffs` and `nexo:handcuffs_restrained` | `1012–1013` |
| Claim Handcuffs | `nexo:claim_handcuffs` and `nexo:claim_handcuffs_restrained` | `1014–1015` |
| Invsee slot icons | Light gray stained glass pane | `2577100–2577106` |

New and adopted tools use these legacy values. A depleted or broken sword tool uses the same
empty-charge model. Older handcuffs with `template:fishing_rod_*` models also resolve. Already
signed tools refresh their appearance when equipped or used, preserving their item state.

Clients through 1.21.3 can resolve the tools through their numeric carrier overrides. Clients on
1.21.2 and newer also support the legacy `item_model` component directly. The 1.21.4+ overlay
includes numeric dispatch for the Invsee pane. The legacy tools use their own item definitions
on those clients, so vanilla carrier definitions from other packs can be used alongside them.
The local SF pack also includes a 1.21.11+ overlay for the original Spawner Changer geometry.

## Building and delivering

`./gradlew shadowJar` generates the pack at `build/pack/allium-core-pack.zip` and bundles it in
`build/libs/Allium.jar`. For a local SF build, pass `-PsfPlugins=/path/to/LegacySFResources`.
This checkout also detects `/mnt/storage/LegacySFResources`. The SF archive is read locally
for its original tool textures and Spawner Changer model. Use `-PdistributablePack=true` for
public builds. The public pack uses the checked-in textures and vanilla carrier textures for
the Lazy Axe and Spawner Changer. Keep the SF artwork in local builds.

`resource-pack.owner: rpm-export` writes the core ZIP into ResourcePackManager's mixer and
exports each enabled addon pack separately. `resource-pack.owner: standalone` serves Allium's
pack and includes addons that use `resource-pack.delivery: allium` in the download. A local
`resource-pack.pack-file` can supply different artwork with the same model paths.

The export uses `settings.unknown-command-completion-help-message` from `hide.yml`. It removes
Allium's translation when the hint or the hide module is disabled.

## Verification

The generator writes a deterministic ZIP. `PackValidator` checks model and texture references,
vanilla carrier parity, pack formats, legacy model IDs, and numeric dispatch on older clients.

```sh
java -cp build/libs/Allium.jar codes.castled.allium.pack.CorePackMain validate \
  build/pack/allium-core-pack.zip pack/manifest.json \
  --lane 26.3 97.1 /path/to/26.3-client.jar
```
