# CilExec Runtime architecture

The supported 0.0.5 distribution is a Java 25 or newer executable JAR. On macOS and Linux it
starts its bundled PostgreSQL 17.6 database and stores all instance data in
`cilexec-data/` beside the JAR. An externally managed PostgreSQL database is optional.
The separate market server uses Java 21.

## State and recovery

PostgreSQL is the authoritative store for programs, complete FCL continuations,
process identities, scheduler queues and leases, IPC, timers, VFS nodes, package
installations and bindings, private package data, external effects, terminal input,
and audit events. There is no host-directory process snapshot.

Each execution slice commits in one transaction. An interrupted slice rolls back and
may replay. Disposable JVM workers, caches, and notifications can be rebuilt from
committed rows. A database advisory lock permits one active Runtime per database;
`state_version` and `execution_epoch` fence stale workers. Scheduler and effect
workers have bounded concurrency. Runnable work remains in a durable FIFO queue.

## Execution pipeline

```text
FCL source → compiler → continuation program
           → ProcessStatementExecutor → expression evaluator
           → JDBC transaction → committed continuation
```

The compiler and interpreter live in `com.follarce.fcl`. The application layer
registers database-aware built-ins and runs process slices. Every process slice may
batch up to 4096 interpreter steps or 20 ms and stops sooner on suspension, directive,
completion, or failure. A `volatile func` call runs to completion inside one step, so a long
pure calculation can exceed the nominal 20 ms slice duration; only its result crosses the
caller checkpoint. Volatile calls are capped at 10 million steps, 30 seconds, and 64 nested
volatile calls. `persistent func` ends a slice after each interpreter step while its call
stack is active. External effects use a journal and separate workers. IPC, timers, terminal input, and package bindings
are durable.

`volatile func` and `persistent func` store their declaration flags in the existing FCLB 5
function-name field.
The binary layout, release version, schema version, and continuation format stay at 0.0.5 / 5.
Previously stored 0.0.5 programs without the flag still decode as ordinary functions.

FCL 0.0.5 uses system entity handles for files, processes, IPC, pools, packages, and
administrative entities. A handle serializes a type, stable identity, and any required
lease information. Methods recheck existence, caller identity, capabilities, and
database permissions. User class instances retain value-copy semantics. See the
[function reference](fcl-function-reference.md) and
[object guide](fcl-object-oriented-guide.md).

## Storage and permissions

VFS content uses SHA-256 addressed objects in PostgreSQL. Packages are immutable
SQLite `.db` artifacts with exact-hash dependencies and per-user installation
ledgers. Host files enter through the explicit `host move` application command.

Capabilities are checked in the application. Users map to stable PostgreSQL
`NOLOGIN`, `NOINHERIT` roles; forced row-level security protects user tables.
`SYSTEM_ADMIN` has an explicit policy over application data but no PostgreSQL
cluster-superuser or `BYPASSRLS` privilege.

The administrator `/.cilexec/system/db` projection exposes live rows in the CilExec
schemas, including sensitive values and runtime state. `SYSTEM_ADMIN` can create,
update, and delete rows subject to PostgreSQL constraints. Each successful operation
and its value-free audit event commit in one transaction. An administrator may also
change audit history. A real VFS `/.cilexec` node causes a conflict error. See
[FCL function reference](fcl-function-reference.md#administrator-system-data-files-005).

## Version boundary

0.0.5 uses FCL program and continuation format 5, package database format 3,
and schema V005. An idempotent pre-release V005 patch applies to existing V005
data at local startup; an external PostgreSQL instance requires the `migrate`
command or migrate-on-start. The runtime still rejects V004 and older data.
The recorded V001–V005 migrations remain unchanged.

## Source map

| Package | Responsibility |
| --- | --- |
| `com.follarce.app` | Startup, shutdown, application commands, runtime assembly |
| `com.follarce.fcl` | Compiler, evaluator, continuation codecs, built-ins |
| `com.follarce.application` | Transactional statement execution and runtime functions |
| `com.follarce.persistence.postgres` | Data sources, migrations, repositories, transactions |
| `com.follarce.scheduler` | Durable FIFO scheduler and lease workers |
| `com.follarce.effect` | Journaled external effects and workers |
| `com.follarce.ipc`, `com.follarce.timer` | Messaging and timers |
| `com.follarce.vfs` | Virtual file system |
| `com.follarce.package_manager` | Immutable packages and private data |
| `com.follarce.auth`, `com.follarce.audit` | Authentication and audit |
| `com.follarce.terminal`, `com.follarce.health` | Console and loopback health endpoints |

Build and run instructions are in the [root README](../README.md).
Operational backup and restore instructions are in the
[runbook](production-backup-restore.md).

### Disposable JVM code

FclVolatileCompiler runs only at the FclVolatileFunction boundary. A weak program-keyed
cache contains hidden JVM classes and immutable expression sites. Code generation uses
the JDK class-file API. There is no generated Java source or dependency on javac at runtime.
Unsupported bodies fall back before invocation. Generated loops charge the original semantic
step budget and check interruption and elapsed time. No native stack, method handle or
generated class is serialized. FCLB, continuation encoding, scheduler slices and durable
transaction boundaries remain unchanged. A volatile call can be retried after rollback.

Compiled volatile calls share an internal pure registry. No replay bookkeeping is required
inside a non-suspending compiled frame. Literal util.fromJson results (1024–262144 UTF-16
code units) are cached per compiled call site and deep-copied on read. Namespace shadowing
bypasses that optimization. Simple reads may borrow a container until a side-effect-free
index selects a copied element. Ordinary and persistent functions retain interpreter
checkpoint handling. Unlinked names bypass cycle detection in FclScope.
