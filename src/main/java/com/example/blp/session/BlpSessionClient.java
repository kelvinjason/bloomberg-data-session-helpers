package com.example.blp.session;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class BlpSessionClient {
    private static final Logger log = LoggerFactory.getLogger(BlpSessionClient.class);

    private final BlpSessionProperties properties;
    private final HttpClient httpClient;
    private final Map<String, String> cookies = new LinkedHashMap<>();

    public BlpSessionClient(BlpSessionProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public synchronized boolean refresh() {
        try {
            loadCookiesIfChanged();
            String before = cookies.getOrDefault("node-session", "");
            HttpResponse<String> refresh = get(properties.getRefreshUrl(), "refresh");
            HttpResponse<String> verify = get(properties.getVerifyUrl(), "verify");
            String after = cookies.getOrDefault("node-session", "");
            if (!fingerprint(before).equals(fingerprint(after))) {
                saveCookies();
                log.info("BLP session cookie rotated {} -> {}", fingerprint(before), fingerprint(after));
            }
            if (isLoggedIn(refresh) || isLoggedIn(verify)) {
                log.info("BLP session OK");
                return true;
            }
            log.warn("BLP session not logged in: refreshStatus={}, verifyStatus={}",
                    refresh.statusCode(), verify.statusCode());
            return false;
        } catch (Exception error) {
            log.error("BLP session refresh failed", error);
            return false;
        }
    }

    public synchronized String getCookieHeader() {
        try {
            loadCookiesIfChanged();
        } catch (IOException error) {
            log.error("Unable to load BLP cookies", error);
        }
        return cookieHeader();
    }

    private HttpResponse<String> get(String url, String label) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(properties.getRequestTimeoutSeconds()))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("api-version", "2")
                .header("Referer", properties.getReferer())
                .header("User-Agent", properties.getUserAgent())
                .header("Cookie", cookieHeader())
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        captureSetCookies(response);
        if (log.isDebugEnabled()) {
            log.debug("BLP {} status={} body={}", label, response.statusCode(), redact(response.body()));
        } else {
            log.info("BLP {} status={} {}", label, response.statusCode(), summary(response.body()));
        }
        return response;
    }

    private void loadCookiesIfChanged() throws IOException {
        Path cookieFile = requireCookieFile();
        String raw = new String(Files.readAllBytes(cookieFile), StandardCharsets.UTF_8).trim();
        if (raw.toLowerCase(Locale.ROOT).startsWith("cookie:")) {
            raw = raw.substring(raw.indexOf(':') + 1).trim();
        }
        Map<String, String> parsed = new LinkedHashMap<>();
        for (String part : raw.split(";")) {
            String entry = part.trim();
            if (entry.isEmpty()) {
                continue;
            }
            int separator = entry.indexOf('=');
            if (separator <= 0) {
                throw new IOException("Invalid cookie entry: " + entry);
            }
            parsed.put(entry.substring(0, separator).trim(), entry.substring(separator + 1).trim());
        }
        if (!parsed.containsKey("node-session")) {
            throw new IOException("Cookie file must contain node-session");
        }
        cookies.clear();
        cookies.putAll(parsed);
    }

    private Path requireCookieFile() throws IOException {
        Path cookieFile = properties.getCookieFile();
        if (cookieFile == null) {
            throw new IOException("blp.session.cookie-file is not configured");
        }
        return cookieFile;
    }

    private String cookieHeader() {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            parts.add(entry.getKey() + "=" + entry.getValue());
        }
        return String.join("; ", parts);
    }

    private void captureSetCookies(HttpResponse<String> response) {
        for (String value : response.headers().allValues("Set-Cookie")) {
            String pair = value.split(";", 2)[0].trim();
            int separator = pair.indexOf('=');
            if (separator > 0) {
                cookies.put(pair.substring(0, separator).trim(), pair.substring(separator + 1).trim());
            }
        }
    }

    private void saveCookies() throws IOException {
        Path cookieFile = requireCookieFile();
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            parts.add(entry.getKey() + "=" + entry.getValue());
        }
        Files.writeString(cookieFile, String.join("; ", parts) + "\n", StandardCharsets.UTF_8);
        try {
            Set<PosixFilePermission> ownerOnly = Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(cookieFile, ownerOnly);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem.
        }
    }

    private static boolean isLoggedIn(HttpResponse<String> response) {
        String body = response.body();
        return body != null && body.contains("\"isLoggedIn\":true");
    }

    private static String summary(String body) {
        if (body == null) {
            return "body=empty";
        }
        String normalized = body.replaceAll("\\s+", " ").trim();
        List<String> fields = new ArrayList<>();
        appendBoolean(normalized, "isLoggedIn", fields);
        appendBoolean(normalized, "siteAccess", fields);
        return fields.isEmpty() ? "body=" + normalized.substring(0, Math.min(120, normalized.length())) : String.join(" ", fields);
    }

    private static void appendBoolean(String body, String key, List<String> fields) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\"" + key + "\"\\s*:\\s*(true|false)")
                .matcher(body);
        if (matcher.find()) {
            fields.add(key + "=" + matcher.group(1));
        }
    }

    private static String redact(String body) {
        if (body == null) {
            return "";
        }
        return body.replaceAll("\"email\"\\s*:\\s*\"[^\"]*\"", "\"email\":\"[redacted]\"")
                .replaceAll("\"emailHash\"\\s*:\\s*\"[^\"]*\"", "\"emailHash\":\"[redacted]\"");
    }

    private static String fingerprint(String value) {
        if (value == null) {
            return "empty";
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                builder.append(String.format("%02x", hash[i]));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException error) {
            return "hash-error";
        }
    }
}
