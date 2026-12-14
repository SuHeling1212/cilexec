package com.follarce.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.awt.Robot;
import java.awt.event.KeyEvent;

public class ChineseProbe {
    public static void main(String[] args) throws Exception {
        try (var win = new WindowsConsole()) {
            win.write("\r\nCilExec Windows 10\r\n|1234567890123456|\r\n|中文终端测试成功|\r\n|AB中文CD测试EFGH|\r\n\033[32m绿色文字\033[0m  输入密码\r\n");
            Thread.sleep(1500);
            var bot = new Robot();
            Thread.ofPlatform().daemon().start(() -> {
                bot.delay(500);
                bot.keyPress(KeyEvent.VK_Q);
                bot.keyRelease(KeyEvent.VK_Q);
            });
            try {
                win.pump(new OutputStream() {
                    public void write(int b) throws IOException {
                        if (b != 'q' && b != 'Q') throw new IOException("Unexpected test key");
                        throw new EOFException();
                    }
                });
                throw new IOException("Missing key");
            } catch (EOFException ok) { win.write("Key OK\r\n"); }
        }
    }
}
