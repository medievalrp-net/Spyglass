Supports Minecraft 26.4 and 26.4.1 (Paper's builds for both are still alpha), and rollbacks now undo much more of a grief.

**Rollbacks**
- Sand and gravel that fall after an explosion go back where they were.
- Lava and water poured by a dispenser are logged and rolled back, and their flow is drained.
- Rolling back during a fire puts the fire out first. Doors and beds that lose one half to fire come back whole.
- With `--entities`: paintings, item frames, armor stands, minecarts and boats come back, however they were destroyed. Chest minecarts and chest boats also need `--containers`.
- Pets come back with their own data instead of as a generic mob.
- Heads, spawners, lecterns, campfires, signs and other special blocks keep their contents. Blocks logged before 1.1.5 don't have this data.
- Blocks knocked off by a WorldEdit change (torches, bed and door halves) are logged. FastAsyncWorldEdit edits aren't covered yet.
- When a rollback by player leaves explosion or fire damage behind, the summary says so and gives the command to undo it.

**Logging**
- New events: `piston`, `flow`, `sign-edit`, `hanging-place`, `hanging-break`, `armor-stand-break` and `vehicle-break`. Piston clocks don't flood the log, and piston logging is capped per chunk.
- Block changes by mobs and tools are logged, such as endermen, trampled farmland and stripped logs.

**Searching**
- Console and RCON can search and roll back an area with `r:N@x,y,z` or `box:x1,y1,z1,x2,y2,z2`, plus `w:`.
- `e:` now matches the entity type.
- A radius above `max-radius` is refused with an error instead of being shrunk.
