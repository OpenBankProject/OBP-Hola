package com.openbankproject;

// RequestResponseLogger.java
import org.apache.http.Header;
import org.apache.http.HttpRequest;
import org.apache.http.HttpResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Keeps the session's call log that main.html and index_bg.html show to whoever holds the session.
 *
 * Hola's own credentials travel on the same calls: its client-credentials token in Authorization, its
 * client_secret or client_assertion in the token request, and the tokens the identity provider issues
 * in the response. Those values are replaced with [REDACTED] before an entry is stored; everything
 * else is kept as it was, so the log still shows what was called and what came back.
 */
@Component
public class RequestResponseLogger {
    static final String REDACTED = "[REDACTED]";

    private static final String SECRET_FIELDS = "client_secret|client_assertion|access_token|refresh_token|id_token";
    /** A secret as a form field: client_secret=... up to the next &. */
    private static final Pattern FORM_SECRET = Pattern.compile("(^|&)(" + SECRET_FIELDS + ")=[^&]*");
    /** A secret as a JSON string member: "access_token": "...". */
    private static final Pattern JSON_SECRET = Pattern.compile("\"(" + SECRET_FIELDS + ")\"\\s*:\\s*\"(?:[^\"\\\\]|\\\\.)*\"");
    /** Headers whose value is a credential; the scheme (Bearer, Basic, ...) is kept. */
    private static final Pattern CREDENTIAL_HEADER = Pattern.compile("(?i)authorization|proxy-authorization");

    @Autowired
    private RedisService redisService;

    public StringBuilder saveRequestInfoToRedis(HttpRequest request, String body) {
        StringBuilder logEntry = buildRequestInfo(request, body);
        String key = "log-entry-for-session-id: " + SessionUtils.getSessionId();
        String value = logEntry.toString();
        redisService.saveLogToRedis(key, value);
        return logEntry;
    }

    private StringBuilder buildRequestInfo(HttpRequest request, String body) {
        StringBuilder logEntry = new StringBuilder();
        logEntry.append("============= Request begin ").append(DateTimeUtils.printUtcDateTime()).append(" =============\n")
                .append("=== Session ID: ").append(SessionUtils.getSessionId()).append("\n")
                .append("=== Status Line : ").append(request.getRequestLine()).append("\n")
                .append("=== Headers : ").append(redactHeaders(request.getAllHeaders())).append("\n")
                .append("=== Request body: ").append(redactBody(body)).append("\n")
                .append("============= Request end ").append(DateTimeUtils.printUtcDateTime()).append(" =============\n");
        return logEntry;
    }

    public StringBuilder saveResponseInfoToRedis(HttpResponse response, String body) {
        StringBuilder logEntry = buildResponseInfo(response, body);
        String key = "log-entry-for-session-id: " + SessionUtils.getSessionId();
        String value = logEntry.toString();
        redisService.saveLogToRedis(key, value);
        return logEntry;
    }

    private StringBuilder buildResponseInfo(HttpResponse response, String body) {
        StringBuilder logEntry = new StringBuilder();
        logEntry.append("============= Response begin ").append(DateTimeUtils.printUtcDateTime()).append(" =============\n")
                .append("=== Session ID: ").append(SessionUtils.getSessionId()).append("\n")
                .append("=== Status Line : ").append(response.getStatusLine()).append("\n")
                .append("=== Headers : ").append(redactHeaders(response.getAllHeaders())).append("\n")
                .append("=== Response body: ").append(redactBody(body)).append("\n")
                .append("============= Response end ").append(DateTimeUtils.printUtcDateTime()).append(" =============\n");
        return logEntry;
    }

    /** The headers as "Name: value; ...", with the value of a credential header replaced. */
    public static String redactHeaders(Header[] headers) {
        if (headers == null) {
            return "";
        }
        return Arrays.stream(headers).map(header -> {
            if (!CREDENTIAL_HEADER.matcher(header.getName()).matches()) {
                return header.toString();
            }
            String value = header.getValue() == null ? "" : header.getValue().trim();
            int space = value.indexOf(' ');
            String scheme = space > 0 ? value.substring(0, space) + " " : "";
            return header.getName() + ": " + scheme + REDACTED;
        }).collect(Collectors.joining("; "));
    }

    /** The body with the value of every client secret, client assertion and token replaced. */
    public static String redactBody(String body) {
        if (body == null || body.isEmpty()) {
            return body;
        }
        String replacement = Matcher.quoteReplacement(REDACTED);
        String redacted = FORM_SECRET.matcher(body).replaceAll("$1$2=" + replacement);
        return JSON_SECRET.matcher(redacted).replaceAll("\"$1\":\"" + replacement + "\"");
    }
}
