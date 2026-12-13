# Copying Host Files into the CilExec VFS

> **0.0.5 note.** The standalone JAR provides this application command for local and external PostgreSQL databases.

CilExec deliberately keeps host-to-VFS transfer outside FCL: it is an explicitly invoked host
tool, not a function a script can call. The result is a real CilExec VFS file node with its
database objects.

## Application command

With an external PostgreSQL instance (set `CILEXEC_DATABASE_URL` and the configured
credential files), run the JAR's application command from the host:

```bash
java -jar cilexec-app.jar host move /absolute/host/report.pdf /documents/report.pdf alice
```

The target username is required. The account must be active and have both
`VFS_MOUNT_HOST` and `VFS_WRITE`. Administrators, including `local`, satisfy
both checks through `SYSTEM_ADMIN`.

The target VFS parent directory must already exist, and the target file must not exist.
The source file must be a regular file; symlinks are rejected. The single-file limit matches
the VFS contract at 1 GiB.

## Persistence and Failure Behavior

1. The importer streams the one source file into PostgreSQL as immutable objects in 4 MiB
   chunks.
2. Before streaming any content, it pre-checks the target in the database: the target user and
   capabilities are verified and the target path is resolved, so a failing pre-check leaves no
   orphaned object chunks behind.
3. After all bytes are written, the final database transaction creates the VFS node and records
   the audit event.
4. The host source file remains; the VFS keeps an independent database copy.

Any read, permission, path, or database error fails the command and does not modify the host
source file. If the target file already exists, the command fails before any content is written.

The internal Java command is:

```text
cilexec host move <source-file> <absolute-vfs-path> <username>
```

The actual behavior is a copy. It requires no host database port exposure.

## Single-JAR mode

Log in as `local` once to initialize the account and its VFS root. Shut down
the standalone runtime with `:shutdown` and wait for it to exit. Use the same
JAR path for import and restart so both commands use the same `cilexec-data/`.

From the project directory, with an existing `freedoom.db`, run:

```sh
java --enable-native-access=ALL-UNNAMED -jar target/cilexec-app.jar host move freedoom.db /freedoom.db local
java --enable-native-access=ALL-UNNAMED -jar target/cilexec-app.jar
```

Log in as `local` and run `package.install("/freedoom.db")` in the FCL terminal.
The host import only copies the file. Playing Freedoom requires a CILPX client.
