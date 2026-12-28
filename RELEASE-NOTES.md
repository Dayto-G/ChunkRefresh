A faster scan that shows its progress.

- The scan reads chunks with less work, reads the disk in larger pieces, and uses several CPU cores. During `/chunkrefresh preview` it uses at most half of the cores, and never more than 4.
- Players see a progress bar while scanning. The console prints a percentage every 5 seconds.
- A "Scan finished" message says how long it took.
- Which chunks are kept and removed has not changed.

To update from 1.0.0, stop the server, replace the JAR in `plugins/` and start it again. Your `config.yml` keeps working.

Needs Paper 26.3 or newer, Java 25, and Linux.
