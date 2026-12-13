package com.follarce.app;

import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.event.*;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JFrame;

/** One display per attached local client. Never queue a backlog of obsolete frames. */
final class PixelWindow implements AutoCloseable {
    private final PixelSurface.Decoder decoder = new PixelSurface.Decoder();
    private final OutputStream keys;
    private final AtomicBoolean queued = new AtomicBoolean();
    private volatile PixelSurface latest;
    private JFrame window;
    private PixelView view;
    private boolean warned;

    PixelWindow(OutputStream keys) { this.keys = keys; }

    String feed(String chunk) {
        String text = decoder.feed(chunk);
        if (latest != decoder.current) {
            latest = decoder.current;
            if (GraphicsEnvironment.isHeadless()) {
                if (!warned && latest != null) {
                    warned = true;
                    return text + "\r\nCILPX requires a graphical desktop. Ctrl+C interrupts the program.\r\n";
                }
            } else schedule();
        }
        return text;
    }

    private void schedule() {
        if (queued.compareAndSet(false, true)) EventQueue.invokeLater(() -> {
            queued.set(false);
            PixelSurface frame = latest;
            if (frame == null) {
                if (window != null) window.dispose();
                window = null;
                view = null;
                return;
            }
            if (window == null) open(frame);
            view.current = frame;
            view.repaint();
        });
    }

    private void send(String input) {
        if (latest == null) return;
        try {
            String frame = input.equals("\0I\n") ? input : "\0G "
                    + java.util.Base64.getEncoder().encodeToString(input.getBytes(StandardCharsets.UTF_8))
                    + "\n";
            keys.write(frame.getBytes(StandardCharsets.US_ASCII));
            keys.flush();
        } catch (IOException disconnected) {
            close();
        }
    }

    private void open(PixelSurface frame) {
        window = new JFrame("CilExec Pixel");
        view = new PixelView();
        double scale = Math.min(4, Math.min(960.0 / frame.w, 600.0 / frame.h));
        view.setPreferredSize(new Dimension(Math.max(240, (int)(frame.w * scale)),
                Math.max(160, (int)(frame.h * scale))));
        window.setContentPane(view);
        window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowActivated(WindowEvent event) {
                if (event.getWindow() == window && view != null) view.requestFocusInWindow();
            }
            @Override public void windowClosing(WindowEvent event) {
                send("\033");
                window = null;
                view = null;
            }
        });
        view.setFocusable(true);
        view.setFocusTraversalKeysEnabled(false);
        view.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                String arrow = switch (e.getKeyCode()) {
                    case KeyEvent.VK_LEFT -> "D";
                    case KeyEvent.VK_RIGHT -> "C";
                    case KeyEvent.VK_UP -> "A";
                    case KeyEvent.VK_DOWN -> "B";
                    default -> "";
                };
                if (!arrow.isEmpty()) send("\033[" + arrow);
            }
            @Override public void keyTyped(KeyEvent e) {
                char c = e.getKeyChar();
                if (c != KeyEvent.CHAR_UNDEFINED && c != 0)
                    send(c == 3 ? "\0I\n" : c == '\n' ? "\r" : String.valueOf(c));
            }
        });
        window.pack();
        window.setLocationRelativeTo(null);
        window.setVisible(true);
        view.requestFocusInWindow();
    }

    @Override public void close() {
        if (latest != null) {
            latest = null;
            if (!GraphicsEnvironment.isHeadless()) schedule();
        }
    }
}
