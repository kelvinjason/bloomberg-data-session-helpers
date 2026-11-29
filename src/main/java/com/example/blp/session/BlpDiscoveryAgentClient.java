package com.example.blp.session;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class BlpDiscoveryAgentClient {
    private static final Logger log = LoggerFactory.getLogger(BlpDiscoveryAgentClient.class);
    private static final Pattern MARKDOWN_ROW = Pattern.compile("^\\|(.+)\\|\\s*$");

    private final BlpSessionProperties properties;
    private final BlpSessionClient sessionClient;
    private final HttpClient httpClient;

    public BlpDiscoveryAgentClient(BlpSessionProperties properties, BlpSessionClient sessionClient) {
        this.properties = properties;
        this.sessionClient = sessionClient;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public List<EquityResult> queryEquities(String company) throws Exception {
        return queryEquities(company, 3);
    }

    public List<EquityResult> queryEquities(String company, int maxRows) throws Exception {
        if (company == null || company.isBlank()) {
            return List.of();
        }
        int cappedRows = Math.max(1, maxRows);
        String prompt = "For company " + company.trim()
                + ", reproduce the compact DATA<GO> Discovery Agent \"Equities\" overview table. "
                + "Output exactly: **Equities**, then one Markdown table with columns Security | Description. "
                + "Do not include a FIGI column or any BBG identifier. "
                + "Return only the first " + cappedRows + " Common Stock rows. "
                + "For each row, Description MUST be exactly in the form \"Common Stock — <venue>\" "
                + "(for example, \"Common Stock — London\"). "
                + "Exclude all Depositary Receipts, bonds, derivatives, options, futures, bullets, explanations, "
                + "cross-listed venue lists, and all other sections. "
                + "Stop immediately after the table.";

        String messageId = UUID.randomUUID().toString();
        String payload = "{\"jsonrpc\":\"2.0\",\"method\":\"message/stream\",\"params\":{"
                + "\"message\":{\"kind\":\"message\",\"role\":\"user\",\"messageId\":\"" + messageId + "\","
                + "\"parts\":[{\"kind\":\"text\",\"text\":" + jsonString(prompt) + "}]},"
                + "\"configuration\":{\"acceptedOutputModes\":[\"text/plain\"]}},\"id\":1}";

        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.getAgentUrl()))
                .timeout(Duration.ofSeconds(Math.max(120, properties.getRequestTimeoutSeconds())))
                .header("Accept", "text/event-stream")
                .header("Cache-Control", "no-cache")
                .header("Content-Type", "application/json")
                .header("api-version", "2")
                .header("Referer", properties.getReferer())
                .header("User-Agent", properties.getUserAgent())
                .header("Cookie", sessionClient.getCookieHeader())
                .header("x-chat-session-id", UUID.randomUUID().toString())
                .header("x-query-id", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("BLP Discovery Agent request failed with status "
                    + response.statusCode() + ": " + response.body());
        }

        String markdown = extractText(response.body());
        List<EquityResult> results = parseEquityTable(markdown);
        if (results.size() > cappedRows) {
            results = new ArrayList<>(results.subList(0, cappedRows));
        }
        log.info("BLP Discovery Agent company={} results={}", company, results.size());
        return results;
    }

    private static String extractText(String sseBody) {
        StringBuilder builder = new StringBuilder();
        for (String line : sseBody.split("\\R")) {
            if (!line.startsWith("data: ")) {
                continue;
            }
            String data = line.substring(6).trim();
            if (data.isEmpty() || "[DONE]".equals(data)) {
                continue;
            }
            try {
                String result = extractObjectString(data, "\"result\":");
                if (result == null) {
                    continue;
                }
                String artifact = extractObjectString(result, "\"artifact\":");
                if (artifact == null) {
                    continue;
                }
                int partsIndex = artifact.indexOf("\"parts\"");
                if (partsIndex < 0) {
                    continue;
                }
                Matcher textMatcher = Pattern.compile("\"kind\"\\s*:\\s*\"text\"\\s*,\\s*\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
                        .matcher(artifact.substring(partsIndex));
                while (textMatcher.find()) {
                    builder.append(unescapeJson(textMatcher.group(1)));
                }
            } catch (Exception ignored) {
                // Ignore non-text SSE frames.
            }
        }
        return builder.toString();
    }

    private static String extractObjectString(String source, String key) {
        int keyIndex = source.indexOf(key);
        if (keyIndex < 0) {
            return null;
        }
        int open = source.indexOf('{', keyIndex + key.length());
        if (open < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(open, i + 1);
                }
            }
        }
        return null;
    }

    private static List<EquityResult> parseEquityTable(String markdown) {
        List<EquityResult> results = new ArrayList<>();
        boolean inEquitiesSection = false;
        boolean inTable = false;
        for (String line : markdown.split("\\R")) {
            String trimmed = line.trim();
            String cleanedLine = stripMarkdown(trimmed);
            if (isSectionHeading(cleanedLine, "Equities")) {
                inEquitiesSection = true;
                inTable = false;
                continue;
            }
            if (inEquitiesSection && (isSectionHeading(cleanedLine, "Derivatives")
                    || isSectionHeading(cleanedLine, "Fixed Income")
                    || isSectionHeading(cleanedLine, "Credit Derivatives")
                    || isSectionHeading(cleanedLine, "Cross-Listed Venues"))) {
                break;
            }
            if (!trimmed.startsWith("|")) {
                if (inTable && !results.isEmpty()) {
                    break;
                }
                continue;
            }
            Matcher matcher = MARKDOWN_ROW.matcher(trimmed);
            if (!matcher.find()) {
                continue;
            }
            String[] cells = matcher.group(1).split("\\|");
            for (int i = 0; i < cells.length; i++) {
                cells[i] = stripMarkdown(cells[i]);
            }
            if (cells.length < 2) {
                continue;
            }
            if ("Security".equalsIgnoreCase(cells[0])) {
                inEquitiesSection = true;
                inTable = true;
                continue;
            }
            if (cells[0].matches("^:?-+:?$")) {
                continue;
            }
            if (!inEquitiesSection || !inTable || !cells[0].endsWith(" Equity")) {
                continue;
            }
            if (!isCommonStock(cells[1])) {
                continue;
            }
            results.add(new EquityResult(stripEquitySuffix(cells[0]), cells[1]));
        }
        return results;
    }

    private static boolean isSectionHeading(String value, String heading) {
        return value.equalsIgnoreCase(heading) || value.equalsIgnoreCase("**" + heading + "**");
    }

    private static boolean isCommonStock(String description) {
        String normalized = description == null ? "" : description.toLowerCase();
        return normalized.startsWith("common stock")
                || normalized.contains("— common stock")
                || normalized.contains("- common stock");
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

    private static String stripMarkdown(String value) {
        return value.replaceAll("<[^>]+>", "")
                .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                .replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
                .replaceAll("\\*([^*]+)\\*", "$1")
                .replaceAll("`([^`]+)`", "$1")
                .trim();
    }

    private static String jsonString(String value) {
        return "\"" + value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r") + "\"";
    }

    private static String unescapeJson(String value) {
        return value.replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t");
    }

    public record EquityResult(String security, String description) {
    }
}
