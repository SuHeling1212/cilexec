package com.follarce.fcl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FclDebuggerTest {
    @TempDir Path dir;

    @Test void resumeInsideCall() throws Exception {
        String source = """
                func twice(n) {
                    x = n + n
                    return x
                }
                answer = twice(21)
                """;
        Path file = dir.resolve("session.json");
        var debug = new FclDebugger(source);
        debug.command("break 3", file);
        String stop = debug.command("continue", file);
        assertTrue(stop.startsWith("BREAK "), stop);
        debug.command("save", file);

        var fresh = new FclDebugger(source);
        assertEquals(stop.substring(6), fresh.command("load", file));
        assertEquals("[3]", fresh.command("break", file));
        assertTrue(fresh.command("stack", file).contains("twice"));
        assertTrue(fresh.command("vars", file).contains("x=42"));
        assertTrue(fresh.command("continue", file).contains("COMPLETED"));
        assertTrue(fresh.command("vars", file).contains("answer=42"));
        assertThrows(IllegalArgumentException.class,
                () -> new FclDebugger(source + "x = 1").command("load", file));
    }

    @Test void loopRearmsAndStepExecutesOnce() throws Exception {
        var debug = new FclDebugger("i = 0\nwhile i < 3 {\n i = i + 1\n}\n");
        Path file = dir.resolve("session.json");
        assertThrows(IllegalArgumentException.class, () -> debug.command("break 99", file));
        debug.command("break 3", file);
        assertTrue(debug.command("continue", file).startsWith("BREAK "));
        debug.command("step", file);
        assertTrue(debug.command("vars", file).contains("i=1"));
        assertTrue(debug.command("continue", file).startsWith("BREAK "));
        assertTrue(debug.command("continue", file).startsWith("BREAK "));
        assertTrue(debug.command("vars", file).contains("i=2"));
        debug.command("clear 3", file);
        assertTrue(debug.command("continue", file).contains("COMPLETED"));
    }

    @Test void conditionalSnapshotAndBack() throws Exception {
        String source = "i = 0\nwhile i < 5 {\n i = i + 1\n}\n";
        var debug = new FclDebugger(source);
        Path file = dir.resolve("conditional.json");
        debug.command("break 3 if i >= 2", file);
        debug.command("save", file);
        var fresh = new FclDebugger(source);
        fresh.command("load", file);
        assertTrue(fresh.command("continue", file).startsWith("BREAK "));
        assertTrue(fresh.command("vars", file).contains("i=2"));
        fresh.command("step", file);
        assertTrue(fresh.command("vars", file).contains("i=3"));
        fresh.command("back", file);
        assertTrue(fresh.command("vars", file).contains("i=2"));
        assertTrue(fresh.command("continue", file).startsWith("BREAK "));
        assertTrue(fresh.command("vars", file).contains("i=3"));
    }
}
