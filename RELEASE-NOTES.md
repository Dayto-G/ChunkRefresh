Undo an update.

- **New: `/chunkrefresh undo`** puts the whole server back to how it was right before the last update, with the old Paper version. It shows a warning first, and only `/chunkrefresh undo confirm` plans it for the next restart. **Everything players did since the update is lost.**
- The present state is saved before the undo, so nothing is gone for good. If the server stops halfway, the next start goes on with the undo.
- It also works for updates you did with an older version of ChunkRefresh, as long as the backup is still there.
- **Fixed:** a backup contained the plan of the update. If you put it back by hand, the next start did the update again. With a backup from version 1.3 or older, delete `plugins/ChunkRefresh/pending.properties` before you start the server.

To update, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
