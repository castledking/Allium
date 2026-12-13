# Item set checks for Allium 1.0.6

| Server | Player setup | Checks passed |
| --- | --- | ---: |
| Paper 1.21.8 | Two connected clients, existing itemdb.yml | 23 |
| Fabric 1.21.11 | Two connected clients, LuckPerms | 39 |
| NeoForge 1.21.11 | Two connected clients, LuckPerms | 39 |
| Fabric 26.4 | Server-side simulated player | 23 |
| NeoForge 26.4 | Server-side simulated player | 23 |

The 26.4 runs used the server's command parser and suggestion tree. They checked the simulated player's inventory and all four equipment slots. Client rendering and network delivery on 26.4 remain untested.

## Reproduction

1. Start with empty inventory and armor slots. Run `/i leathergear` and check for a helmet, chestplate, leggings and boots in inventory order. Clear the inventory and run `/i lset -e`. Each piece should be equipped.
2. Run `/i gset -e` while wearing leather. The leather stays equipped and the four gold pieces go into storage. Run `/i gtools` and check for a gold sword, pickaxe, axe, shovel and hoe.
3. Target an empty player with `/allium:give Alex dgear,dtools -e`. Check diamond equipment and five tools. On Fabric and NeoForge, `/give` and `/item` still use Minecraft syntax.
4. Edit `plugins/Allium/itemdb.yml` and run `/core reload`. Check that the edited aliases take priority and the other bundled aliases still work.

```yaml
aliases:
  starter: leathergear, gtools, APPLE:2
  lset: LEATHER_BOOTS,LEATHER_HELMET
  restricted: STICK,DIAMOND
  invalidset: STICK,NO_SUCH_ITEM
  recursive: recursive,STONE
```

5. With empty slots, `/i starter -e` equips four pieces and puts five tools and two apples in storage. `/i lset` gives only the two configured pieces. Neither invalid alias should deliver anything.
6. On the native servers, grant a non-operator `allium.give` and set `items.give.policy.deny` to `[diamond]`. After reload, `/i restricted 1` should give neither item. Explicitly grant `allium.give.bypass.policy` and check that both arrive. Revoke that permission.
7. Clear the deny list and enable `items.give.policy.permission-based-spawn`. Grant `allium.give.item.minecraft.stick` alone and check that the whole set is refused. Grant `allium.give.item.minecraft.diamond`, then check both items arrive. Check `allium.give.item.minecraft.*` with `/i gtools` and revoke `allium.give` to confirm the command is blocked again.
