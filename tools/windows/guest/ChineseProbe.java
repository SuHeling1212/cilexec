package com.follarce.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.awt.Robot;
import java.awt.event.KeyEvent;

public class ChineseProbe {
    public static void main(String[] args) throws Exception {
        try (var win = new WindowsConsole()) {
            win.write("\r\nCilExec Windows 10\r\n|1234567890123456|\r\n|中文终端测试成功|\r\n|AB中文CD测试EFGH|\r\n\033[32m绿色文字\033[0m  输入密码\r\n");
            Thread.ofPlatform().daemon().start(() -> {
                try { Thread.sleep(25000); } catch (InterruptedException ignored) { return; }
                Runtime.getRuntime().halt(2);
            });
            try {
                win.pump(new OutputStream() {
                    public void write(int b) throws IOException {
                        if (b != '7') throw new IOException("Unexpected test key");
                        throw new EOFException();
                    }
                });
                throw new IOException("Missing key");
            } catch (EOFException ok) { win.write("Key OK\r\n"); }
        }
    }
}
