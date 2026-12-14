package com.follarce.app;

import java.nio.file.*;
import java.io.*;

public final class ConsoleProbe {
    public static void main(String[] args) throws Exception {
        try (var console = new WindowsConsole()) {
            console.write("中文");
            Files.writeString(Path.of("ready.txt"), "ready");
            console.pump(new OutputStream() {
                public void write(int b) throws IOException {
                    if (b != 'q') throw new IOException("Unexpected key");
                    Files.writeString(Path.of("key.txt"), "ok");
                    throw new EOFException();
                }
            });
        } catch (EOFException expected) {
            return;
        }
    }
}
