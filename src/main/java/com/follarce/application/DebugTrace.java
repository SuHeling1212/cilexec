package com.follarce.application;

import com.follarce.domain.process.Continuation;
import com.follarce.fcl.FclContinuation;
import com.follarce.fcl.FclContinuationCodec;
import com.follarce.fcl.DebugCondition;
import com.follarce.fcl.FclRuntimeException;
import com.follarce.fcl.FclScope;
import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-program debugger data. Only stopped states are recorded, never replayed. */
record DebugTrace(Map<Integer, DebugCondition> points, List<String> stops) {
    static final String KEY = "cilexec.debug.trace";
    private static final Gson JSON = new Gson();
    private static final FclContinuationCodec CODEC = new FclContinuationCodec();
    private static final DebugTrace EMPTY = new DebugTrace(Map.of(), List.of());

    static Continuation reset(Continuation state) {
        return state.globalVariables().containsKey(KEY) ? EMPTY.write(state) : state;
    }

    static DebugTrace read(Continuation state) {
        var value = state.globalVariables().get(KEY);
        return value == null ? EMPTY : JSON.fromJson(value.canonicalPayload(), DebugTrace.class);
    }

    Continuation write(Continuation state) {
        var globals = new LinkedHashMap<>(state.globalVariables());
        if (points.isEmpty() && stops.isEmpty()) globals.remove(KEY);
        else globals.put(KEY, new Continuation.PersistedValue("application/json", JSON.toJson(this)));
        return state.withGlobalVariables(globals);
    }

    DebugTrace edit(int line, DebugCondition condition) {
        var copy = new LinkedHashMap<>(points);
        if (condition == null) copy.remove(line);
        else copy.put(line, condition);
        if (copy.size() > 64) throw new FclRuntimeException("Maximum 64 breakpoints");
        return new DebugTrace(copy, stops);
    }

    boolean hit(int line, FclContinuation state) {
        DebugCondition point = points.get(line);
        return point != null && point.matches(state);
    }

    List<?> list() {
        return points.entrySet().stream().map(entry -> {
            DebugCondition c = entry.getValue();
            return Map.of("line", (long) entry.getKey(), "name", c.name(), "op", c.operator(),
                    "value", c.name().isEmpty() ? "" : CODEC.valueFromJson(c.literal()));
        }).toList();
    }

    List<?> history() {
        return stops.stream().map(CODEC::valueFromJson).toList();
    }

    private static Map<String, String> preview(FclScope scope) {
        Map<String, String> result = new LinkedHashMap<>();
        scope.values().forEach((key, value) -> {
            if (result.size() >= 16 || key.length() > 128 || key.startsWith("cilexec.")
                    || key.startsWith("\u0001")) return;
            String text = value == null || value instanceof Number || value instanceof Boolean
                    || value instanceof String ? String.valueOf(value) : "<object>";
            result.put(key, text.length() > 128 ? text.substring(0, 128) + "…" : text);
        });
        return result;
    }

    DebugTrace recordStop(int line, FclContinuation state) {
        var recent = new ArrayList<>(stops);
        recent.add(CODEC.valueToJson(Map.of("line", (long) line, "pc", (long) state.programCounter(),
                "depth", (long) state.callStack().size(), "locals", preview(state.scope()),
                "globals", preview(state.globalScope()))));
        if (recent.size() > 16) recent.removeFirst();
        return new DebugTrace(points, recent);
    }
}
