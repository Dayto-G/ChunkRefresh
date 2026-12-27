First release of ChunkRefresh: update a Paper server and regenerate the chunks far from spawn, so new terrain such as the 26.4 Ice Caves can appear there.

- `/chunkrefresh preview [radius] [x z | here]` shows what would be kept and removed. It changes nothing.
- `/chunkrefresh confirm` does the update at the next restart, after backing up the whole server folder.
- `/chunkrefresh cancel` calls it off.
- Keeps 1000 blocks around spawn by default, and far chunks where players spent at least 5 minutes.
- Works with Spawnerino and looks up spawns saved by other plugins.

Needs Paper 26.3 or newer, Java 25, and Linux. Tested from Paper 26.3 to 26.4.1.

**Removed chunks only come back from the backup, so read the preview first.** Paper 26.4.1 was still a beta when this was released. ChunkRefresh installs only stable Paper builds unless you allow others in `config.yml`.
