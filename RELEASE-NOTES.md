Bug fixes, mostly for painting on the map in the game. If you use the **RENEW** brush, please update.

- **Fixed: RENEW could remove a base without Shift.** Where players spent a long time, ChunkRefresh did not check for buildings, so the brush did not skip them. Now it does. If you already painted with RENEW, run a new preview and look at the map again before you choose.
- **Fixed: a line across the map.** Pressing a button and painting right after it drew a line from your last brush stroke to the new one. **UNDO** then took back both strokes.
- **Fixed: gaps in brush strokes** when you move the crosshair fast or are zoomed out far.
- **Fixed: maps of players could turn blank.** After an undo of the whole server, the map screen could take over maps that players made later.
- **Fixed: failed backups stayed on the disk.** What is left of an interrupted backup is now removed.
- **Fixed:** if an update stopped halfway, a message could say that nothing was changed although chunks were already removed.

The three levels keep exactly the same land as before.

To update, stop the server, replace the JAR in `plugins/` and start it again. Then run a new preview. Needs Paper 26.3 or newer, Java 25, and Linux.
