package com.follarce.terminal;

import com.follarce.application.SystemProjection;
import com.follarce.application.TerminalReplService;
import com.follarce.domain.auth.UserAccount;
import com.follarce.domain.terminal.TerminalSession;
import com.follarce.domain.port.Isolation;
import com.follarce.domain.port.TransactionContext;
import com.follarce.domain.process.CilProcess;
import com.follarce.domain.vfs.VfsNode;
import com.follarce.fcl.FclPath;
import com.follarce.persistence.postgres.transaction.JdbcTransactionExecutor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Database-backed terminal control plane plus a durable, full-function FCL REPL. */
public final class DatabaseTerminalControl implements TerminalControl {
    private static final Duration DURABLE_FALLBACK_INTERVAL = Duration.ofSeconds(1);

    private final JdbcTransactionExecutor transactions;
    private final UserAccount user;
    private final TerminalService terminals;
    private final TerminalReplService repl;
    private final Runnable shutdown;
    private final Predicate<char[]> passwordVerifier;
    private final ProcessStateNotifier processStateNotifier;
    private UUID sessionId;

    public DatabaseTerminalControl(JdbcTransactionExecutor transactions, UserAccount user,
                                   Runnable shutdown, Predicate<char[]> passwordVerifier) {
        this(transactions, user, shutdown, passwordVerifier, () -> { }, () -> { });
    }

    public DatabaseTerminalControl(JdbcTransactionExecutor transactions, UserAccount user,
                                    Runnable shutdown, Predicate<char[]> passwordVerifier,
                                    Runnable schedulerWake, Runnable interruptWake) {
        this(transactions, user, shutdown, passwordVerifier, schedulerWake, interruptWake,
                new ProcessStateNotifier(), Optional.empty(), Optional.empty());
    }

    public DatabaseTerminalControl(JdbcTransactionExecutor transactions, UserAccount user,
                                    Runnable shutdown, Predicate<char[]> passwordVerifier,
                                    Runnable schedulerWake, Runnable interruptWake,
                                    ProcessStateNotifier processStateNotifier) {
        this(transactions, user, shutdown, passwordVerifier, schedulerWake, interruptWake,
                processStateNotifier, Optional.empty(), Optional.empty());
    }

    /** Creates a control surface backed by the durable context for one host terminal. */
    public static DatabaseTerminalControl headless(
            JdbcTransactionExecutor transactions, UserAccount user, String contextId,
            Runnable shutdown, Predicate<char[]> passwordVerifier,
            Runnable schedulerWake, Runnable interruptWake) {
        return new DatabaseTerminalControl(transactions, user, shutdown, passwordVerifier,
                schedulerWake, interruptWake, new ProcessStateNotifier(), Optional.empty(),
                Optional.of(contextId));
    }

    /** Creates a control surface for one durable interactive terminal context. */
    public static DatabaseTerminalControl interactive(
            JdbcTransactionExecutor transactions, UserAccount user, String contextId,
            Runnable shutdown, Predicate<char[]> passwordVerifier,
            Runnable schedulerWake, Runnable interruptWake) {
        return new DatabaseTerminalControl(transactions, user, shutdown, passwordVerifier,
                schedulerWake, interruptWake, new ProcessStateNotifier(), Optional.of(contextId),
                Optional.empty());
    }

    /** Production factory sharing the Runtime's post-commit process notifier. */
    public static DatabaseTerminalControl interactive(
            JdbcTransactionExecutor transactions, UserAccount user, String contextId,
            Runnable shutdown, Predicate<char[]> passwordVerifier,
            Runnable schedulerWake, Runnable interruptWake,
            ProcessStateNotifier processStateNotifier) {
        return new DatabaseTerminalControl(transactions, user, shutdown, passwordVerifier,
                schedulerWake, interruptWake, processStateNotifier, Optional.of(contextId),
                Optional.empty());
    }

    /** Headless counterpart using the Runtime's post-commit process notifier. */
    public static DatabaseTerminalControl headless(
            JdbcTransactionExecutor transactions, UserAccount user, String contextId,
            Runnable shutdown, Predicate<char[]> passwordVerifier,
            Runnable schedulerWake, Runnable interruptWake,
            ProcessStateNotifier processStateNotifier) {
        return new DatabaseTerminalControl(transactions, user, shutdown, passwordVerifier,
                schedulerWake, interruptWake, processStateNotifier, Optional.empty(),
                Optional.of(contextId));
    }

    private DatabaseTerminalControl(JdbcTransactionExecutor transactions, UserAccount user,
                                     Runnable shutdown, Predicate<char[]> passwordVerifier,
                                     Runnable schedulerWake, Runnable interruptWake,
                                     ProcessStateNotifier processStateNotifier,
                                     Optional<String> interactiveContext,
                                     Optional<String> headlessContext) {
        this.transactions = java.util.Objects.requireNonNull(transactions, "transactions");
        this.user = java.util.Objects.requireNonNull(user, "user");
        this.shutdown = java.util.Objects.requireNonNull(shutdown, "shutdown");
        this.passwordVerifier = java.util.Objects.requireNonNull(passwordVerifier,
                "passwordVerifier");
        this.processStateNotifier = java.util.Objects.requireNonNull(processStateNotifier,
                "processStateNotifier");
        this.terminals = new TerminalService(transactions, Clock.systemUTC(), schedulerWake,
                interruptWake);
        this.repl = new TerminalReplService(transactions, schedulerWake);
        TerminalSession session = interactiveContext
                .map(context -> terminals.openOrResumeInteractive(user.userId(), context))
                .or(() -> headlessContext.map(context -> terminals.openOrResume(user.userId(), context)))
                .orElseGet(() -> terminals.openOrResume(user.userId()));
        this.sessionId = session.sessionId();
    }

    @Override
    public long idleRemainingNanos(long thresholdNanos) {
        try {
            Optional<CilProcess> attached = transactions.inUserTransaction(user.userId(),
                    Isolation.READ_COMMITTED, transaction ->
                            transaction.terminal().findActiveAttachment(sessionId)
                                    .flatMap(attachment -> transaction.processes()
                                            .findByUid(attachment.processUid())));
            return idleRemainingNanos(attached.orElse(null), Instant.now(), thresholdNanos);
        } catch (RuntimeException failure) {
            // A transient query failure must never close a live session.
            return Long.MAX_VALUE;
        }
    }

    /**
     * A session closes for idleness only when its attached process has been suspended
     * (PAUSED) for the whole threshold: REPL idle, nothing running. Active processes,
     * full-screen programs waiting on input, and sessions with no attachment are never
     * closed for idleness.
     */
    static long idleRemainingNanos(CilProcess process, Instant now, long thresholdNanos) {
        if (process == null || process.status() != CilProcess.Status.PAUSED) {
            return Long.MAX_VALUE;
        }
        long elapsed = Duration.between(process.updatedAt(), now).toNanos();
        long remaining = thresholdNanos - elapsed;
        return remaining <= 0 ? 0 : remaining;
    }

    @Override
    public String execute(ShellCommand command) {
        java.util.Objects.requireNonNull(command, "command");
        return switch (command) {
            case ShellCommand.Help ignored -> help();
            case ShellCommand.ChangeDirectory cd -> changeDirectory(cd.path());
            case ShellCommand.WorkingDirectory ignored -> workingDirectory();
            case ShellCommand.ListDirectory ls -> listDirectory(ls.path());
            case ShellCommand.Clear ignored -> "\033[?25h\033[2J\033[H";
            case ShellCommand.Logout ignored -> "logout requested";
            // Exit closes only the calling transport. TerminalConsole handles it before
            // delegation; keeping this branch side-effect-free protects other adapters too.
            case ShellCommand.Exit ignored -> "";
            case ShellCommand.Shutdown ignored -> throw new IllegalArgumentException(
                    "shutdown requires interactive password verification");
        };
    }

    @Override
    public boolean canShutdown() {
        return isAdmin();
    }

    @Override
    public Optional<UUID> outputRouteId() {
        return Optional.of(sessionId);
    }

    @Override
    public String terminalRestoreSequence() {
        return repl.terminalRestoreSequence(user.userId(), sessionId);
    }

    @Override
    public void shutdown(char[] password) {
        java.util.Objects.requireNonNull(password, "password");
        if (!isAdmin()) {
            throw new IllegalArgumentException("Administrator permission is required");
        }
        if (!passwordVerifier.test(password)) {
            throw new IllegalArgumentException("Invalid administrator password");
        }
        shutdown.run();
    }

    @Override
    public String evaluate(String source) {
        TerminalReplService.Submission submission = repl.submit(user.userId(), sessionId, source);
        return await(submission.process().identity().pid());
    }

    @Override
    public String submitAttachedInput(String input) {
        TerminalReplService.Snapshot active = repl.active(user.userId(), sessionId)
                .orElseThrow(() -> new IllegalStateException("No process is attached"));
        // io.readKey(timeout) briefly becomes READY or waits for a repaint output effect when
        // its timer fires. TerminalService durably queues input during that transition and the
        // executor delivers it at the next input wait; rejecting it here loses real keystrokes.
        terminals.submit(user.userId(), sessionId, input);
        return await(active.pid());
    }

    @Override
    public boolean awaitingAttachedInput() {
        return repl.active(user.userId(), sessionId)
                .map(DatabaseTerminalControl::acceptsInput)
                .orElse(false);
    }

    private static boolean acceptsInput(TerminalReplService.Snapshot snapshot) {
        return snapshot.status() == CilProcess.Status.WAITING_INPUT
                || (snapshot.keyInput() && (snapshot.status() == CilProcess.Status.READY
                || snapshot.status() == CilProcess.Status.RUNNING));
    }

    // Consume the exact key wait observed by await(). Its timer can fire before
    // the next console iteration. TerminalService queues keys across that gap.
    private AttachedInputMode pendingKeyMode;
    private boolean firstInputAfterLogin = true;

    @Override
    public AttachedInputMode attachedInputMode() {
        // A restored foreground process can be between readKey calls. Entering the
        // blocking shell reader there would discard every subsequent window event.
        if (firstInputAfterLogin) {
            firstInputAfterLogin = false;
            if (pendingKeyMode == null) {
                var restored = repl.active(user.userId(), sessionId);
                if (restored.isPresent()) {
                    var task = restored.orElseThrow();
                    if (acceptsInput(task)) return inputMode(task);
                    if (!terminal(task.status()) && task.status() != CilProcess.Status.PAUSED) {
                        await(task.pid());
                    }
                }
            }
        }
        if (pendingKeyMode != null) {
            AttachedInputMode mode = pendingKeyMode;
            pendingKeyMode = null;
            return mode;
        }
        return repl.active(user.userId(), sessionId)
                .filter(DatabaseTerminalControl::acceptsInput)
                .map(DatabaseTerminalControl::inputMode)
                .orElse(AttachedInputMode.NONE);
    }

    private static AttachedInputMode inputMode(TerminalReplService.Snapshot snapshot) {
        return snapshot.coalesceTextInput() ? AttachedInputMode.KEY_BATCH
                : snapshot.keyInput() ? AttachedInputMode.KEY : AttachedInputMode.LINE;
    }

    @Override
    public boolean interruptForeground() {
        Optional<TerminalReplService.Snapshot> active = repl.active(user.userId(), sessionId)
                .filter(snapshot -> snapshot.status() != CilProcess.Status.PAUSED)
                .filter(snapshot -> !terminal(snapshot.status()));
        if (active.isEmpty()) return false;
        long pid = active.orElseThrow().pid();
        return terminals.interruptTerminal(user.userId(), pid);
    }

    @Override
    public List<String> commandHistory() {
        return terminals.commandHistory(user.userId());
    }

    @Override
    public String username() {
        return user.username();
    }

    @Override
    public void rememberCommand(String command) {
        terminals.rememberCommand(user.userId(), command);
    }

    @Override
    public String prompt() {
        String usernameColor = isAdmin() ? "[31m" : "[32m";
        String reset = "[0m";
        String blue = "[34m";
        String bold = "[1m";

        String coloredUser = usernameColor + user.username() + reset;
        String coloredHost = blue + "cilexec" + reset;

        Optional<TerminalReplService.Snapshot> active = repl.active(user.userId(), sessionId);
        if (active.isPresent() && active.orElseThrow().status() == CilProcess.Status.WAITING_INPUT) {
            return coloredUser + "@" + coloredHost
                    + "[pid:" + active.orElseThrow().pid() + "]? ";
        }
        String coloredPath = bold + workingDirectory() + reset;
        return coloredUser + "@" + coloredHost + ":" + coloredPath + "$ ";
    }

    /**
     * The capability is checked live on every call so a revoked or expired
     * SYSTEM_ADMIN grant takes effect immediately on existing terminal sessions.
     * The check is a cheap indexed read and terminal commands are user-paced.
     */
    private boolean isAdministrator(TransactionContext transaction) {
        return transaction.auth().capabilities(user.userId())
                .contains(com.follarce.domain.auth.Capability.SYSTEM_ADMIN);
    }

    private static boolean isProjectionShellPath(String path) {
        return path.equals("/.cilexec") || path.equals("/.cilexec/system")
                || SystemProjection.isProjectionPath(path);
    }

    private boolean isAdmin() {
        return transactions.inUserTransaction(user.userId(), Isolation.READ_COMMITTED,
                transaction -> transaction.auth().capabilities(user.userId())
                        .contains(com.follarce.domain.auth.Capability.SYSTEM_ADMIN));
    }

    private String changeDirectory(String path) {
        return transactions.inUserTransaction(user.userId(), Isolation.SERIALIZABLE, transaction -> {
            String current = transaction.terminal().workingDirectory(sessionId);
            String replacement = FclPath.resolve(current, path);
            ResolvedPath routed = route(transaction, replacement);
            boolean administrator = isAdministrator(transaction);
            if (administrator && routed.ownerId().equals(user.userId())
                    && isProjectionShellPath(routed.path())) {
                SystemProjection projection = new SystemProjection(transaction, user.userId(),
                        Instant.now());
                if (!projection.isShellDirectory(routed.path())) {
                    throw new IllegalArgumentException("Not a directory: " + replacement);
                }
                if (!transaction.terminal().changeWorkingDirectory(sessionId, current,
                        routed.path(), Instant.now())) {
                    throw new IllegalStateException("Working directory changed concurrently");
                }
                return "";
            }
            VfsNode directory = resolve(transaction, routed.ownerId(), routed.path());
            if (directory.type() != VfsNode.Type.DIRECTORY) {
                throw new IllegalArgumentException("Not a directory: " + replacement);
            }
            if (!transaction.terminal().changeWorkingDirectory(sessionId, current,
                    replacement, Instant.now())) {
                throw new IllegalStateException("Working directory changed concurrently");
            }
            return "";
        });
    }

    private String workingDirectory() {
        return repl.environmentVariable(user.userId(), sessionId, "PWD");
    }

    private String listDirectory(Optional<String> path) {
        return transactions.inUserTransaction(user.userId(), Isolation.READ_COMMITTED,
                transaction -> {
                    String current = transaction.terminal().workingDirectory(sessionId);
                    String requested = FclPath.resolve(current, path.orElse("."));
                    ResolvedPath routed = route(transaction, requested);
                    boolean administrator = isAdministrator(transaction);
                    if (routed.ownerId().equals(user.userId())
                            && routed.path().equals("/Users") && isLocalAdministrator()) {
                        return transaction.auth().findUsersByAdministrator(user.userId()).stream()
                                .map(UserAccount::username).sorted(String.CASE_INSENSITIVE_ORDER)
                                .map(name -> name + "/")
                                .collect(java.util.stream.Collectors.joining("\n"));
                    }
                    if (administrator && routed.ownerId().equals(user.userId())
                            && isProjectionShellPath(routed.path())) {
                        List<Map<String, Object>> entries = new SystemProjection(transaction,
                                user.userId(), Instant.now()).listShell(routed.path());
                        return entries.stream().map(entry -> String.valueOf(entry.get("name"))
                                        + ("DIRECTORY".equals(entry.get("type")) ? "/" : ""))
                                .collect(java.util.stream.Collectors.joining("\n"));
                    }
                    VfsNode directory = resolve(transaction, routed.ownerId(), routed.path());
                    if (directory.type() != VfsNode.Type.DIRECTORY) {
                        throw new IllegalArgumentException("Not a directory: " + requested);
                    }
                    List<VfsNode> children = transaction.vfs().findChildren(routed.ownerId(),
                            Optional.of(directory.nodeId()));
                    List<String> names = children.stream().map(node -> node.name()
                                    + (node.type() == VfsNode.Type.DIRECTORY ? "/" : ""))
                            .collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
                    if (administrator && routed.path().equals("/")) {
                        new SystemProjection(transaction, user.userId(), Instant.now())
                                .requireNoConflict();
                        names.add(0, ".cilexec/");
                    }
                    return String.join("\n", names);
                });
    }

    private VfsNode resolve(TransactionContext transaction, String absolutePath) {
        ResolvedPath routed = route(transaction, absolutePath);
        return resolve(transaction, routed.ownerId(), routed.path());
    }

    private VfsNode resolve(TransactionContext transaction, UUID ownerId, String absolutePath) {
        Optional<VfsNode> current = transaction.vfs().findChild(ownerId,
                Optional.empty(), "/");
        if (absolutePath.equals("/")) {
            return current.orElseThrow(() -> new IllegalStateException("VFS root is missing"));
        }
        for (String part : absolutePath.substring(1).split("/")) {
            VfsNode parent = current.orElseThrow(() ->
                    new IllegalArgumentException("Unknown VFS path: " + absolutePath));
            if (parent.type() != VfsNode.Type.DIRECTORY) {
                throw new IllegalArgumentException("Not a directory in path: " + absolutePath);
            }
            current = transaction.vfs().findChild(ownerId,
                    Optional.of(parent.nodeId()), part);
        }
        return current.orElseThrow(() ->
                new IllegalArgumentException("Unknown VFS path: " + absolutePath));
    }

    private ResolvedPath route(TransactionContext transaction, String absolutePath) {
        if (!isLocalAdministrator() || !absolutePath.startsWith("/Users/")) {
            return new ResolvedPath(user.userId(), absolutePath);
        }
        var users = transaction.auth().findUsersByAdministrator(user.userId());
        var routed = com.follarce.vfs.AdministratorUserPath.route(absolutePath,
                user.userId(), username -> users.stream()
                        .filter(candidate -> candidate.username().equalsIgnoreCase(username))
                        .findFirst().orElseThrow(() ->
                                new IllegalArgumentException("Unknown VFS path: " + absolutePath))
                        .userId());
        return new ResolvedPath(routed.ownerId(), routed.path());
    }

    private record ResolvedPath(UUID ownerId, String path) {}

    private boolean isLocalAdministrator() {
        return user.username().equals("local") && isAdmin();
    }

    private String await(long pid) {
        UUID processUid = findProcess(pid).identity().processUid();
        while (true) {
            long observed = processStateNotifier.version(user.userId(), processUid);
            TerminalReplService.Snapshot latest = repl.active(user.userId(), sessionId)
                    .filter(value -> value.pid() == pid)
                    .orElseGet(() -> snapshot(pid));
            if (terminal(latest.status()) || latest.status() == CilProcess.Status.PAUSED) {
                processStateNotifier.forget(user.userId(), processUid);
                return renderFinished(latest);
            }
            if (acceptsInput(latest)) {
                if (latest.keyInput()) {
                    pendingKeyMode = latest.coalesceTextInput()
                            ? AttachedInputMode.KEY_BATCH : AttachedInputMode.KEY;
                }
                return "";
            }
            processStateNotifier.awaitChange(user.userId(), processUid, observed,
                    DURABLE_FALLBACK_INTERVAL);
            if (Thread.currentThread().isInterrupted()) {
                return "PID " + pid + " continues in background (terminal interrupted)";
            }
        }
    }

    private TerminalReplService.Snapshot snapshot(long pid) {
        CilProcess process = findProcess(pid);
        return new TerminalReplService.Snapshot(pid, process.status(), null, Map.of(),
                process.status() == CilProcess.Status.FAILED, false, false, List.of());
    }

    private String renderFinished(TerminalReplService.Snapshot snapshot) {
        if (snapshot.failed()) {
            String detail = snapshot.errors().isEmpty() ? "FCL execution failed"
                    : String.join("\n", snapshot.errors());
            return "error in PID " + snapshot.pid() + ": " + detail;
        }
        return snapshot.result() == null ? "" : repl.render(snapshot.result());
    }

    private CilProcess findProcess(long pid) {
        return transactions.inUserTransaction(user.userId(), Isolation.READ_COMMITTED,
                transaction -> transaction.processes().findByPid(pid)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown PID " + pid)));
    }

    private static boolean terminal(CilProcess.Status status) {
        return status == CilProcess.Status.TERMINATED || status == CilProcess.Status.FAILED
                || status == CilProcess.Status.FAILED_RECOVERY;
    }

    private static String help() {
        return """
                FCL input (default):
                  expression or statement       execute with every FCL namespace available
                  func/if/while blocks           continue on the ...> multiline prompt
                  Shift+Enter                    insert a line break without submitting
                  trailing \\                     keep the line open and join it like C

                Terminal commands (prefix with :):
                  :help                          show this help
                  :cd <vfs-path>                 change the durable working directory
                  :pwd                           print the working directory
                  :ls [vfs-path]                 list a directory
                  :clear (:cls)                  clear the terminal screen
                  :logout                        return to login without losing REPL state
                  :exit (:quit)                  close only this terminal connection
                  :shutdown                      stop the shared Runtime (admin password required)

                Line editing:
                  Up/Down                        select earlier terminal commands
                  Left/Right                     move the cursor within the current line
                  Home/End                       jump to the start/end of the line
                  Ctrl-C                         cancel the current input

                FCL editor package (install it from the market first):
                  market.configure("https://market-origin")
                                                  set the market origin (once)
                  market.update()                download the index
                  market.install("<package-sha256>")
                                                  install the editor package by hash
                  import "<package-sha256>" as "editor"
                                                  import the exact package by hash
                  editor.open("notes.txt")       open or create a VFS text file
                  Ctrl-O/Ctrl-S save, Ctrl-X exit, Ctrl-W search, Ctrl-K cut line, Ctrl-U paste,
                  Ctrl-G help, mouse wheel scrolls

                Entities are FCL objects. Get one from a factory (file.open, file.create,
                  process.find, swapPool.open, ipc.channel, package.find, user.find, ...) and
                  call its methods; for example file.open("/note.txt").read(). Old 0.0.4
                  path/PID/hash functions are removed. system.list() shows exact callable names.

                Attached input:
                  When a process waits in io.input(), the prompt changes to pid:? and the
                  next line is delivered verbatim instead of being parsed as FCL. Terminal
                  commands still start with :; use ::text to send raw input beginning with :.
                """.strip();
    }
}
