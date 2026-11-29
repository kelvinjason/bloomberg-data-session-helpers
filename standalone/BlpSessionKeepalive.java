import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public class BlpSessionKeepalive {
    private static final String BASE_URL = "https://data.blpprofessional.com";
    private static final String REFRESH_URL = BASE_URL + "/eapweb/authState/refresh/";
    private static final String VERIFY_URL = BASE_URL + "/eapweb/authState/";
    private static final String REFERER = BASE_URL + "/discover/securities";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/158.0.0.0 Safari/537.36";
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    private final Path cookieFile;
    private final int intervalSeconds;
    private final boolean once;
    private final HttpClient client;
    private final Map<String, String> cookies = new LinkedHashMap<>();

    private BlpSessionKeepalive(Path cookieFile, int intervalSeconds, boolean once) throws IOException {
        this.cookieFile = cookieFile;
        this.intervalSeconds = intervalSeconds;
        this.once = once;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        loadCookies();
    }

    public static void main(String[] args) throws Exception {
        Path defaultCookieFile = Paths.get("blp_session_cookie.txt");
        Path cookieFile = defaultCookieFile;
        int intervalSeconds = 1800;
        boolean once = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--cookie-file".equals(arg) && i + 1 < args.length) {
                cookieFile = Paths.get(args[++i]);
            } else if ("--interval".equals(arg) && i + 1 < args.length) {
                intervalSeconds = Integer.parseInt(args[++i]);
            } else if ("--once".equals(arg)) {
                once = true;
            } else if ("--help".equals(arg) || "-h".equals(arg)) {
                printUsage();
                return;
            } else {
                System.err.println("Unknown argument: " + arg);
                printUsage();
                return;
            }
        }

        BlpSessionKeepalive app = new BlpSessionKeepalive(cookieFile, intervalSeconds, once);
        app.run();
    }

    private static void printUsage() {
        System.out.println("Usage: java BlpSessionKeepalive "
                + "[--cookie-file blp_session_cookie.txt] [--interval 1800] [--once]");
    }

    private void loadCookies() throws IOException {
        String raw = new String(Files.readAllBytes(cookieFile), StandardCharsets.UTF_8).trim();
        if (raw.toLowerCase(Locale.ROOT).startsWith("cookie:")) {
            raw = raw.substring(raw.indexOf(':') + 1).trim();
        }
        cookies.clear();
        for (String part : raw.split(";")) {
            String entry = part.trim();
            if (entry.isEmpty()) {
                continue;
            }
            int separator = entry.indexOf('=');
            if (separator <= 0) {
                throw new IOException("Invalid cookie entry: " + entry);
            }
            cookies.put(entry.substring(0, separator).trim(), entry.substring(separator + 1).trim());
        }
        if (!cookies.containsKey("node-session")) {
            throw new IOException("Cookie file must contain node-session");
        }
    }

    private void run() throws Exception {
        log("START interval=" + intervalSeconds + "s cookieFile=" + cookieFile.getFileName()
                + " cookieFp=" + fingerprint(cookies.get("node-session")));

        int consecutiveFailures = 0;
        while (true) {
            String before = cookies.getOrDefault("node-session", "");
            try {
                HttpResponse<String> refresh = probe(REFRESH_URL, "REFRESH");
                HttpResponse<String> verify = probe(VERIFY_URL, "VERIFY");
                String after = cookies.getOrDefault("node-session", "");
                if (!fingerprint(before).equals(fingerprint(after))) {
                    log("COOKIE_ROTATED " + fingerprint(before) + "->" + fingerprint(after));
                    saveCookies();
                }
                if (isLoggedIn(refresh) || isLoggedIn(verify)) {
                    consecutiveFailures = 0;
                    log("SESSION_OK");
                } else {
                    consecutiveFailures++;
                    log("SESSION_NOT_LOGGED_IN consecutive=" + consecutiveFailures);
                }
            } catch (Exception error) {
                consecutiveFailures++;
                log("ERROR " + error.getClass().getSimpleName() + ": " + error.getMessage());
            }

            if (once) {
                return;
            }
            log("NEXT in " + intervalSeconds + "s");
            Thread.sleep(intervalSeconds * 1000L);
        }
    }

    private HttpResponse<String> probe(String url, String label) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("api-version", "2")
                .header("Referer", REFERER)
                .header("User-Agent", USER_AGENT)
                .header("Cookie", cookieHeader())
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        captureSetCookies(response);
        log(label + " status=" + response.statusCode() + " " + jsonSummary(response.body())
                + " setCookies=" + String.join(",", response.headers().allValues("Set-Cookie"))
                        .replaceAll("=([^;,]+)", "=[redacted]"));
        return response;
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
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            parts.add(entry.getKey() + "=" + entry.getValue());
        }
        Files.write(cookieFile, (String.join("; ", parts) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isLoggedIn(HttpResponse<String> response) {
        String body = response.body();
        return body != null && body.contains("\"isLoggedIn\":true");
    }

    private static String jsonSummary(String body) {
        if (body == null) {
            return "json=empty";
        }
        String normalized = body.replaceAll("\\s+", " ").trim();
        List<String> fields = new ArrayList<>();
        appendBoolean(normalized, "isLoggedIn", fields);
        appendBoolean(normalized, "siteAccess", fields);
        if (fields.isEmpty()) {
            return "json=unparseable";
        }
        return String.join(" ", fields);
    }

    private static void appendBoolean(String body, String key, List<String> fields) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\"" + key + "\"\\s*:\\s*(true|false)")
                .matcher(body);
        if (matcher.find()) {
            fields.add(key + "=" + matcher.group(1));
        }
    }

    private static String fingerprint(String value) {
        if (value == null) {
            return "empty";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                builder.append(String.format("%02x", hash[i]));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException error) {
            return "hash-error";
        }
    }

    private static void log(String message) {
        System.out.println("[" + java.time.ZonedDateTime.now().format(TIMESTAMP) + "] " + message);
        System.out.flush();
    }
}
