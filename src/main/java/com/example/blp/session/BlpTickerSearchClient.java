package com.example.blp.session;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class BlpTickerSearchClient {
    private static final Logger log = LoggerFactory.getLogger(BlpTickerSearchClient.class);
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern BOOLEAN_FIELD = Pattern.compile("\"%s\"\\s*:\\s*(true|false)");

    private final BlpSessionProperties properties;
    private final HttpClient httpClient;
    private final BlpSessionClient sessionClient;
    private volatile String cachedContextHandle;

    public BlpTickerSearchClient(BlpSessionProperties properties, BlpSessionClient sessionClient) {
        this.properties = properties;
        this.sessionClient = sessionClient;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public List<SecuritySuggestion> search(String contextHandle, String query) throws Exception {
        return search(contextHandle, query, 10);
    }

    public List<SecuritySuggestion> searchEquity(String contextHandle, String query) throws Exception {
        return searchEquity(contextHandle, query, 10);
    }

    public List<SecuritySuggestion> searchEquity(String contextHandle, String query, int maxResults) throws Exception {
        List<SecuritySuggestion> all = search(contextHandle, query, maxResults);
        List<SecuritySuggestion> equities = new ArrayList<>();
        for (SecuritySuggestion suggestion : all) {
            if (suggestion.isEquity()) {
                equities.add(suggestion);
            }
        }
        return equities;
    }

    public List<SecuritySuggestion> search(String contextHandle, String query, int maxResults) throws Exception {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String handle = contextHandle == null || contextHandle.isBlank()
                ? getContextHandle()
                : contextHandle;
        if (handle == null || handle.isBlank()) {
            throw new IllegalStateException("BLP autocomplete contextHandle is unavailable");
        }
        int cappedResults = Math.max(1, Math.min(10, maxResults));
        String url = properties.getSuggestionsUrl()
                + "?context=" + encode(handle)
                + "&q=" + encode(query)
                + "&maxResults=" + cappedResults
                + "&tv=v2";

        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(properties.getRequestTimeoutSeconds()))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("api-version", "2")
                .header("Referer", properties.getReferer())
                .header("User-Agent", properties.getUserAgent())
                .header("Cookie", sessionClient.getCookieHeader())
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            if (contextHandle == null || contextHandle.isBlank()) {
                cachedContextHandle = null;
            }
            throw new IOException("BLP suggestion request failed with status " + response.statusCode()
                    + ": " + response.body());
        }
        log.info("BLP ticker search q={} status={} count={}", query, response.statusCode(),
                countResults(response.body()));
        return parseSuggestions(response.body());
    }

    public String createContext(String requestBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.getContextUrl()))
                .timeout(Duration.ofSeconds(properties.getRequestTimeoutSeconds()))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("api-version", "2")
                .header("Referer", properties.getReferer())
                .header("User-Agent", properties.getUserAgent())
                .header("Cookie", sessionClient.getCookieHeader())
                .POST(HttpRequest.BodyPublishers.ofString(
                        requestBody == null ? "{\"maxResults\":10,\"filters\":[\"1\"]}" : requestBody,
                        StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("BLP context request failed with status " + response.statusCode()
                    + ": " + response.body());
        }
        String contextHandle = firstString(response.body(), "contextHandle");
        if (!contextHandle.isBlank()) {
            cachedContextHandle = contextHandle;
        }
        return contextHandle;
    }

    public synchronized String getContextHandle() throws Exception {
        if (cachedContextHandle != null && !cachedContextHandle.isBlank()) {
            return cachedContextHandle;
        }
        cachedContextHandle = createContext(null);
        return cachedContextHandle;
    }

    private static int countResults(String body) {
        int index = body.indexOf("\"results\"");
        if (index < 0) {
            return 0;
        }
        int count = 0;
        int from = index;
        while ((from = body.indexOf("\"figi\"", from)) >= 0) {
            count++;
            from += 6;
        }
        return count;
    }

    private static List<SecuritySuggestion> parseSuggestions(String body) {
        List<SecuritySuggestion> results = new ArrayList<>();
        int resultsIndex = body.indexOf("\"results\"");
        if (resultsIndex < 0) {
            return results;
        }
        Matcher objectMatcher = Pattern.compile("\\{[^}]*\"figi\"[^}]*}").matcher(body.substring(resultsIndex));
        while (objectMatcher.find()) {
            String object = objectMatcher.group();
            results.add(SecuritySuggestion.builder()
                    .identifier(stripEquitySuffix(firstString(object, "identifier")))
                    .parsekeyable(firstString(object, "acParsekeyable"))
                    .description(firstString(object, "description"))
                    .assetClass(firstString(object, "assetClass"))
                    .subAssetClass(firstString(object, "subAssetClass"))
                    .hasOptions(firstBoolean(object, "hasOptions"))
                    .hasFutures(firstBoolean(object, "hasFutures"))
                    .clientFacingId(firstString(object, "clientFacingId"))
                    .clientFacingIdType(firstString(object, "clientFacingIdType"))
                    .resultId(firstInt(object, "resultId"))
                    .build());
        }
        return results;
    }

    private static String firstString(String body, String field) {
        Matcher matcher = Pattern.compile(String.format(STRING_FIELD.pattern(), field)).matcher(body);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String stripEquitySuffix(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.endsWith(" Equity")) {
            return trimmed.substring(0, trimmed.length() - " Equity".length()).trim();
        }
        return trimmed;
    }

    private static boolean firstBoolean(String body, String field) {
        Matcher matcher = Pattern.compile(String.format(BOOLEAN_FIELD.pattern(), field)).matcher(body);
        return matcher.find() && Boolean.parseBoolean(matcher.group(1));
    }

    private static int firstInt(String body, String field) {
        Matcher matcher = Pattern.compile("\\\"" + field + "\\\"\\s*:\\s*(\\d+)").matcher(body);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public static final class SecuritySuggestion {
        private final String identifier;
        private final String parsekeyable;
        private final String description;
        private final String assetClass;
        private final String subAssetClass;
        private final boolean hasOptions;
        private final boolean hasFutures;
        private final String clientFacingId;
        private final String clientFacingIdType;
        private final int resultId;

        private SecuritySuggestion(Builder builder) {
            this.identifier = builder.identifier;
            this.parsekeyable = builder.parsekeyable;
            this.description = builder.description;
            this.assetClass = builder.assetClass;
            this.subAssetClass = builder.subAssetClass;
            this.hasOptions = builder.hasOptions;
            this.hasFutures = builder.hasFutures;
            this.clientFacingId = builder.clientFacingId;
            this.clientFacingIdType = builder.clientFacingIdType;
            this.resultId = builder.resultId;
        }

        public static Builder builder() {
            return new Builder();
        }

        public String getIdentifier() { return identifier; }
        public String getParsekeyable() { return parsekeyable; }
        public String getDescription() { return description; }
        public boolean isHasOptions() { return hasOptions; }
        public boolean isHasFutures() { return hasFutures; }
        public String getClientFacingId() { return clientFacingId; }
        public String getClientFacingIdType() { return clientFacingIdType; }
        public int getResultId() { return resultId; }

        boolean isEquity() {
            return "EQUITY".equalsIgnoreCase(assetClass);
        }

        @Override
        public String toString() {
            return "SecuritySuggestion{identifier='" + identifier + "', description='" + description + "'}";
        }

        public static final class Builder {
            private String identifier;
            private String parsekeyable;
            private String description;
            private String assetClass;
            private String subAssetClass;
            private boolean hasOptions;
            private boolean hasFutures;
            private String clientFacingId;
            private String clientFacingIdType;
            private int resultId;

            public Builder identifier(String value) { this.identifier = value; return this; }
            public Builder parsekeyable(String value) { this.parsekeyable = value; return this; }
            public Builder description(String value) { this.description = value; return this; }
            public Builder assetClass(String value) { this.assetClass = value; return this; }
            public Builder subAssetClass(String value) { this.subAssetClass = value; return this; }
            public Builder hasOptions(boolean value) { this.hasOptions = value; return this; }
            public Builder hasFutures(boolean value) { this.hasFutures = value; return this; }
            public Builder clientFacingId(String value) { this.clientFacingId = value; return this; }
            public Builder clientFacingIdType(String value) { this.clientFacingIdType = value; return this; }
            public Builder resultId(int value) { this.resultId = value; return this; }
            public SecuritySuggestion build() { return new SecuritySuggestion(this); }
        }
    }
}
