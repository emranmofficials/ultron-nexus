package com.ultron.nexus;

import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Network Auditor & LAN probe inspired by Ultron-main's network_auditor.py & network_scanner.py.
 * Safe, read-only diagnostics only.
 */
public final class NetworkTools {

    private NetworkTools() {}

    public static String auditHost(String rawHost) {
        String host = (rawHost == null ? "" : rawHost).trim()
                .replaceAll("^https?://", "")
                .split("[/:?]")[0];
        if (host.isEmpty() || !host.matches("[a-zA-Z0-9.\\-]+")) {
            return "Invalid hostname.";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("[NETWORK AUDIT] ").append(host).append("\n");
        sb.append("-----------------------------------\n");
        int score = 100;

        try {
            long t0 = System.currentTimeMillis();
            InetAddress addr = InetAddress.getByName(host);
            long dnsMs = System.currentTimeMillis() - t0;
            sb.append("DNS: ").append(addr.getHostAddress()).append(" (").append(dnsMs).append(" ms)\n");

            int[] ports = {80, 443, 22, 21, 53, 8080, 8000};
            String[] names = {"HTTP", "HTTPS", "SSH", "FTP", "DNS", "HTTP-ALT", "OPENULTRON"};
            boolean httpsOpen = false;

            for (int i = 0; i < ports.length; i++) {
                try (Socket s = new Socket()) {
                    long p0 = System.currentTimeMillis();
                    s.connect(new InetSocketAddress(addr, ports[i]), 1400);
                    long rtt = System.currentTimeMillis() - p0;
                    sb.append("Port ").append(ports[i]).append(" (").append(names[i]).append("): OPEN (").append(rtt).append(" ms)\n");
                    if (ports[i] == 443) httpsOpen = true;
                    if (ports[i] == 21) score -= 20;
                    if (ports[i] == 22) score -= 5;
                } catch (Exception ex) {
                    if (ports[i] == 80 || ports[i] == 443 || ports[i] == 22) {
                        sb.append("Port ").append(ports[i]).append(" (").append(names[i]).append("): closed/filtered\n");
                    }
                }
            }

            if (!httpsOpen) {
                score -= 25;
                sb.append("TLS: Port 443 closed — no HTTPS detected\n");
            } else {
                try (SSLSocket tls = (SSLSocket) SSLSocketFactory.getDefault().createSocket()) {
                    tls.connect(new InetSocketAddress(host, 443), 2500);
                    tls.startHandshake();
                    String proto = tls.getSession().getProtocol();
                    sb.append("TLS Protocol: ").append(proto).append("\n");
                    if (proto.contains("1.0") || proto.contains("1.1")) score -= 25;
                    Certificate[] certs = tls.getSession().getPeerCertificates();
                    if (certs != null && certs.length > 0 && certs[0] instanceof X509Certificate) {
                        X509Certificate x = (X509Certificate) certs[0];
                        Date exp = x.getNotAfter();
                        long daysLeft = (exp.getTime() - System.currentTimeMillis()) / (1000L * 60 * 60 * 24);
                        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
                        sb.append("Cert Issuer: ").append(x.getIssuerX500Principal().getName()).append("\n");
                        sb.append("Cert Expires: ").append(df.format(exp)).append(" (").append(daysLeft).append(" days left)\n");
                        if (daysLeft < 0) score -= 40;
                        else if (daysLeft < 14) score -= 15;
                    }
                } catch (Exception ex) {
                    score -= 20;
                    sb.append("TLS Handshake: warning (").append(ex.getMessage()).append(")\n");
                }
            }
        } catch (Exception e) {
            return "[NETWORK AUDIT] " + host + "\nFailed: " + e.getMessage();
        }

        score = Math.max(0, Math.min(100, score));
        sb.append("Security Score: ").append(score).append("/100");
        return sb.toString();
    }

    public static String checkSecurityHeaders(String rawUrl) {
        String u = (rawUrl == null ? "" : rawUrl).trim();
        if (u.isEmpty()) return "Provide a URL or domain.";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(u).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", "UltronNexusAudit/2.0");
            int code = conn.getResponseCode();
            String[] checks = {
                "Strict-Transport-Security",
                "Content-Security-Policy",
                "X-Frame-Options",
                "X-Content-Type-Options",
                "Referrer-Policy",
                "Permissions-Policy"
            };
            StringBuilder sb = new StringBuilder();
            sb.append("[HTTP HEADERS] ").append(u).append("\n");
            sb.append("HTTP Status: ").append(code).append("\n");
            int present = 0;
            for (String h : checks) {
                String v = conn.getHeaderField(h);
                if (v != null && !v.isEmpty()) {
                    present++;
                    String shortV = v.length() > 64 ? v.substring(0, 64) + "..." : v;
                    sb.append("✓ ").append(h).append(": ").append(shortV).append("\n");
                } else {
                    sb.append("✗ ").append(h).append(": missing\n");
                }
            }
            sb.append("Header Coverage: ").append(present).append("/").append(checks.length);
            return sb.toString();
        } catch (Exception e) {
            return "Header check failed: " + e.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String probeLocalGateway(String localIp) {
        if (localIp == null || !localIp.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) {
            return "No active IPv4 LAN address detected (connect to Wi-Fi first).";
        }
        String[] parts = localIp.split("\\.");
        String prefix = parts[0] + "." + parts[1] + "." + parts[2] + ".";
        String gw = prefix + "1";
        StringBuilder sb = new StringBuilder();
        sb.append("[LAN PROBE]\n");
        sb.append("This phone: ").append(localIp).append("\n");
        sb.append("Gateway: ").append(gw).append("\n");
        int[] gwPorts = {80, 443, 53};
        for (int p : gwPorts) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(gw, p), 600);
                sb.append("  ").append(gw).append(":").append(p).append(" OPEN\n");
            } catch (Exception ignored) {}
        }
        sb.append("Local Companion check (").append(localIp).append("):\n");
        int[] localPorts = {8000, 8765, 11434};
        String[] labels = {"OpenUltron", "Ultron-Nexus-Web", "Ollama"};
        boolean any = false;
        for (int i = 0; i < localPorts.length; i++) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", localPorts[i]), 350);
                sb.append("  127.0.0.1:").append(localPorts[i]).append(" (").append(labels[i]).append(") ACTIVE\n");
                any = true;
            } catch (Exception ignored) {}
        }
        if (!any) sb.append("  No local desktop services running on 127.0.0.1.");
        return sb.toString().trim();
    }
}
