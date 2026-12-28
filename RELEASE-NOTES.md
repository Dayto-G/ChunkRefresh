Better protection for what you built, and a map to check it.

**New: kept outside the radius**
- Roads and small builds: visited chunks with torches, rails, paths, planks, cobblestone and similar blocks. Blocks inside generated villages, mineshafts and other structures do not count.
- Lit nether portals and opened end portals.
- Pets, named, leashed or saddled mobs, item frames, paintings, armor stands, chest boats and storage minecarts.
- Your own keep list: `/chunkrefresh keep <radius> [x z]`, `/chunkrefresh keep list` and `/chunkrefresh unkeep <number>`.

**New: a map**
- Every preview saves `plugins/ChunkRefresh/preview-map.png`, which shows what stays, why, and what goes.

These protections are on by default, so this version keeps more chunks than 1.0. You can turn them off in `config.yml`; the README lists the settings. A config file from an older version keeps working, but does not show the new settings until you add them.

Builds made only of natural blocks, tunnels, and things added inside villages can still be missed. Check the map and use the keep list for those.

To update, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
