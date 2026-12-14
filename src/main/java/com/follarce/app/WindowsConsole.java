package com.follarce.app;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import static java.lang.foreign.ValueLayout.*;

/** The server handles echo and line editing. Keep console I/O in UTF-16. */
@SuppressWarnings("restricted")
final class WindowsConsole implements AutoCloseable {
    private static final SymbolLookup API = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
    private static MethodHandle function(String name, MemoryLayout... parameters) {
        return Linker.nativeLinker().downcallHandle(API.findOrThrow(name),
                FunctionDescriptor.of(JAVA_INT, parameters));
    }
    private static final MethodHandle GET = function("GetConsoleMode", ADDRESS, ADDRESS);
    private static final MethodHandle SET = function("SetConsoleMode", ADDRESS, JAVA_INT);
    private static final MethodHandle READ = function("ReadConsoleW", ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS);
    private static final MethodHandle WRITE = function("WriteConsoleW", ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS);
    private static final MethodHandle HANDLE = Linker.nativeLinker().downcallHandle(
            API.findOrThrow("GetStdHandle"), FunctionDescriptor.of(ADDRESS, JAVA_INT));
    private static Object call(MethodHandle method, Object... args) {
        try {
            return method.invokeWithArguments(args);
        } catch (Throwable problem) {
            throw new IllegalStateException("Windows console call failed", problem);
        }
    }
    private static void check(MethodHandle method, Object... args) {
        if ((int) call(method, args) == 0) throw new IllegalStateException("Windows console unavailable");
    }
    private static int mode(MemorySegment handle) {
        try (var arena = Arena.ofConfined()) {
            var value = arena.allocate(JAVA_INT);
            check(GET, handle, value);
            return value.get(JAVA_INT, 0);
        }
    }
    private final MemorySegment in = (MemorySegment) call(HANDLE, -10);
    private final MemorySegment out = (MemorySegment) call(HANDLE, -11);
    private final int input = mode(in), output = mode(out);
    private final Thread restore = new Thread(this::reset, "restore-console");

    WindowsConsole() {
        Runtime.getRuntime().addShutdownHook(restore);
        try {
            // Disable processed, line, echo and Quick Edit. Enable VT input and output.
            check(SET, in, (input & ~0x47) | 0x280);
            check(SET, out, output | 5);
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }
    private void reset() {
        call(SET, in, input);
        call(SET, out, output);
    }
    public void close() {
        reset();
        try { Runtime.getRuntime().removeShutdownHook(restore); }
        catch (IllegalStateException shuttingDown) { /* hook also restores the console */ }
    }
    void write(String text) throws IOException {
        if (text.isEmpty()) return;
        try (var arena = Arena.ofConfined()) {
            var data = arena.allocateFrom(JAVA_CHAR, text.toCharArray());
            var count = arena.allocate(JAVA_INT);
            for (int i = 0; i < text.length();) {
                check(WRITE, out, data.asSlice(2L*i), text.length()-i, count, MemorySegment.NULL);
                int n = count.get(JAVA_INT, 0);
                if (n <= 0) throw new IOException("Console write failed");
                i += n;
            }
        }
    }
    void pump(OutputStream keys) throws IOException {
        try (var arena = Arena.ofConfined()) {
            var data = arena.allocate(JAVA_CHAR, 256);
            var count = arena.allocate(JAVA_INT);
            String carry = "";
            while (true) {
                check(READ, in, data, 256, count, MemorySegment.NULL);
                int n = count.get(JAVA_INT, 0);
                if (n == 0) return;
                String s = carry + new String(data.asSlice(0, 2L*n).toArray(JAVA_CHAR));
                carry = "";
                if (Character.isHighSurrogate(s.charAt(s.length()-1))) {
                    carry = s.substring(s.length()-1);
                    s = s.substring(0, s.length()-1);
                }
                keys.write(s.replace("\003", "\0I\n").getBytes(StandardCharsets.UTF_8));
                keys.flush();
            }
        }
    }
}
