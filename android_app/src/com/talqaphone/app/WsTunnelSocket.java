package com.talqaphone.app;

import android.os.Build;
import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Pure zero-dependency RFC-6455 WebSocket-over-TLS client wrapped as a standard java.net.Socket.
 * Allows HttpFileServer.handleClientStream() to serve every single endpoint (files, photos,
 * videos, thumbnails, clipboard, archive, delete) transparently over Cloudflare HTTPS/WSS from
 * any 4G/5G or remote Wi-Fi network worldwide.
 */
public class WsTunnelSocket extends Socket {
    private final Socket raw;
    private final InputStream wsIn;
    private final OutputStream wsOut;
    private final Object writeLock = new Object();
    private volatile boolean closed = false;

    private WsTunnelSocket(Socket rawSock, InputStream rawIn, OutputStream rawOut) {
        this.raw = rawSock;
        this.wsIn = new WsInputStream(rawIn, rawOut);
        this.wsOut = new WsOutputStream(rawOut);
    }

    public static WsTunnelSocket connect(String host, int port, boolean useTls, String path,
                                         String token, String deviceName, int connectTimeoutMs) throws IOException {
        return connect(host, null, port, useTls, path, token, deviceName, connectTimeoutMs);
    }

    public static WsTunnelSocket connect(String host, String fallbackIp, int port, boolean useTls, String path,
                                         String token, String deviceName, int connectTimeoutMs) throws IOException {
        host = host != null ? host.replace("\r", "").replace("\n", "") : "";
        path = path != null ? path.replace("\r", "").replace("\n", "") : "/";
        token = token != null ? token.replace("\r", "").replace("\n", "") : "";
        deviceName = deviceName != null ? deviceName.replace("\r", "").replace("\n", "") : "";

        String connectTarget = host;
        boolean usedFallbackIp = false;
        try {
            java.net.InetAddress.getByName(host);
        } catch (Exception dnsErr) {
            if (fallbackIp != null && !fallbackIp.isEmpty()) {
                connectTarget = fallbackIp;
                usedFallbackIp = true;
            } else {
                String resolved = RemoteRendezvous.resolveViaDoH(host);
                if (resolved != null && !resolved.isEmpty()) {
                    connectTarget = resolved;
                }
            }
        }
        Socket sock = null;
        try {
            sock = openRawSocket(host, connectTarget, port, useTls, connectTimeoutMs);
        } catch (IOException firstErr) {
            if (usedFallbackIp) {
                String dohIp = RemoteRendezvous.resolveViaDoH(host);
                if (dohIp != null && !dohIp.isEmpty() && !dohIp.equals(connectTarget)) {
                    sock = openRawSocket(host, dohIp, port, useTls, connectTimeoutMs);
                } else {
                    throw firstErr;
                }
            } else {
                throw firstErr;
            }
        }

        try {
            byte[] nonce = new byte[16];
            new SecureRandom().nextBytes(nonce);
            String wsKey = Base64.encodeToString(nonce, Base64.NO_WRAP);

            String hostHdr = ((useTls && port == 443) || (!useTls && port == 80)) ? host : (host + ":" + port);
            String req = "GET " + path + " HTTP/1.1\r\n" +
                    "Host: " + hostHdr + "\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: " + wsKey + "\r\n" +
                    "Sec-WebSocket-Version: 13\r\n" +
                    "X-Talqa-Token: " + token + "\r\n" +
                    "X-Talqa-Name: " + deviceName + "\r\n" +
                    "X-Talqa-Remote: 1\r\n" +
                    "User-Agent: TalqaPhone/1.4\r\n\r\n";

            OutputStream rawOut = sock.getOutputStream();
            rawOut.write(req.getBytes(StandardCharsets.US_ASCII));
            rawOut.flush();

            BufferedInputStream rawIn = new BufferedInputStream(sock.getInputStream(), 32768);
            StringBuilder hdr = new StringBuilder();
            int b;
            int st = 0;
            while ((b = rawIn.read()) != -1) {
                hdr.append((char) b);
                if (hdr.length() > 4096) break;
                if (st == 0 && b == '\r') st = 1;
                else if (st == 1 && b == '\n') st = 2;
                else if (st == 2 && b == '\r') st = 3;
                else if (st == 3 && b == '\n') break;
                else st = 0;
            }
            String hStr = hdr.toString();
            if (!hStr.startsWith("HTTP/1.1 101")) {
                throw new IOException("WS upgrade rejected: " + hStr.split("\r\n")[0]);
            }
            String expectedAccept = computeWsAccept(wsKey);
            if (!verifyWsAccept(hStr, expectedAccept)) {
                throw new IOException("WS Sec-WebSocket-Accept mismatch");
            }
            return new WsTunnelSocket(sock, rawIn, rawOut);
        } catch (IOException e) {
            try { sock.close(); } catch (Exception ignored) {}
            throw e;
        }
    }

    private static Socket openRawSocket(String sniHost, String connectTarget, int port, boolean useTls, int connectTimeoutMs) throws IOException {
        if (useTls) {
            SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) sf.createSocket();
            try {
                try {
                    SSLParameters sp = ssl.getSSLParameters();
                    sp.setServerNames(java.util.Collections.<javax.net.ssl.SNIServerName>singletonList(new SNIHostName(sniHost)));
                    if (Build.VERSION.SDK_INT >= 24) sp.setEndpointIdentificationAlgorithm("HTTPS");
                    ssl.setSSLParameters(sp);
                } catch (Exception ignored) {}
                ssl.connect(new InetSocketAddress(connectTarget, port), connectTimeoutMs);
                ssl.setTcpNoDelay(true);
                ssl.setKeepAlive(true);
                ssl.setSoTimeout(8000);
                try { ssl.setSendBufferSize(1024 * 1024); } catch (Exception ignored) {}
                try { ssl.setReceiveBufferSize(1024 * 1024); } catch (Exception ignored) {}
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(sniHost, ssl.getSession())) {
                    throw new IOException("TLS hostname verification failed for " + sniHost);
                }
                return ssl;
            } catch (IOException e) {
                try { ssl.close(); } catch (Exception ignored) {}
                throw e;
            }
        } else {
            Socket sock = new Socket();
            try {
                sock.connect(new InetSocketAddress(connectTarget, port), connectTimeoutMs);
                sock.setTcpNoDelay(true);
                sock.setKeepAlive(true);
                sock.setSoTimeout(8000);
                return sock;
            } catch (IOException e) {
                try { sock.close(); } catch (Exception ignored) {}
                throw e;
            }
        }
    }

    private static String computeWsAccept(String wsKey) {
        try {
            java.security.MessageDigest sha1 = java.security.MessageDigest.getInstance("SHA-1");
            byte[] dig = sha1.digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));
            return Base64.encodeToString(dig, Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean verifyWsAccept(String headers, String expected) {
        if (expected == null || expected.isEmpty()) return false;
        for (String line : headers.split("\r\n")) {
            int col = line.indexOf(':');
            if (col > 0 && line.substring(0, col).trim().equalsIgnoreCase("Sec-WebSocket-Accept")) {
                return expected.equals(line.substring(col + 1).trim());
            }
        }
        return false;
    }

    @Override
    public InputStream getInputStream() {
        return wsIn;
    }

    @Override
    public OutputStream getOutputStream() {
        return wsOut;
    }

    @Override
    public void setSoTimeout(int timeout) throws SocketException {
        raw.setSoTimeout(timeout);
    }

    @Override
    public void setTcpNoDelay(boolean on) throws SocketException {
        raw.setTcpNoDelay(on);
    }

    @Override
    public void setKeepAlive(boolean on) throws SocketException {
        raw.setKeepAlive(on);
    }

    @Override
    public void setSendBufferSize(int size) throws SocketException {
        raw.setSendBufferSize(size);
    }

    @Override
    public void setReceiveBufferSize(int size) throws SocketException {
        raw.setReceiveBufferSize(size);
    }

    @Override
    public boolean isClosed() {
        return closed || raw.isClosed();
    }

    @Override
    public boolean isConnected() {
        return !closed && raw.isConnected();
    }

    @Override
    public void shutdownOutput() throws IOException {
        try {
            if (!closed) writeMaskedFrame(raw.getOutputStream(), 0x8, new byte[0], 0, 0);
        } catch (Exception ignored) {}
        try { raw.shutdownOutput(); } catch (Exception ignored) {}
    }

    private final SecureRandom maskRng = new SecureRandom();

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        try { writeMaskedFrame(raw.getOutputStream(), 0x8, new byte[0], 0, 0); } catch (Exception ignored) {}
        raw.close();
    }

    private void writeMaskedFrame(OutputStream out, int opcode, byte[] data, int off, int len) throws IOException {
        int r = maskRng.nextInt();
        byte m0 = (byte) (r >>> 24);
        byte m1 = (byte) (r >>> 16);
        byte m2 = (byte) (r >>> 8);
        byte m3 = (byte) r;

        int hdrLen = (len < 126) ? 6 : ((len < 65536) ? 8 : 14);
        byte[] frame = new byte[hdrLen + len];
        int p = 0;
        frame[p++] = (byte) (0x80 | (opcode & 0x0f));
        if (len < 126) {
            frame[p++] = (byte) (0x80 | len);
        } else if (len < 65536) {
            frame[p++] = (byte) (0x80 | 126);
            frame[p++] = (byte) ((len >>> 8) & 0xff);
            frame[p++] = (byte) (len & 0xff);
        } else {
            frame[p++] = (byte) (0x80 | 127);
            frame[p++] = 0; frame[p++] = 0; frame[p++] = 0; frame[p++] = 0;
            frame[p++] = (byte) ((len >>> 24) & 0xff);
            frame[p++] = (byte) ((len >>> 16) & 0xff);
            frame[p++] = (byte) ((len >>> 8) & 0xff);
            frame[p++] = (byte) (len & 0xff);
        }
        frame[p++] = m0;
        frame[p++] = m1;
        frame[p++] = m2;
        frame[p++] = m3;

        int i = 0;
        int end4 = len & ~3;
        while (i < end4) {
            frame[p + i] = (byte) (data[off + i] ^ m0);
            frame[p + i + 1] = (byte) (data[off + i + 1] ^ m1);
            frame[p + i + 2] = (byte) (data[off + i + 2] ^ m2);
            frame[p + i + 3] = (byte) (data[off + i + 3] ^ m3);
            i += 4;
        }
        while (i < len) {
            byte mk = (i & 3) == 0 ? m0 : ((i & 3) == 1 ? m1 : ((i & 3) == 2 ? m2 : m3));
            frame[p + i] = (byte) (data[off + i] ^ mk);
            i++;
        }
        synchronized (writeLock) {
            out.write(frame, 0, frame.length);
            out.flush();
        }
    }

    private final class WsOutputStream extends OutputStream {
        private final OutputStream out;
        private static final int MAX_CHUNK = 256 * 1024;

        WsOutputStream(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            byte[] one = new byte[]{(byte) b};
            write(one, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (closed) throw new IOException("WS closed");
            int pos = off;
            int rem = len;
            while (rem > 0) {
                int chunk = Math.min(rem, MAX_CHUNK);
                writeMaskedFrame(out, 0x2, b, pos, chunk);
                pos += chunk;
                rem -= chunk;
            }
        }

        @Override
        public void flush() throws IOException {
            synchronized (writeLock) {
                out.flush();
            }
        }

        @Override
        public void close() throws IOException {
            WsTunnelSocket.this.close();
        }
    }

    private final class WsInputStream extends InputStream {
        private final InputStream in;
        private final OutputStream out;
        private byte[] curBuf = null;
        private int curPos = 0;
        private int curLen = 0;

        WsInputStream(InputStream in, OutputStream out) {
            this.in = in;
            this.out = out;
        }

        private void readExact(byte[] dst, int off, int len) throws IOException {
            int got = 0;
            while (got < len) {
                int r = in.read(dst, off + got, len - got);
                if (r < 0) throw new IOException("EOF in WS frame");
                got += r;
            }
        }

        private boolean fillNextFrame() throws IOException {
            while (!closed) {
                int b0 = in.read();
                if (b0 < 0) return false;
                int b1 = in.read();
                if (b1 < 0) return false;

                int opcode = b0 & 0x0f;
                boolean masked = (b1 & 0x80) != 0;
                long payloadLen = b1 & 0x7f;
                if (payloadLen == 126) {
                    byte[] ext = new byte[2];
                    readExact(ext, 0, 2);
                    payloadLen = ((ext[0] & 0xff) << 8) | (ext[1] & 0xff);
                } else if (payloadLen == 127) {
                    byte[] ext = new byte[8];
                    readExact(ext, 0, 8);
                    payloadLen = 0;
                    for (int i = 0; i < 8; i++) payloadLen = (payloadLen << 8) | (ext[i] & 0xff);
                }
                if (payloadLen < 0 || payloadLen > 16 * 1024 * 1024) {
                    throw new IOException("Invalid WS frame len: " + payloadLen);
                }
                byte[] mask = null;
                if (masked) {
                    mask = new byte[4];
                    readExact(mask, 0, 4);
                }
                byte[] payload = new byte[(int) payloadLen];
                if (payloadLen > 0) {
                    readExact(payload, 0, (int) payloadLen);
                    if (masked && mask != null) {
                        for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
                    }
                }

                if (opcode == 0x8) {
                    closed = true;
                    return false;
                } else if (opcode == 0x9) {
                    // Respond to Ping with masked Pong automatically!
                    try { writeMaskedFrame(out, 0xA, payload, 0, payload.length); } catch (Exception ignored) {}
                    continue;
                } else if (opcode == 0xA) {
                    continue;
                } else if (opcode == 0x2 || opcode == 0x1 || opcode == 0x0) {
                    if (payload.length == 0) continue;
                    curBuf = payload;
                    curPos = 0;
                    curLen = payload.length;
                    return true;
                }
            }
            return false;
        }

        @Override
        public int read() throws IOException {
            if (curBuf == null || curPos >= curLen) {
                if (!fillNextFrame()) return -1;
            }
            return curBuf[curPos++] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len <= 0) return 0;
            if (curBuf == null || curPos >= curLen) {
                if (!fillNextFrame()) return -1;
            }
            int take = Math.min(len, curLen - curPos);
            System.arraycopy(curBuf, curPos, b, off, take);
            curPos += take;
            return take;
        }

        @Override
        public void close() throws IOException {
            WsTunnelSocket.this.close();
        }
    }
}
