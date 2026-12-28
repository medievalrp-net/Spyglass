Fixes slow startups on MongoDB. Other databases are not affected.

**MongoDB**
- Spyglass no longer reads the whole database every time the server starts. On large databases or slow disks this could take minutes.
- The first start after updating from 1.0.x still builds an index once, which can take a while on a large database. The console now says when this is happening.
