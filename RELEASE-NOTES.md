Keeps chests that players placed.

- A chest on its own outside the radius now keeps its chunk, like torches and rails already did. This also covers trapped, copper and ender chests.
- Loot chests in villages, dungeons, mineshafts and other structures do not count, whether they were opened or not. Those chunks still regenerate, so **anything players stored in such a chest is lost**. Put those places on the keep list.
- A chest standing on mossy cobblestone, or on cobblestone underground, looks like a dungeon chest and can still be missed.

To update, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
