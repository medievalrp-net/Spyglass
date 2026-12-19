# Common situations

Ready-made commands for the problems staff run into most. Replace the names, times and radius with your own. Always run the search first, and only run the rollback once the results look right.

## Clean up a griefed base

Stand in the base and check what the griefer did:

```
/sg search p:griefer t:6h r:100
```

Roll it back, including the chests they broke or emptied:

```
/sg rollback p:griefer t:6h r:100 --containers
```

If the rollback overwrote a chest someone filled afterwards, those items are in `/sg inventory`. If the result looks wrong, `/sg undo` reverses the whole rollback.

## Find out who broke or placed a block

Run `/sg tool` and left-click the block. If the block is gone, right-click the face of the block next to where it was. Run `/sg tool` again to put the wand away.

## Items stolen from a chest

Stand next to the chest and see who took what:

```
/sg search a:withdraw r:3 t:1d
```

Put the items back in the chest:

```
/sg rollback a:withdraw p:thief r:3 t:1d --containers
```

This refills the chest. It doesn't take the items away from the thief.

## Check a player for x-ray

```
/sg search p:Steve a:break b:diamond_ore,deepslate_diamond_ore,ancient_debris t:1w -g
```

Compare it with how much ordinary stone they mined in the same week. Someone using x-ray digs straight to ores and breaks very little stone:

```
/sg search p:Steve a:break b:stone,deepslate t:1w -g
```

## Explosions

TNT a player lit counts as that player, so a normal rollback covers the crater:

```
/sg rollback p:griefer t:1h r:30
```

TNT set off by redstone counts as the player who placed it, TNT fired from a dispenser as the player who last loaded that dispenser with TNT by hand, and TNT lit by fire as the player who lit the fire, where Spyglass could trace them. When a `p:` rollback leaves damage behind, its summary says how much and gives the `c:` command for the rest.

Creepers, and TNT Spyglass couldn't trace to a player, are logged under their cause:

```
/sg rollback c:creeper t:1h r:50
/sg rollback c:tnt t:1h r:50
```

Sand, gravel and concrete powder the blast knocked loose count as the explosion too: where each block started falling, where it landed, and the torches or flowers that fell off it. The rollback puts the columns back and removes the copies that landed in the crater. Blocks that fall for any other reason, with no player break or explosion behind them, are logged under `gravity`, so a rollback of the area covers them as well.

## Fire

See who started it:

```
/sg search a:ignite t:2h r:50
```

Blocks burned by a fire a player lit count as that player, so roll back their name:

```
/sg rollback p:arsonist t:2h r:50
```

Fires nobody lit, like lightning, are logged as `fire`:

```
/sg rollback c:fire t:2h r:50
```

Fire that spread is logged like the blocks it burned, under the arsonist or as `fire`, so these rollbacks also remove it. You don't have to wait for the fire to go out: a rollback puts out any fire still burning in the area it restores (and one block around it) before it writes, and keeps fire from spreading there while it runs. Fire on netherrack, magma or other blocks that burn forever, and soul fire, are left alone. Putting the fire out is not undone by `/sg undo`.

## Floods, mobs and pistons

Blocks washed away by water or lava are logged as `flow`. If a player poured the source with a bucket, the flow counts as that player, so rolling back their name puts the torches and crops back too:

```
/sg rollback p:griefer t:1h r:30
```

Flows Spyglass can't trace to a player are logged as `water` or `lava`:

```
/sg rollback c:water t:1h r:30
```

Water, lava and powder snow a dispenser pours are logged as `bucket-empty`, and fluid it scoops up with an empty bucket as `bucket-fill`, under the player who last put buckets into that dispenser by hand, or as `dispenser` when Spyglass can't tell (a hopper filled it, or the server restarted since). What the flow washes away counts as the same player. Rolling back removes the poured source and, in the same step, the water or lava that had flowed out of it inside the rollback area, before the torches and crops it washed away are put back, so they aren't washed away again. Other sources, waterlogged blocks and fluid outside the area are left alone; flow outside the area drains by itself.

```
/sg rollback c:dispenser t:1h r:30
```

Blocks changed by mobs are logged under the mob, and blocks moved by pistons under `piston`:

```
/sg rollback c:enderman t:1d r:50
/sg rollback c:piston t:1h r:20
```

A player stripping logs, tilling or making paths is logged as that player, like a normal `place`.

## Who killed a pet

```
/sg search a:death e:wolf,cat,horse t:1d r:50
```

If a player killed it, bring it back:

```
/sg rollback a:death e:wolf t:1d r:50 --entities
```

It comes back as it was just before the killing blow: name, owner, colour or variant, age, saddle, armour and anything it carried. Deaths logged by older Spyglass versions have no such snapshot, so those come back as a plain animal of the same kind. Hostile mobs never come back. `/sg undo` removes the restored animal again.

## Who took down a painting or item frame

```
/sg search a:hanging-break t:1d r:20
```

Narrow it with `e:painting`, `e:item_frame` or `e:glow_item_frame`. Frames and paintings that fell because someone broke the wall behind them are credited to that player. To hang them back, with the same art, facing and framed item:

```
/sg rollback a:hanging-break t:1d r:20 --entities
```

Without `--entities` the rollback leaves paintings and frames alone.

## Armor stands, minecarts and boats

An armor stand broken by an explosion, fire, a mob or anything else but a player's hand is logged as `armor-stand-break`; one a player knocked down is a `death`, as before. A minecart, boat or raft that was destroyed is logged as `vehicle-break`, cargo included. Both count as whoever caused it, the same way as the blocks around them (the player who lit the TNT, or `c:tnt`, `c:creeper`), so the rollback that repairs the crater brings them back when you add `--entities`:

```
/sg rollback c:tnt t:1h r:30 --entities --containers
```

Armor stands come back with their pose, gear and name. A chest or hopper minecart or chest boat holds items, so like a chest it also needs `--containers`; without it, it stays gone. Each comes back once, and `/sg undo` removes it again.

## Read a player's chat

```
/sg search p:Steve a:say t:1d -g
```

Add their commands with `a:say,command`. To find a word in everyone's chat:

```
/sg search a:say m:word t:1d -g
```

## Check for alt accounts

Seeing IP addresses needs the `spyglass.search.ip` permission. First find the player's IP from their logins:

```
/sg search p:Steve a:join t:4w -g
```

Then list every account that joined from that IP:

```
/sg search ip:1.2.3.4 a:join t:4w -g
```

## Retrace what a player did

Everything they did in the last two hours, anywhere:

```
/sg search p:Steve t:2h -g
```

For an earlier window, add an end point. This is "between 3 and 2 hours ago":

```
/sg search p:Steve t:3h before:2h -g
```

## Undo a WorldEdit mistake

WorldEdit's own `//undo` is the quickest fix. Once its history is gone, for example after a restart, select the area and roll back the builder's edits inside it:

```
/sg rollback p:Builder t:1h -we
```

Blocks a WorldEdit edit knocked out without writing them itself, like a torch on a wall it replaced or the other half of a bed or door, are logged as part of the edit, so the rollback puts them back too. This needs vanilla WorldEdit; FastAsyncWorldEdit logs only the cells it writes.

## Undo a rollback that went wrong

```
/sg undo
```

This reverses your most recent rollback, however big it was. Run it again to go back further. It only works on your own rollbacks from the last 24 hours. For anything older, see [Rollback, restore and undo](rollback.md).
