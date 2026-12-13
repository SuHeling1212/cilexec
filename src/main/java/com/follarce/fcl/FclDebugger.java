package com.follarce.fcl;

import com.google.gson.Gson;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.TreeMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Offline, pure FCL only. Never opens a runtime database. */
public final class FclDebugger {
    private record Snapshot(int version, String sourceHash, Set<Integer> breaks,
                            boolean atBreakpoint, String continuation, Map<Integer, DebugCondition> conditions) {}

    private record Previous(String json, boolean stopped) {}
    private final ArrayDeque<Previous> history = new ArrayDeque<>();
    private final Map<Integer, DebugCondition> conditions = new TreeMap<>();

    private final FclProgram program;
    private final List<String> lines;
    private final FclRuntime runtime = new FclRuntime(FclBuiltins.pureRegistry());
    private final FclContinuationCodec codec = new FclContinuationCodec();
    private final Set<Integer> breaks = new TreeSet<>();
    private FclContinuation state = new FclContinuation();
    private boolean atBreakpoint;

    FclDebugger(String source) {
        program = new FclCompiler().compile(source);
        lines = source.lines().toList();
    }

    private int line() {
        int pc = state.programCounter();
        return state.halted() || pc >= program.instructions().size()
                ? -1 : program.instructions().get(pc).line();
    }

    private String where() {
        int n = line();
        return "pc=" + state.programCounter() + " depth=" + state.callStack().size()
                + (n > 0 && n <= lines.size() ? " line=" + n + " " + lines.get(n - 1) : "")
                + (state.failed() ? " FAILED " + state.exceptionStack()
                : state.halted() ? " COMPLETED " + state.result() : "");
    }

    private String advance(boolean single) {
        if (!state.halted()) {
            history.addLast(new Previous(codec.toJson(state), atBreakpoint));
            if (history.size() > 16) history.removeFirst();
        }
        for (int i = 0; i < 100_000; i++) {
            if (state.halted()) return where();
            if (!single && !atBreakpoint && breaks.contains(line())
                    && (!conditions.containsKey(line()) || conditions.get(line()).matches(state))) {
                atBreakpoint = true;
                return "BREAK " + where();
            }
            atBreakpoint = false;
            FclStepResult result = runtime.executeOne(program, state);
            switch (result.status()) {
                case WAITING, DIRECTIVE -> {
                    return result.status() + " (requires runtime services) " + where();
                }
                case FAILED -> { return where() + " " + result.value(); }
                default -> {
                    if (single || state.halted()) return where();
                }
            }
        }
        return "LIMIT " + where();
    }

    private void save(Path path) throws IOException {
        Snapshot snapshot = new Snapshot(2, program.sourceHash(), breaks, atBreakpoint, codec.toJson(state), conditions);
        Path tmp = Files.createTempFile(path.toAbsolutePath().getParent(), ".debug-", ".tmp");
        try {
            Files.writeString(tmp, new Gson().toJson(snapshot));
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private void load(Path path) throws IOException {
        Snapshot saved = new Gson().fromJson(Files.readString(path), Snapshot.class);
        if (saved == null || (saved.version() != 1 && saved.version() != 2) || !program.sourceHash().equals(saved.sourceHash())) {
            throw new IllegalArgumentException("Snapshot version or source mismatch");
        }
        FclContinuation restored = codec.fromJson(saved.continuation());
        Set<Integer> points = new TreeSet<>(saved.breaks());
        if (restored.programCounter() < 0 || restored.programCounter() > program.instructions().size()) {
            throw new IllegalArgumentException("Invalid program counter");
        }
        history.clear();
        conditions.clear();
        if (saved.conditions() != null) conditions.putAll(saved.conditions());
        state = restored;
        breaks.clear();
        breaks.addAll(points);
        atBreakpoint = saved.atBreakpoint();
    }

    String command(String input, Path checkpoint) throws IOException {
        String[] parts = input.strip().split("\\s+", 2);
        return switch (parts[0]) {
            case "back" -> {
                if (history.isEmpty()) yield "No earlier stop";
                Previous previous = history.removeLast();
                state = codec.fromJson(previous.json());
                atBreakpoint = previous.stopped();
                yield where();
            }
            case "step" -> advance(true);
            case "continue" -> advance(false);
            case "where" -> where();
            case "vars" -> "locals=" + state.scope().values() + " globals=" + state.globalScope().values();
            case "stack" -> state.callStack().stream()
                    .map(f -> f.functionName() + " returnPc=" + f.returnPointer()).toList().toString();
            case "break", "clear" -> {
                if (parts.length == 2) {
                    String[] spec = parts[1].split("\\s+", 5);
                    int n = Integer.parseInt(spec[0]);
                    if (n < 1 || program.instructions().stream().noneMatch(x -> x.line() == n)) {
                        throw new IllegalArgumentException("No instruction at line " + n);
                    }
                    if (spec.length == 5 && spec[1].equals("if") && parts[0].equals("break")) {
                        String token = spec[4];
                        Object value = switch (token) {
                            case "true", "false" -> Boolean.valueOf(token);
                            default -> token.startsWith("\"") ? new Gson().fromJson(token, String.class)
                                    : FclNumbers.decimal(token);
                        };
                        conditions.put(n, DebugCondition.of(spec[2], spec[3], value));
                    } else if (spec.length == 1) conditions.remove(n);
                    else throw new IllegalArgumentException("break LINE if NAME OP VALUE");
                    if (parts[0].equals("break")) breaks.add(n);
                    else breaks.remove(n);
                }
                yield breaks.toString();
            }
            case "save" -> { save(checkpoint); yield "Saved " + checkpoint; }
            case "load" -> { load(checkpoint); yield where(); }
            default -> "break [line [if NAME OP VALUE]] | clear line | back | step | continue | where | vars | stack | save | load | quit";
        };
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("Usage: com.follarce.fcl.FclDebugger SOURCE.fcl");
            return;
        }
        Path source = Path.of(args[0]);
        Path checkpoint = source.resolveSibling(source.getFileName() + ".debug.json");
        FclDebugger debugger = new FclDebugger(Files.readString(source));
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        System.out.println(debugger.command("help", checkpoint));
        System.out.println(debugger.where());
        while (true) {
            System.out.print("debug> ");
            String input = reader.readLine();
            if (input == null || input.strip().equals("quit")) return;
            try {
                System.out.println(debugger.command(input, checkpoint));
            } catch (IOException | RuntimeException error) {
                System.err.println("Debug error: " + error.getMessage());
            }
        }
    }
}
