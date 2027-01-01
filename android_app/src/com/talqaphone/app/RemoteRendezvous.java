package com.talqaphone.app;

import android.os.Build;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Locale;
import java.util.Random;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Zero-cost End-to-End Encrypted (AES-256-GCM) Rendezvous & DoH/SNI HTTP Client.
 * Triple-redundant discovery:
 *   1. textdb.dev HTTPS (port 443, ~170ms from Egypt)
 *   2. broker.hivemq.com MQTT-TLS Retained (port 8883)
 *   3. ntfy.sh HTTPS (legacy fallback)
 * Plus automatic DoH (1.1.1.1 / dns.google) + Edge-IP TLS+SNI fallback for mobile data DNS!
 */
public class RemoteRendezvous {
    private static final String TAG = "TalqaRdv";
    private static final String TEXTDB_BASE = "https://textdb.dev/api/data/";
    private static final String NTFY_BASE = "https://ntfy.sh/";

    public static final class HttpResp {
        public final int code;
        public final byte[] body;
        public final String frameHash;
        public HttpResp(int code, byte[] body, String frameHash) {
            this.code = code;
            this.body = body;
            this.frameHash = frameHash != null ? frameHash : "";
        }
    }

    public static final class Endpoint {
        public final String url;
        public final String edgeIp;
        public Endpoint(String url, String edgeIp) {
            this.url = url;
            this.edgeIp = edgeIp != null ? edgeIp : "";
        }
    }

    public static String deriveTopic(String token) {
        if (token == null || token.trim().isEmpty()) return "";
        byte[] dig = sha256("talqa-rdv-topic-v1:" + token.trim());
        if (dig == null) return "";
        StringBuilder sb = new StringBuilder(35);
        sb.append("tq_");
        for (int i = 0; i < 16 && i < dig.length; i++) {
            sb.append(String.format(Locale.US, "%02x", dig[i] & 0xff));
        }
        return sb.toString();
    }

    private static byte[] deriveKey(String token) {
        return sha256("talqa-rdv-key-v1:" + token.trim());
    }

    private static byte[] sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    public static String resolveViaDoH(String host) {
        if (host == null || host.isEmpty()) return "";
        String[] dohUrls = new String[]{
            "https://1.1.1.1/dns-query?name=" + host + "&type=A",
            "https://dns.google/resolve?name=" + host + "&type=A"
        };
        for (String du : dohUrls) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(du).openConnection();
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);
                conn.setRequestProperty("Accept", "application/dns-json");
                if (conn.getResponseCode() != 200) continue;
                InputStream is = conn.getInputStream();
                byte[] raw = readAll(is);
                try { is.close(); } catch (Exception ignored) {}
                JSONObject j = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                org.json.JSONArray ans = j.optJSONArray("Answer");
                if (ans != null) {
                    for (int i = 0; i < ans.length(); i++) {
                        JSONObject a = ans.optJSONObject(i);
                        if (a != null && a.optInt("type", 0) == 1) {
                            String data = a.optString("data", "").trim();
                            if (!data.isEmpty()) return data;
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return "";
    }

    /**
     * Full GET/POST HTTP client with automatic DoH / Edge-IP TLS+SNI fallback when mobile ISP DNS fails!
     */
    public static HttpResp httpRequestWithDnsFallback(
            String method,
            String fullUrl,
            String fallbackIp,
            String token,
            String contentType,
            byte[] body,
            int connectMs,
            int readMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(fullUrl).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Connection", "keep-alive");
            if (token != null && !token.isEmpty()) conn.setRequestProperty("X-Talqa-Token", token);
            if ("POST".equalsIgnoreCase(method) && body != null) {
                conn.setDoOutput(true);
                if (contentType != null && !contentType.isEmpty()) conn.setRequestProperty("Content-Type", contentType);
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream os = conn.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
            }
            int code = conn.getResponseCode();
            String fHash = conn.getHeaderField("X-Frame-Hash");
            if (code == 204) {
                try { InputStream is = conn.getInputStream(); if (is != null) is.close(); } catch (Exception ignored) {}
                return new HttpResp(204, new byte[0], fHash);
            }
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            byte[] respBody = is != null ? readAll(is) : new byte[0];
            if (is != null) try { is.close(); } catch (Exception ignored) {}
            return new HttpResp(code, respBody, fHash);
        } catch (java.net.UnknownHostException uhe) {
            return rawHttpsViaEdgeIp(method, fullUrl, fallbackIp, token, contentType, body, connectMs, readMs);
        } catch (java.net.SocketTimeoutException ste) {
            // Do not blindly retry non-idempotent POST on read timeout
            if (!"POST".equalsIgnoreCase(method) && fullUrl != null && fullUrl.startsWith("https://")) {
                HttpResp fb = rawHttpsViaEdgeIp(method, fullUrl, fallbackIp, token, contentType, body, connectMs, readMs);
                if (fb != null && fb.code > 0) return fb;
            }
            return new HttpResp(-1, new byte[0], "");
        } catch (Exception e) {
            // If HTTPS connect failed and we have an edge IP, retry via TLS+SNI!
            if (fullUrl != null && fullUrl.startsWith("https://")) {
                HttpResp fb = rawHttpsViaEdgeIp(method, fullUrl, fallbackIp, token, contentType, body, connectMs, readMs);
                if (fb != null && fb.code > 0) return fb;
            }
            return new HttpResp(-1, new byte[0], "");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static HttpResp rawHttpsViaEdgeIp(
            String method,
            String fullUrl,
            String fallbackIp,
            String token,
            String contentType,
            byte[] body,
            int connectMs,
            int readMs) {
        SSLSocket ssl = null;
        try {
            URL u = new URL(fullUrl);
            if (!"https".equalsIgnoreCase(u.getProtocol())) return new HttpResp(-1, new byte[0], "");
            String host = u.getHost();
            String ip = (fallbackIp != null && !fallbackIp.isEmpty()) ? fallbackIp : resolveViaDoH(host);
            if (ip == null || ip.isEmpty()) return new HttpResp(-1, new byte[0], "");
            int port = u.getPort() > 0 ? u.getPort() : 443;

            SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
            ssl = (SSLSocket) sf.createSocket();
            try {
                SSLParameters sp = ssl.getSSLParameters();
                sp.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(host)));
                if (Build.VERSION.SDK_INT >= 24) sp.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(sp);
            } catch (Exception ignored) {}
            try {
                ssl.connect(new InetSocketAddress(ip, port), connectMs);
            } catch (Exception firstConnErr) {
                try { ssl.close(); } catch (Exception ignored) {}
                if (fallbackIp != null && !fallbackIp.isEmpty()) {
                    String dohIp = resolveViaDoH(host);
                    if (dohIp == null || dohIp.isEmpty() || dohIp.equals(ip)) throw firstConnErr;
                    ssl = (SSLSocket) sf.createSocket();
                    try {
                        SSLParameters sp = ssl.getSSLParameters();
                        sp.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(host)));
                        if (Build.VERSION.SDK_INT >= 24) sp.setEndpointIdentificationAlgorithm("HTTPS");
                        ssl.setSSLParameters(sp);
                    } catch (Exception ignored) {}
                    ssl.connect(new InetSocketAddress(dohIp, port), connectMs);
                } else {
                    throw firstConnErr;
                }
            }
            ssl.setSoTimeout(readMs);
            ssl.startHandshake();
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                throw new java.io.IOException("TLS hostname mismatch");
            }

            String pathQ = u.getPath() + (u.getQuery() != null ? ("?" + u.getQuery()) : "");
            if (pathQ.isEmpty()) pathQ = "/";
            StringBuilder req = new StringBuilder();
            req.append(method).append(" ").append(pathQ).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host).append("\r\n");
            if (token != null && !token.isEmpty()) req.append("X-Talqa-Token: ").append(token).append("\r\n");
            if ("POST".equalsIgnoreCase(method) && body != null) {
                if (contentType != null && !contentType.isEmpty()) req.append("Content-Type: ").append(contentType).append("\r\n");
                req.append("Content-Length: ").append(body.length).append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");

            OutputStream os = ssl.getOutputStream();
            os.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if ("POST".equalsIgnoreCase(method) && body != null && body.length > 0) os.write(body);
            os.flush();

            InputStream is = ssl.getInputStream();
            ByteArrayOutputStream rawAll = new ByteArrayOutputStream(16384);
            byte[] buf = new byte[16384];
            int rd;
            while ((rd = is.read(buf)) > 0) {
                if (rawAll.size() + rd > 8 * 1024 * 1024) break;
                rawAll.write(buf, 0, rd);
            }
            byte[] full = rawAll.toByteArray();

            int sep = indexOfHeaderEnd(full);
            if (sep < 0) return new HttpResp(-1, new byte[0], "");
            String hdrStr = new String(full, 0, sep, StandardCharsets.ISO_8859_1);
            String[] lines = hdrStr.split("\r\n");
            int code = -1;
            if (lines.length > 0) {
                String[] ps = lines[0].trim().split(" ");
                if (ps.length >= 2) code = Integer.parseInt(ps[1]);
            }
            String frameHash = "";
            boolean chunked = false;
            for (int i = 1; i < lines.length; i++) {
                String ln = lines[i];
                int col = ln.indexOf(':');
                if (col <= 0) continue;
                String k = ln.substring(0, col).trim().toLowerCase(Locale.US);
                String v = ln.substring(col + 1).trim();
                if ("x-frame-hash".equals(k)) frameHash = v;
                else if ("transfer-encoding".equals(k) && v.toLowerCase(Locale.US).contains("chunked")) chunked = true;
            }
            int bodyOff = sep + 4;
            int bodyLen = Math.max(0, full.length - bodyOff);
            byte[] respBody;
            if (chunked) {
                respBody = decodeChunked(full, bodyOff, bodyLen);
            } else {
                respBody = new byte[bodyLen];
                System.arraycopy(full, bodyOff, respBody, 0, bodyLen);
            }
            return new HttpResp(code, respBody, frameHash);
        } catch (Exception ignored) {
            return new HttpResp(-1, new byte[0], "");
        } finally {
            if (ssl != null) try { ssl.close(); } catch (Exception ignored) {}
        }
    }

    private static int indexOfHeaderEnd(byte[] b) {
        for (int i = 0; i + 3 < b.length; i++) {
            if (b[i] == '\r' && b[i + 1] == '\n' && b[i + 2] == '\r' && b[i + 3] == '\n') return i;
        }
        return -1;
    }

    private static byte[] decodeChunked(byte[] src, int off, int len) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(len);
        int i = off, end = off + len;
        while (i < end) {
            int crlf = -1;
            for (int j = i; j + 1 < end; j++) {
                if (src[j] == '\r' && src[j + 1] == '\n') { crlf = j; break; }
            }
            if (crlf < 0) break;
            String hex = new String(src, i, crlf - i, StandardCharsets.US_ASCII).trim();
            int semi = hex.indexOf(';');
            if (semi >= 0) hex = hex.substring(0, semi).trim();
            int sz;
            try { sz = Integer.parseInt(hex, 16); } catch (Exception e) { break; }
            i = crlf + 2;
            if (sz <= 0 || i + sz > end) break;
            out.write(src, i, sz);
            i += sz + 2;
        }
        return out.toByteArray();
    }

    public static int postWithDnsFallback(String fullUrl, String fallbackIp, String token, String contentType, byte[] body, int timeoutMs) {
        HttpResp r = httpRequestWithDnsFallback("POST", fullUrl, fallbackIp, token, contentType, body, timeoutMs, timeoutMs);
        return r.code;
    }

    public static Endpoint decryptRemoteEndpoint(String b64UrlPayload, String token) {
        try {
            byte[] key = deriveKey(token);
            if (key == null || b64UrlPayload == null || b64UrlPayload.isEmpty()) return null;
            byte[] raw = Base64.decode(b64UrlPayload.trim(), Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            if (raw == null || raw.length < 12 + 16 + 2) return null;
            byte[] iv = new byte[12];
            System.arraycopy(raw, 0, iv, 0, 12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] plain = c.doFinal(raw, 12, raw.length - 12);
            JSONObject obj = new JSONObject(new String(plain, StandardCharsets.UTF_8));
            String u = obj.optString("u", "").trim();
            String ip = obj.optString("ip", "").trim();
            if (u.startsWith("https://")) return new Endpoint(u, ip);
        } catch (Exception ignored) {}
        return null;
    }

    // Channel 1 (Primary): HTTPS port 443 KV store (textdb.dev — ~170ms from Egypt!)
    private static Endpoint pollTextDb(String topic, String token) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(TEXTDB_BASE + topic);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
            conn.setRequestProperty("User-Agent", "TalqaPhone/1.7");
            if (conn.getResponseCode() != 200) return null;
            InputStream is = conn.getInputStream();
            String payload = new String(readAll(is), StandardCharsets.UTF_8).trim();
            try { is.close(); } catch (Exception ignored) {}
            if (!payload.isEmpty()) {
                return decryptRemoteEndpoint(payload, token);
            }
        } catch (Exception e) {
            Log.w(TAG, "textdb poll failed: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    // Channel 2 (Backup): Zero-dep MQTT 3.1.1 over TLS Retained Subscribe (broker.hivemq.com:8883)
    private static Endpoint pollMqttRetain(String host, int port, String mqttTopic, String token) {
        SSLSocket sock = null;
        try {
            SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
            sock = (SSLSocket) sf.createSocket();
            try {
                SSLParameters sp = sock.getSSLParameters();
                sp.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(host)));
                if (Build.VERSION.SDK_INT >= 24) sp.setEndpointIdentificationAlgorithm("HTTPS");
                sock.setSSLParameters(sp);
            } catch (Exception ignored) {}
            sock.connect(new InetSocketAddress(host, port), 4500);
            sock.setSoTimeout(4000);
            sock.startHandshake();
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sock.getSession())) {
                throw new java.io.IOException("TLS hostname mismatch");
            }

            OutputStream os = sock.getOutputStream();
            InputStream is = sock.getInputStream();

            String cid = "tq_s_" + Integer.toHexString(new Random().nextInt(0x7fffffff));
            ByteArrayOutputStream connBody = new ByteArrayOutputStream();
            writeMqttStr(connBody, "MQTT");
            connBody.write(new byte[]{4, 2, 0, 20});
            writeMqttStr(connBody, cid);
            writeMqttPkt(os, 0x10, connBody.toByteArray());

            ByteArrayOutputStream subBody = new ByteArrayOutputStream();
            subBody.write(0x00); subBody.write(0x01);
            writeMqttStr(subBody, mqttTopic);
            subBody.write(0x00);

            boolean subSent = false;
            long deadline = System.currentTimeMillis() + 3800L;
            while (System.currentTimeMillis() < deadline) {
                int hdr = is.read();
                if (hdr < 0) break;
                int type = (hdr >> 4) & 0x0F;
                int remLen = 0, mult = 1, b, count = 0;
                do {
                    b = is.read();
                    if (b < 0) return null;
                    remLen += (b & 127) * mult;
                    mult *= 128;
                    count++;
                    if (count > 4) return null;
                } while ((b & 128) != 0);
                if (remLen > 65536) break;
                byte[] body = new byte[remLen];
                int got = 0;
                while (got < remLen) {
                    int r = is.read(body, got, remLen - got);
                    if (r < 0) return null;
                    got += r;
                }
                if (type == 2 && !subSent) {
                    subSent = true;
                    writeMqttPkt(os, 0x82, subBody.toByteArray());
                } else if (type == 3 && remLen > 2) {
                    int qos = (hdr >> 1) & 0x03;
                    int tlen = ((body[0] & 0xff) << 8) | (body[1] & 0xff);
                    int payOff = 2 + tlen + (qos > 0 ? 2 : 0);
                    if (payOff < remLen) {
                        String msg = new String(body, payOff, remLen - payOff, StandardCharsets.UTF_8).trim();
                        Endpoint ep = decryptRemoteEndpoint(msg, token);
                        if (ep != null) return ep;
                    }
                    break;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "MQTT poll failed: " + e.getMessage());
        } finally {
            if (sock != null) try { sock.close(); } catch (Exception ignored) {}
        }
        return null;
    }

    private static void writeMqttStr(ByteArrayOutputStream out, String s) throws Exception {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write((b.length >> 8) & 0xff);
        out.write(b.length & 0xff);
        out.write(b);
    }

    private static void writeMqttPkt(OutputStream os, int firstByte, byte[] body) throws Exception {
        ByteArrayOutputStream pkt = new ByteArrayOutputStream(body.length + 5);
        pkt.write(firstByte);
        int n = body.length;
        do {
            int d = n % 128; n /= 128;
            if (n > 0) d |= 0x80;
            pkt.write(d);
        } while (n > 0);
        pkt.write(body);
        os.write(pkt.toByteArray());
        os.flush();
    }

    // Channel 3 (Legacy fallback): ntfy.sh
    private static Endpoint pollNtfyTopic(String topic, String token) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(NTFY_BASE + topic + "/json?poll=1&since=12h");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("User-Agent", "TalqaPhone/1.7");
            if (conn.getResponseCode() != 200) return null;
            InputStream is = conn.getInputStream();
            String body = new String(readAll(is), StandardCharsets.UTF_8);
            try { is.close(); } catch (Exception ignored) {}
            String[] lines = body.split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                String ln = lines[i].trim();
                if (ln.isEmpty()) continue;
                try {
                    JSONObject ev = new JSONObject(ln);
                    if (!"message".equals(ev.optString("event"))) continue;
                    String msg = ev.optString("message", "");
                    Endpoint ep = decryptRemoteEndpoint(msg, token);
                    if (ep != null) return ep;
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    public static Endpoint discoverLatestEndpoint(String token, boolean forceWakePing) {
        String topic = deriveTopic(token);
        if (topic.isEmpty()) return null;
        // 1. Primary: HTTPS 443 textdb.dev (~170ms, works everywhere in Egypt!)
        Endpoint ep = pollTextDb(topic, token);
        if (ep != null) return ep;
        // 2. Backup: HiveMQ MQTT-TLS Retained (port 8883)
        ep = pollMqttRetain("broker.hivemq.com", 8883, "talqa/v1/" + topic, token);
        if (ep != null) return ep;
        // 3. Legacy fallback: ntfy.sh
        return pollNtfyTopic(topic, token);
    }

    public static String discoverLatestRemoteUrl(String token, boolean forceWakePing) {
        Endpoint ep = discoverLatestEndpoint(token, forceWakePing);
        return ep != null ? ep.url : null;
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int rd;
        while ((rd = is.read(buf)) > 0) {
            if (baos.size() + rd > 8 * 1024 * 1024) break;
            baos.write(buf, 0, rd);
        }
        return baos.toByteArray();
    }
}
