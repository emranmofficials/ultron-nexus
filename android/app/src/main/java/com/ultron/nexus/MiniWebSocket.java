package com.ultron.nexus;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal pure-Java RFC 6455 WebSocket client over TLS (zero external dependencies).
 * Supports text frames, fragmented message reassembly, client masking, ping/pong & close.
 */
public final class MiniWebSocket {
    public interface Listener {
        void onOpen();
        void onText(String message);
        void onError(String error);
        void onClose(int code, String reason);
    }

    private final URI uri;
    private final Listener listener;
    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private volatile boolean open = false;
    private final Object writeLock = new Object();
    private final SecureRandom rng = new SecureRandom();

    public MiniWebSocket(String url, Listener listener) {
        this.uri = URI.create(url);
        this.listener = listener;
    }

    public boolean isOpen() {
        return open;
    }

    public void connect() {
        new Thread(() -> {
            try {
                boolean tls = "wss".equalsIgnoreCase(uri.getScheme());
                String host = uri.getHost();
                int port = uri.getPort();
                if (port == -1) port = tls ? 443 : 80;
                String path = uri.getRawPath();
                if (path == null || path.isEmpty()) path = "/";
                if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
                    path += "?" + uri.getRawQuery();
                }

                if (tls) {
                    SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                    SSLSocket ssl = (SSLSocket) factory.createSocket(host, port);
                    ssl.setSoTimeout(0); // blocking read for live session
                    ssl.startHandshake();
                    socket = ssl;
                } else {
                    socket = new Socket(host, port);
                    socket.setSoTimeout(0);
                }

                in = new BufferedInputStream(socket.getInputStream(), 16384);
                out = socket.getOutputStream();

                byte[] keyBytes = new byte[16];
                rng.nextBytes(keyBytes);
                String wsKey = Base64.getEncoder().encodeToString(keyBytes);

                String req = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + host + ((port == 443 || port == 80) ? "" : ":" + port) + "\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                        + "Sec-WebSocket-Version: 13\r\n"
                        + "Origin: https://" + host + "\r\n\r\n";

                synchronized (writeLock) {
                    out.write(req.getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }

                // Read HTTP response headers
                ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
                int prev3 = 0, prev2 = 0, prev1 = 0, cur;
                while ((cur = in.read()) != -1) {
                    hdrBuf.write(cur);
                    if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && cur == '\n') break;
                    prev3 = prev2; prev2 = prev1; prev1 = cur;
                    if (hdrBuf.size() > 16384) throw new IOException("Handshake header too large");
                }
                String headers = hdrBuf.toString(StandardCharsets.US_ASCII.name());
                if (!headers.startsWith("HTTP/1.1 101") && !headers.startsWith("HTTP/1.0 101")) {
                    String firstLine = headers.split("\r\n")[0];
                    throw new IOException("WebSocket upgrade failed: " + firstLine);
                }

                // Verify Sec-WebSocket-Accept
                MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
                String expected = Base64.getEncoder().encodeToString(
                        sha1.digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
                if (!headers.toLowerCase().contains(expected.toLowerCase())) {
                    // Case-sensitive base64 check fallback
                    if (!headers.contains(expected)) {
                        throw new IOException("Invalid Sec-WebSocket-Accept header");
                    }
                }

                open = true;
                if (listener != null) listener.onOpen();
                readLoop();
            } catch (Exception e) {
                open = false;
                if (listener != null) listener.onError(e.getMessage() == null ? e.toString() : e.getMessage());
                closeQuietly();
            }
        }, "MiniWebSocket-IO").start();
    }

    private void readLoop() throws IOException {
        ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
        int fragOpcode = -1;

        while (open) {
            int b0 = in.read();
            if (b0 == -1) break;
            int b1 = in.read();
            if (b1 == -1) break;

            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;

            if (len == 126) {
                len = ((readByte() & 0xFF) << 8) | (readByte() & 0xFF);
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | (readByte() & 0xFFL);
                }
            }
            if (len > 16 * 1024 * 1024) throw new IOException("Frame too large: " + len);

            byte[] mask = null;
            if (masked) {
                mask = new byte[4];
                readFully(mask);
            }
            byte[] payload = new byte[(int) len];
            readFully(payload);
            if (masked && mask != null) {
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
            }

            if (opcode == 0x8) { // Close
                int code = 1000;
                String reason = "";
                if (payload.length >= 2) {
                    code = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
                    if (payload.length > 2) {
                        reason = new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8);
                    }
                }
                open = false;
                if (listener != null) listener.onClose(code, reason);
                closeQuietly();
                return;
            } else if (opcode == 0x9) { // Ping -> Pong
                sendFrame(0xA, payload);
            } else if (opcode == 0xA) {
                // Pong ignored
            } else if (opcode == 0x1 || opcode == 0x2 || opcode == 0x0) {
                if (opcode != 0x0) {
                    fragOpcode = opcode;
                    fragBuf.reset();
                }
                fragBuf.write(payload);
                if (fin) {
                    byte[] full = fragBuf.toByteArray();
                    fragBuf.reset();
                    if ((fragOpcode == 0x1 || fragOpcode == 0x2) && listener != null) {
                        listener.onText(new String(full, StandardCharsets.UTF_8));
                    }
                    fragOpcode = -1;
                }
            }
        }
        if (open) {
            open = false;
            if (listener != null) listener.onClose(1006, "Connection closed");
        }
        closeQuietly();
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b == -1) throw new IOException("Unexpected EOF");
        return b;
    }

    private void readFully(byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int r = in.read(buf, off, buf.length - off);
            if (r == -1) throw new IOException("Unexpected EOF");
            off += r;
        }
    }

    public boolean sendText(String text) {
        if (!open || text == null) return false;
        try {
            sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException e) {
            open = false;
            if (listener != null) listener.onError("Send failed: " + e.getMessage());
            closeQuietly();
            return false;
        }
    }

    private void sendFrame(int opcode, byte[] payload) throws IOException {
        byte[] mask = new byte[4];
        rng.nextBytes(mask);
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
        frame.write(0x80 | (opcode & 0x0F));
        int len = payload.length;
        if (len <= 125) {
            frame.write(0x80 | len);
        } else if (len <= 65535) {
            frame.write(0x80 | 126);
            frame.write((len >> 8) & 0xFF);
            frame.write(len & 0xFF);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) {
                frame.write((int) ((len >> (8 * i)) & 0xFF));
            }
        }
        frame.write(mask);
        byte[] masked = new byte[len];
        for (int i = 0; i < len; i++) masked[i] = (byte) (payload[i] ^ mask[i % 4]);
        frame.write(masked);

        synchronized (writeLock) {
            if (!open && opcode != 0x8) return;
            out.write(frame.toByteArray());
            out.flush();
        }
    }

    public void close() {
        if (open) {
            open = false;
            try { sendFrame(0x8, new byte[]{0x03, (byte) 0xE8}); } catch (Exception ignored) {}
        }
        closeQuietly();
    }

    private void closeQuietly() {
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
    }
}
