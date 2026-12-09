# Rollback, restore and undo

| Command | What it does |
| --- | --- |
| `/sg rollback <keys>` | Puts things back the way they were before the matching changes |
| `/sg restore <keys>` | Re-applies changes that were rolled back |
| `/sg undo` | Reverses your last rollback or restore |
| `/sg rbqueue` | Shows and manages running rollbacks |

All need the `spyglass.rollback` permission. Rollback and restore use the same keys as [search](searching.md).

## Always search first

A rollback changes the world, so check what it matches before you run it:

```
/sg search p:griefer t:6h r:100      # look at what matched
/sg rollback p:griefer t:6h r:100    # then roll it back
```

!!! warning "Keep rollbacks narrow"

    A rollback with `-g` and no `p:` changes every matching block on the server, including other players' legitimate building. Always name the player, cause or area you mean.

    Rollbacks run from the console can't be reversed with `/sg undo`, so run big ones in-game.

The [same defaults](searching.md#where-and-when-it-looks) apply: 250 blocks around you and the last 4 hours, unless you say otherwise. There's no size limit. Rollbacks run off the main thread, so the server keeps its TPS even for millions of blocks.

## What gets rolled back

By default a rollback restores **blocks**. Two flags add more:

| Flag | Adds |
| --- | --- |
| `--containers` | Chests and other containers: placing back destroyed ones, overwriting live ones, and reverting items put in or taken out |
| `--entities` | Animals and mobs players killed come back to life. Paintings, item frames and cushions that were taken down are hung back exactly as they were (art, facing, framed item, rotation), and ones that were put up are taken down |

Without `--containers`, a rollback never places, replaces or empties a container, so chest contents are left alone.

Deaths that a player didn't cause (a zombie burning at dawn, a mob in lava) are never brought back, even with `--entities`. The summary counts them as skipped, with the reason "death not caused by a player".

Chat, commands, logins and other records that don't change the world are never touched.

### What a restored block keeps

A restored block comes back with the data its block entity held when it was logged, not as a blank copy:

- Signs: text on both sides, dye colour, glowing text and wax.
- Player heads: the owner and skin, and a note-block sound if one was set.
- Spawners: the mob and the spawn settings (delays, count, ranges).
- Lecterns: the book and the open page. Chiseled bookshelves, decorated pots and shelves: their items.
- Banners: patterns. Jukeboxes: the disc. Decorated pots: sherds.
- Campfires: the food cooking on them. Beacons: the chosen effects. Command blocks: the command.
- Beehives: the remembered flower. Suspicious sand and gravel: the buried item. Crafters: disabled slots.
- Custom names (a renamed chest or banner) and unopened loot tables.

Not restored: the bees inside a beehive, a spawner's list of alternative mobs, trial spawners and vaults, and text formatting on signs (the words come back, colours and styles inside the text don't).

Records logged by Spyglass 1.1.4 and earlier only kept container contents, sign text, banner patterns, jukebox discs and pot sherds, so blocks from those records come back without the rest. A lectern, chiseled bookshelf or jukebox from such a record comes back empty and shows as empty, rather than claiming a book or disc it doesn't have.

## Rollback overwrites what's there now

Each block is set back to its recorded state, whatever is there now. That's what you want for griefing: if water, lava or fire spread into the area afterwards, the rollback still puts the original blocks back.

The catch: if another player legitimately built in those same spots afterwards, the rollback overwrites their work too. Keep rollbacks tight with `p:`, `r:` and `t:`.

If a rollback destroys a container that had items in it, those items aren't lost. They go to [salvage](salvage.md).

Water and lava aren't replayed block by block. After a rollback, they flow again naturally from the restored terrain.

## Undo

```
/sg undo
```

Reverses your most recent rollback or restore. Run it again to keep going back, newest first.

- Undo works on **your own** operations from the **last 24 hours**. It's in-game only; rollbacks run from the console can't be undone with it.
- There's no redo. To redo a rollback you undid, run the same `/sg rollback` again.
- Items a rollback destroyed come back through [salvage](salvage.md), not undo.

## Restore

`/sg restore <keys>` re-applies changes a rollback reverted, oldest first. It takes the same keys and flags as rollback.

## The rollback queue

Rollbacks run one at a time; others wait their turn.

```
/sg rbqueue              # running, waiting and resumable jobs
/sg rbqueue stop         # stop the running job after its current batch
/sg rbqueue cancel <id>  # cancel a waiting or running job
/sg rbqueue resume <id>  # finish a job a crash or restart interrupted
```

If the server crashes during a rollback, the job shows up as resumable after the restart. `resume` picks up where it stopped and ends with the same result.

## Examples

```
# Undo everything a griefer did nearby in the last 6 hours
/sg rollback p:griefer t:6h r:100

# TNT crater: TNT a player lit counts as that player
/sg rollback p:griefer t:1h r:30

# Creeper damage in the last hour
/sg rollback c:creeper t:1h r:50

# Everything a player placed or broke, anywhere, in the last 2 hours
/sg rollback p:Bob a:place,break t:2h -g

# A raided base: blocks plus the chests they broke and emptied
/sg rollback p:griefer t:6h r:100 --containers

# From the console or RCON: an area around a point, or between two corners
/sg rollback p:griefer t:6h r:30@100,64,-200 w:world
/sg rollback c:tnt t:1h box:80,50,-220,120,90,-180 w:world

# Put back blocks broken inside your WorldEdit selection
/sg rollback a:break t:1h -we

# Rolled back the wrong player's builds? Put them back
/sg restore p:Builder t:1d r:50
```

!!! tip "Who gets blamed for explosions?"

    TNT a player lit is logged as that player, so `p:<name>` covers the crater, including chain reactions it sets off. Spyglass also credits TNT that no player lit directly, where it can trace who was behind it:

    - **Redstone:** the player who placed the TNT block.
    - **Dispenser:** the last player who put TNT into that dispenser by hand.
    - **Fire:** the player who lit the fire, else the player who placed the TNT.

    These still count as the environment, and fall back to `c:tnt`, when the trace is missing: after a server restart (the block tags live in memory), for TNT moved by a piston, placed by WorldEdit or another plugin, or fed to a dispenser by a hopper, and for TNT minecarts. Creepers and other mob explosions are always logged under their cause. Use `c:tnt` or `c:creeper`.

    After a rollback that names a player, Spyglass checks the same area and time window for blast and fire damage with no player source. If it finds some, the summary adds one line with the count, the causes and the `/sg rollback c:...` command that covers them. Check it with `/sg search` first: those changes may not be the griefer's.
