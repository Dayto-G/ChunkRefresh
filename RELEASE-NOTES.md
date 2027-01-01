**Fixed in 1.10.1:** the Paper versions are now listed in order, from old to new. The recommended one is still marked.

**New since 1.10.0:**

**You now choose which Paper version you get.** After you pick a level, on the map or in the chat, ChunkRefresh asks:

- **Keep my version:** only the map is refreshed.
- **The newest stable version:** recommended. It is found automatically, so you no longer have to change a setting when a new version comes out.
- **Another newer version:** unfinished ones (alpha and beta) are marked, and you get a warning first.

In one go, such as from the console: `/chunkrefresh confirm balanced keep-version` or `/chunkrefresh confirm balanced 26.4.1`.

**A reminder about locked backups.** After an update, operators see how many locked backups there still are and how much room they take. They also see which old backup was deleted, even if they join later.

**Good to know:** the setting `target-version` is no longer used. If Docker or a server panel chooses your Paper version, keep `update-paper: false`. Then nothing is asked.

To install this version, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
