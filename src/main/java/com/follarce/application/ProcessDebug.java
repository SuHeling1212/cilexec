package com.follarce.application;

import com.follarce.domain.process.CilProcess;
import com.follarce.domain.process.Continuation;
import java.time.Instant;
import com.follarce.fcl.FclProgram;
import java.util.LinkedHashMap;

/** One outstanding scheduler request per process. Zero means one interpreter step. */
final class ProcessDebug {
    static final String KEY = "cilexec.debug.until";

    static Continuation arm(Continuation state, int line) {
        var globals = new LinkedHashMap<>(state.globalVariables());
        globals.put(KEY, new Continuation.PersistedValue("integer", Integer.toString(line)));
        return state.withGlobalVariables(globals);
    }

    static Continuation clear(Continuation state) {
        if (!state.globalVariables().containsKey(KEY)) return state;
        var globals = new LinkedHashMap<>(state.globalVariables());
        globals.remove(KEY);
        return state.withGlobalVariables(globals);
    }

    static CilProcess pause(CilProcess target, Instant now) {
        if (request(target.continuation()) < 0 || target.status() == CilProcess.Status.PAUSED) {
            return target.transitionTo(CilProcess.Status.PAUSED, now);
        }
        return target.commitStatement(clear(target.continuation()), CilProcess.Status.PAUSED,
                target.stateVersion(), target.executionEpoch(), now);
    }

    static int request(Continuation state) {
        var value = state.globalVariables().get(KEY);
        return value == null ? -1 : Integer.parseInt(value.canonicalPayload());
    }

    static int line(FclProgram program, int pc) {
        return pc >= program.instructions().size() ? -1 : program.instructions().get(pc).line();
    }
}
