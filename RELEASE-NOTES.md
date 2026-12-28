Fixes confirming when the new Paper version is not stable yet, and makes the preview easier to read.

- **Fixed:** if the new Paper version was not stable yet, the preview made its maps, but `/chunkrefresh confirm` then said "Run /chunkrefresh preview first". Now both tell you the real reason, and the preview is remembered until the server restarts or the keep list changes.
- **New:** you can accept an unfinished Paper version in the command, without editing `config.yml`: `/chunkrefresh confirm balanced unstable`. It counts for that one update. Waiting for the stable version is safer.
- **The preview has a clear layout in the chat**, with colors per level. Point at a level to see why chunks stay. Click a choice to put its command in your chat; nothing happens until you send it.

To update, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
