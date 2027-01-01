**Old backups no longer fill up your disk.** Once an update has worked, only the newest 2 backups stay. Before you update, the chat names the ones that will go, with a button to keep them.

- **`/chunkrefresh backups`** shows every backup with its date, Minecraft version and size.
- **`/chunkrefresh backups delete 2`** deletes number 2 on that list. It asks first.
- **`/chunkrefresh backups lock 2`** makes sure that it is never deleted. `unlock` allows it again.

**The backups you already have are safe.** They start locked, so they stay until you unlock them. Time alone never deletes a backup, and you can always undo your last update.

To keep more or fewer, add `keep-backups: 3` to `plugins/ChunkRefresh/config.yml`, or `keep-backups: 0` to never delete any by itself.

To install this version, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
