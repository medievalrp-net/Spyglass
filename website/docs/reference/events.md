# Events

Every record has an event type. Use these names with `a:`, like `/sg search a:break,place`. `/sg events` lists the ones your server records. Each can be turned off or kept for a different time in [`config.conf`](configuration.md#events).

## Blocks

| Event | Logged when |
| --- | --- |
| `break` | A block is broken: by a player, explosion, fire, an entity, or because the block it was attached to broke. Also mob changes such as an enderman taking a block, a sheep eating grass, a silverfish entering stone and trampled farmland or turtle eggs. When the block turns into another block rather than air, results read "SILVERFISH turned STONE into INFESTED_STONE" |
| `place` | A block is placed, by a player or a mob (an enderman setting a block down). Also blocks a player changes with an item: stripped logs, tilled farmland, paths, waxed or scraped copper |
| `decay` / `form` / `grow` | Leaves decay, blocks form (ice, concrete, cobblestone...), crops and trees grow |
| `ignite` | A fire starts. Later burned blocks link back to it |
| `bucket-empty` / `bucket-fill` | Water, lava and other fluids are poured or scooped with a bucket, by a player or a dispenser |
| `use` | A block is right-clicked (doors, buttons, levers...) |
| `useSign` | A sign is used |
| `brush` | Suspicious sand or gravel is brushed |
| `vault` | A vault is unlocked |
| `crafter` | A crafter block crafts an item |
| `sculk` | A player triggers a sculk sensor or shrieker |
| `straw-bed-consume` | A straw bed is consumed |
| `cushion-place` / `cushion-break` | A cushion is placed or removed |
| `hanging-place` / `hanging-break` | A painting, item frame or glow item frame is hung or taken down: by a player, an explosion, a projectile, or because the block behind it was removed. The item inside a frame is logged separately as `entity-deposit` / `entity-withdraw` |
| `armor-stand-break` | An armor stand is broken by anything but a player (explosion, fire, mobs...). A player knocking one down is a `death`. Keeps the whole stand, so `rollback --entities` puts it back with its pose and gear |
| `vehicle-break` | A minecart, boat or raft is destroyed. Keeps the whole vehicle with its cargo; a chest or hopper minecart or chest boat needs `--containers` as well as `--entities` to come back |
| `sulfur-ignite` / `sulfur-content` / `sulfur-growth` / `sulfur-bucket` | Sulfur blocks are ignited, change contents, grow or are bucketed |
| `age-lock` | A block's age lock changes |
| `sign-edit` | A player writes or changes a sign's text. Keeps the old and new text, so a rollback puts the old text back |
| `flow` | Flowing water or lava washes away a block (torches, redstone, crops, flowers, carpet...). Logged as the player who poured the source with a bucket when Spyglass can trace it, otherwise as `water` or `lava` |
| `piston` | A piston moves or destroys blocks. Logged a few seconds after the pistons stop, and only if the blocks really ended up somewhere else, so a running piston clock logs nothing. See [piston settings](configuration.md#pistons) |
| `piston-flood` | Piston logging was paused in a chunk for a minute because it changed more blocks than `chunk-cap` (a flying machine, for example) |

## Containers and items

| Event | Logged when |
| --- | --- |
| `deposit` / `withdraw` | Items go into or out of a container slot |
| `open` / `close` | A container is opened or closed |
| `shulker-open` / `shulker-close` | A shulker box is opened or closed |
| `shulker-deposit` / `shulker-withdraw` | Items go into or out of a shulker box |
| `entity-deposit` / `entity-withdraw` | An item is put in or taken from an item frame |
| `bookshelf-insert` / `bookshelf-remove` | A book goes into or out of a chiseled bookshelf |
| `pot-insert` / `pot-remove` | An item goes into or out of a decorated pot |
| `bundle-insert` / `bundle-extract` | An item goes into or out of a bundle |
| `transfer-deposit` / `transfer-withdraw` | A hopper, dropper or dispenser moves items. On servers with big hopper farms, consider turning these off or shortening their retention |
| `transfer-uncertain` | Automated movement Spyglass couldn't pin to exact slots |
| `drop` / `pickup` | An item is dropped or picked up. When something dies, each item it drops is a `drop` credited to the victim: loot, a dead player's inventory, and a mob's saddle, armour or carried items when they actually fall |
| `clone` | A creative player middle-click copies a block |

## Players

| Event | Logged when |
| --- | --- |
| `say` | Chat messages |
| `command` | Commands, from players or the console. Passwords can be [hidden](configuration.md#hiding-passwords-in-commands) |
| `join` / `quit` | Logging in and out (with IP address) |
| `teleport` | A player teleports |
| `named` | Something is renamed with a name tag |
| `mount` / `dismount` | A player starts or stops riding something |

## Combat

| Event | Logged when |
| --- | --- |
| `hit` / `shot` | Melee and projectile damage |
| `death` | An entity dies |
| `kill` / `mob-kill` | A player or mob kills something |

## Spyglass's own records

| Event | Logged when |
| --- | --- |
| `rollback-op` | A rollback, restore or undo finishes |
| `rolled-place` / `rolled-break` / `rolled-deposit` / `rolled-withdraw` | Shown in results for changes a rollback made. Built from `rollback-op`, not stored separately |
| `salvage-withdraw` | Someone takes an item from [salvage](../guide/salvage.md) |
| `snapshot-take` | Someone copies an item out of a [snapshot](../guide/snapshots.md) |

## What can be rolled back

Rollbacks change **blocks** by default, **containers** with `--containers`, and with `--entities` **mobs players killed** plus **cushions, paintings and item frames** (`cushion-*`, `hanging-*`). Chat, commands, logins, teleports, combat and other records are for searching only.
