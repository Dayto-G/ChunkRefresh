**Fixed in 1.10.3,** after four big bug checks of everything:

**What stays and what goes**

- **Very old bases are no longer removed.** Land where players were before Minecraft 1.18, and where nobody came since, looked empty to the plugin. It now stays.
- **Roads and stairways are no longer cut off at the edge of the radius** because the rest of them is inside it.
- **Houses with a cobblestone floor** are no longer mistaken for a dungeon, also if there is a real one deep below.
- **Shulker boxes without a color** are now kept, like the ones with a color.
- **The brushes on the map now paint everything you see,** also when you are zoomed out far. Before, KEEP could color a whole dot while it kept only a part of it.
- **Small things next to a base** where you played for hours are kept too, just as next to other builds.
- **Kept now too:** happy ghasts with a harness, trader llamas that you tied to a fence, foxes that trust a player, saddled skeleton horses and camel husks, chest boats and saddled or leashed mobs that were saved by an older Minecraft version.
- **Unexplored structures in very old land** are renewed like the rest, and the map no longer gives them away.
- With your own numbers in `config.yml`, land that cannot be read always stays, just as the preview says.

**Backups and undo**

- **The backup is never empty any more.** That happened if the folder of an older backup stood directly in the server folder. The update now also checks the backup before it removes anything.
- **An update that stopped halfway keeps exactly what the preview showed** when it goes on. Before, it could remove a road next to a build that was already gone.
- **Undo checks that the backup has land in it** before it changes anything.
- **With `update-paper: false`, an undo no longer changes Paper either.** You put the old version back yourself, as the README says.
- **Undo leaves files behind a new link to a folder alone,** and a server that starts through a link, such as `paper.jar`, still starts afterwards.
- **Undo brings back the old plugins at once.** Before, newer plugins could run one time on the old data.
- **Undo no longer gets stuck** if a file became a folder since the backup, or the other way round, or if Docker mounts a single file.
- **Better check of the disk space,** also with the backups on another disk or in another Docker volume, and after a power cut.
- **Power cuts:** a backup is now really on the disk before anything is removed.
- **If an update or undo stopped halfway and someone played on since,** it no longer goes on by itself. You are told where the backup is.
- After you change `backup-folder`, the backup from just before an undo is in the list, and **keep it** locks the right one.

**Messages**

- After you have chosen, the map tells you that painting no longer changes anything. To change it, use `/chunkrefresh cancel` first.
- The README has better steps for putting a backup back by hand.
- Clearer messages when something stops halfway, when you start the server yourself, and when `keep.yml` has a mistake in it.

**Fixed in 1.10.2:**

- **Undo no longer deletes the Paper file that starts your server.** That happened if its name had changed since the backup, such as from `paper-26.3-278.jar` to `paper-26.3-279.jar`. The server then ran on, but did not start the next time.
- **Undo checks better whether the disk has enough room,** so it does not stop halfway.
- **`/chunkrefresh cancel` always works during the countdown,** also while a preview is running.
- **Backups are found again after you move the server folder.** They start locked.
- **Clear message before the restart** if the server is not allowed to read one of its own files. Before, it restarted and then did nothing.
- **New backups stay small after you change `backup-folder`.** Older backups are no longer copied into them, and an undo leaves them alone.
- Undo leaves console pipes in the server folder alone, a backup folder behind a link works, and choosing a version works on a Paper release candidate.

**Since 1.10.1:** the Paper versions are now listed in order, from old to new. The recommended one is still marked.

**New since 1.10.0:**

**You now choose which Paper version you get.** After you pick a level, on the map or in the chat, ChunkRefresh asks:

- **Keep my version:** only the map is refreshed.
- **The newest stable version:** recommended. It is found automatically, so you no longer have to change a setting when a new version comes out.
- **Another newer version:** unfinished ones (alpha and beta) are marked, and you get a warning first.

In one go, such as from the console: `/chunkrefresh confirm balanced keep-version` or `/chunkrefresh confirm balanced 26.4.1`.

**A reminder about locked backups.** After an update, operators see how many locked backups there still are and how much room they take. They also see which old backup was deleted, even if they join later.

**Good to know:** the setting `target-version` is no longer used. If Docker or a server panel chooses your Paper version, keep `update-paper: false`. Then nothing is asked.

To install this version, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
