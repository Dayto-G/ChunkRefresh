A last check of the bug fixes in 1.5.1. It found one mistake in a new fix.

- **Fixed:** 1.5.1 removes what is left of an interrupted backup. If several servers use the same backup folder, it could also remove a backup that another server was still making. Now it only removes its own.
- **Fixed:** two servers that start a backup in the same second in the same folder no longer get the same name.

Coming from 1.5.0 or older? Then read [what 1.5.1 fixed](https://github.com/Dayto-G/ChunkRefresh/releases/tag/v1.5.1) too, above all in the **RENEW** brush.

To update, stop the server, replace the JAR in `plugins/` and start it again. Then run a new preview. Needs Paper 26.3 or newer, Java 25, and Linux.
