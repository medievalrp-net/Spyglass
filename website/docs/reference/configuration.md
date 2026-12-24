# Configuration

Spyglass is configured in `plugins/Spyglass/config.conf`, created on first start. The file has comments explaining each setting. Some settings apply with [`/sg reload`](../guide/maintenance.md#reloading-the-config); the rest need a restart.

Times are written like `"30s"`, `"4h"`, `"7d"` or `"26w"`. `"0"` or `"never"` means forever.

## Database

Which storage to use, and how to connect. ClickHouse is recommended; see [Choosing a database](../guide/databases.md).

```hocon
database {
  backend = "sqlite"   # "clickhouse" (recommended), "sqlite", "mariadb", "mysql" or "mongo"
  clickhouse { ... }
  sqlite { ... }
  mariadb { ... }
  mongo { ... }
}
```

## Storage

| Setting | Default | Meaning |
| --- | --- | --- |
| `retention` | `"26w"` | How long records are kept. Reloads live |
| `queue-capacity` | `100000` | Queue size that triggers a "falling behind" warning |
| `queue-max` | `500000` | Hard queue limit. Beyond it, huge WorldEdit edits overflow to disk |
| `spill-to-disk` | `true` | Overflow to compressed files in `plugins/Spyglass/spill/` instead of memory |
| `spill-drain-rate` | `20000` | Overflow records written back per second (`0` = no limit) |
| `flush-timeout` | `"5s"` | On shutdown, how long to keep trying to save queued events |

## Events

One line per [event type](events.md). You can turn any of them off, change the verb shown in results, or give it its own retention:

```hocon
events {
  break = { enabled = true, past-tense = "broke" }
  say   = { enabled = true, past-tense = "said", retention = "30d" }
  transfer-deposit = { enabled = false, past-tense = "piped in" }
}
```

A disabled event isn't recorded at all, so it can't be searched or rolled back. All of this reloads live.

### Hiding passwords in commands

The `command` event has a `redact` list. Arguments of these commands are stored as `***`, so `/login hunter2` is saved as `/login ***`:

```hocon
command = { enabled = true, past-tense = "ran",
  redact = ["login", "register", "l", "reg", "changepassword", "changepw",
            "unregister", "premium", "2fa", "totp", "auth"] }
```

### Logging blocked chat and commands

!!! info "Added in 1.1.3"

    Older versions don't have this setting.

Chat and commands that another plugin cancels (a mute, a command blocker, or a proxy plugin that forwards chat itself) aren't recorded by default. Set `log-cancelled = true` on `say` or `command` to record them anyway:

```hocon
say = { enabled = true, past-tense = "said", log-cancelled = true }
```

Results don't show that a line was blocked. Only `say` and `command` read this setting.

### Pistons

!!! info "Added in 1.1.5"

    Older versions don't log pistons.

The `piston` event has two extra settings:

```hocon
piston = { enabled = true, past-tense = "moved", chunk-cap = 100, quiet = "5s" }
```

| Setting | Default | Meaning |
| --- | --- | --- |
| `quiet` | `"5s"` | How long a block must go untouched by pistons before Spyglass compares it with how it was before the first move and logs it. Blocks a piston clock keeps moving are never quiet, so a clock logs nothing while it runs. Minimum `1s` |
| `chunk-cap` | `100` | Most piston records per chunk per minute. Past it, piston logging pauses in that chunk for the rest of the minute and one `piston-flood` record marks the spot. `0` = no cap |

Moves waiting for their quiet time are kept in memory. They are saved when the server stops normally, but a crash loses the last few seconds of piston moves. A rollback run in the first seconds after a piston grief may not see those moves yet.

## Search defaults

| Setting | Default | Meaning |
| --- | --- | --- |
| `defaults.enabled` | `true` | Limit searches without `r:` or `-g` to a radius around you. `false` makes `r:` or `-g` required |
| `defaults.radius` | `250` | That radius in blocks. `0` searches everywhere by default |
| `defaults.time` | `"4h"` | How far back a search without `t:` looks |

## Limits

| Setting | Default | Meaning |
| --- | --- | --- |
| `max-radius` | `500` | Largest allowed `r:`. A larger `r:` is refused with an error rather than shrunk. Also caps `box:` and WorldEdit selections (twice this per side) and `cr:` (this / 16 + 1) |
| `search-result` | `5000` | Most lines a search shows (rollbacks aren't limited) |
| `chat-dump` | `50` | Most chat lines printed at once |
| `rollback-batch-size` | `4000` | Block changes per tick during a rollback. Lower it if chest-heavy rollbacks lag |
| `rollback-tick-budget-ms` | `15` | Milliseconds per tick a rollback may use. Higher is faster but costs TPS |
| `rollback-flush-timeout` | `30s` | How long a rollback waits for very recent events to be saved first |

## Inspection wand

| Setting | Default | Meaning |
| --- | --- | --- |
| `tool.material` | `"REDSTONE_LAMP"` | The wand item. Reloads live |
| `tool.lookback` | `"26w"` | How far back a wand click looks. Reloads live |

## Other settings

| Setting | Default | Meaning |
| --- | --- | --- |
| `commands.s-alias` | `true` | Register `/s` as a shortcut |
| `worldedit.enabled` | `true` | Log WorldEdit and FAWE edits. This is the only switch for them; turning off `place`/`break` doesn't affect WorldEdit |
| `worldedit.plotsquared` | `true` | Log the blocks PlotSquared changes itself: plot clears, deletes, swaps and road resets. One large plot can be millions of blocks, so set `false` to keep plot clears fast. Other WorldEdit edits are still logged. Skipped changes can't be searched or rolled back |
| `server.name` | `"default"` | This server's name, for `srv:` when servers share a database |
| `metrics.enabled` | `true` | Anonymous [bStats](https://bstats.org) usage stats |
| `analytics.enabled` | `false` | Track recording stats for `/sg stats` and log them every `analytics.interval` |
| `updates.enabled` | `true` | Check GitHub for new releases |

## Inventory snapshots

| Setting | Default | Meaning |
| --- | --- | --- |
| `snapshot.players.enabled` | `false` | Save player inventories for `/sg snapshot p:` |
| `snapshot.players.interval` | `"1m"` | How often online players' inventories are saved (only if they changed) |
| `snapshot.players.retention` | `"30d"` | How long saved inventories are kept |

Container snapshots need no settings.
