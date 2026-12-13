package com.follarce.terminal;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalServerInputPumpTest {
    @Test
    @SuppressWarnings("try")
    @org.junit.jupiter.api.Timeout(5)
    void windowKeysStayOutOfPromptAndReplaceQueuedDirections() throws Exception {
        var socket = new java.io.PipedInputStream(8192);
        try (var writer = new java.io.PipedOutputStream(socket);
             var input = new TerminalServer.DimensionInputStream(socket, Duration.ofMinutes(5).toNanos())) {
            input.beginKeyMode();
            var drained = new java.util.concurrent.CountDownLatch(1);
            input.onDisconnect(drained::countDown);
            // Up repeated, Down, x, w, then a normal terminal character.
            writer.write(("\0G G1tB\n".repeat(90) + "\0G G1tC\n\0G eA==\n\0G dw==\na")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            writer.close();
            // Wait for EOF so the consumer sees the full backlog.
            assertTrue(drained.await(3, TimeUnit.SECONDS));
            assertEquals(27, input.read());
            assertEquals('[', input.read());
            assertEquals('B', input.read());
            assertEquals('x', input.read());
            input.endKeyMode();
            assertEquals('a', input.read());
            assertEquals(-1, input.read());
        }
    }

    @Test
    void lateWindowInputCannotBecomeACommand() throws Exception {
        var socket = new java.io.ByteArrayInputStream(
                "\0G dw==\n\0G DQ==\nq".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        try (var input = new TerminalServer.DimensionInputStream(socket, Duration.ofMinutes(5).toNanos())) {
            assertEquals('q', input.read());
            assertEquals(-1, input.read());
        }
    }

    @Test
    void resizeFramesWakeRawKeyModeOnceAndAreCoalesced() throws Exception {
        java.io.PipedInputStream socket = new java.io.PipedInputStream();
        java.io.PipedOutputStream writer = new java.io.PipedOutputStream(socket);
        TerminalServer.DimensionInputStream input = new TerminalServer.DimensionInputStream(
                socket, Duration.ofMinutes(5).toNanos());
        try {
            input.beginKeyMode();
            writer.write(new byte[]{0, 'S', ' ', '4', '0', ' ', '1', '2', '0', '\n'});
            writer.write(new byte[]{0, 'S', ' ', '4', '1', ' ', '1', '2', '1', '\n'});
            writer.write('x');
            writer.flush();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (input.available() < 2 && System.nanoTime() < deadline) Thread.yield();

            assertTrue(input.available() >= 2);
            assertEquals(0, input.read());
            assertEquals('x', input.read());
            assertEquals(0, input.available(), "pending resize frames must collapse to one event");
        } finally {
            input.close();
            writer.close();
            socket.close();
        }
    }

    @Test
    void closingAConnectionWithAFullInputQueueStopsThePumpThread() throws Exception {
        // The source never ends and never blocks, so the pump fills the 64 KiB queue
        // and then parks on ArrayBlockingQueue.put() — exactly the leaked-thread state
        // from the bug report. Closing the transport must interrupt that thread.
        InputStream endless = new InputStream() {
            @Override
            public int read() {
                return 'x';
            }
        };
        TerminalServer.DimensionInputStream input =
                new TerminalServer.DimensionInputStream(endless,
                        Duration.ofMinutes(5).toNanos());
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (input.available() < 64 * 1024 && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertEquals(64 * 1024, input.available(),
                    "the input queue must be full before close() is exercised");

            Thread pump = input.pumpThread();
            assertNotNull(pump, "the pump thread must be tracked");
            input.close();
            pump.join(TimeUnit.SECONDS.toMillis(2));
            assertFalse(pump.isAlive(),
                    "the pump thread must terminate after close() with a full queue");
        } finally {
            input.close();
        }
    }
}
