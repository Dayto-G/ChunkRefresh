Updating and undoing are now one step. You say yes once, and the server does the rest.

- **The server restarts by itself.** Players get a 30 second warning. Then the server makes the backup, does the update or the undo, and comes back on the right version. No second start needed.
- **It tells you whether it worked.** When you are back, the chat says for example "The undo worked! You are back on Minecraft 26.3." If something went wrong, it says why.
- **The undo is easier to read**, with buttons: which version and date you go back to, what you lose, and what is saved first.
- **New: `/chunkrefresh undo list`** shows all backups, so you can also go back further than the last update.
- **New: `/chunkrefresh status`** shows what is planned and how the last update or undo went.
- **Changed your mind?** `/chunkrefresh cancel` also works during the countdown. Your preview stays, so you can choose again.

**Good to know:** `/chunkrefresh confirm balanced` now restarts the server after the countdown. Add `later` to wait until you restart it yourself. To never restart by itself, set `restart-by-itself: false` in `config.yml`.

To install this version, stop the server, replace the JAR in `plugins/` and start it again. Needs Paper 26.3 or newer, Java 25, and Linux.
