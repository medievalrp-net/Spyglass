Fixes lost records after a MariaDB disconnect and out-of-memory crashes on huge plot clears, and adds an inspection wand for regular players.

**Player tool**
- `/sg ptool` gives players a wand that only shows block, sign, container, painting, item frame, armor stand and vehicle history. It never shows IP addresses, joins, chat, private messages or commands.
- Give players `spyglass.ptool` and nothing else. Only operators have it by default.

**MariaDB**
- Spyglass reconnects by itself after MariaDB closes the connection or restarts. Before, nothing was saved until the server restarted.
- Searches show an error while the database is down and work again once it's back.

**PlotSquared and huge edits**
- Clearing very large plots no longer runs the server out of memory. Overflow files are compressed and take far less disk space.
- The road strip inside merged plots is now logged when a plot is cleared.
- New setting `worldedit.plotsquared` (default `true`, needs a restart). Set it to `false` to skip logging plot clears, deletes, swaps and road resets. Skipped changes can't be searched or rolled back. Other WorldEdit edits are still logged.
