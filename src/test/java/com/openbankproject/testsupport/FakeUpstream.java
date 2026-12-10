package com.openbankproject.testsupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A stand-in for the services Hola talks to (identity providers, OBP-API), served over real HTTP on a
 * local port so that the application's own HTTP client, with its interceptors, is exercised. Each
 * route answers a fixed reply or computes one; every request is recorded with its headers and body.
 * A request no route matches is answered 404.
 */
public final class FakeUpstream implements AutoCloseable {

    /** One recorded request. Header names are kept in lower case. */
    public static final class Call {
        public final String method;
        public final String path;
        public final String query;
        public final String body;
        private final Map<String, List<String>> headers;

        Call(String method, String path, String query, String body, Map<String, List<String>> headers) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.body = body;
            this.headers = headers;
        }

        public String header(String name) {
            List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
            return values == null || values.isEmpty() ? null : values.get(0);
        }

        public Map<String, List<String>> headers() {
            return Collections.unmodifiableMap(headers);
        }

        /** A value of an application/x-www-form-urlencoded body. */
        public String formValue(String name) {
            for (String pair : body.split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length == 2 && parts[0].equals(name)) {
                    try {
                        return URLDecoder.decode(parts[1], "UTF-8");
                    } catch (IOException impossible) {
                        throw new IllegalStateException(impossible);
                    }
                }
            }
            return null;
        }

        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    /** What a route answers. */
    public static final class Reply {
        final int status;
        final String body;
        final Map<String, String> headers = new LinkedHashMap<>();

        public Reply(int status, String body) {
            this.status = status;
            this.body = body;
        }

        public Reply header(String name, String value) {
            headers.put(name, value);
            return this;
        }
    }

    private final HttpServer server;
    private final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Function<Call, Reply>> routes = new ConcurrentHashMap<>();

    private FakeUpstream(HttpServer server) {
        this.server = server;
    }

    public static FakeUpstream start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            FakeUpstream fake = new FakeUpstream(server);
            server.createContext("/", fake::handle);
            server.start();
            return fake;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Answers METHOD path with the status and JSON body. */
    public FakeUpstream on(String method, String path, int status, String json) {
        return on(method, path, call -> new Reply(status, json));
    }

    public FakeUpstream on(String method, String path, Function<Call, Reply> handler) {
        routes.put(method + " " + path, handler);
        return this;
    }

    public List<Call> calls() {
        synchronized (calls) {
            return new ArrayList<>(calls);
        }
    }

    public List<Call> callsTo(String method, String path) {
        return calls().stream().filter(c -> c.method.equals(method) && c.path.equals(path)).collect(Collectors.toList());
    }

    /** The one request made to METHOD path; fails when there were none or several. */
    public Call onlyCallTo(String method, String path) {
        List<Call> matching = callsTo(method, path);
        if (matching.size() != 1) {
            throw new AssertionError("expected exactly one " + method + " " + path + " but got " + matching.size()
                    + "; all calls: " + calls());
        }
        return matching.get(0);
    }

    public void clearCalls() {
        calls.clear();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT), new ArrayList<>(values)));
        Call call = new Call(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                exchange.getRequestURI().getRawQuery(), read(exchange.getRequestBody()), headers);
        calls.add(call);
        Function<Call, Reply> route = routes.get(call.method + " " + call.path);
        Reply reply = route == null ? new Reply(404, "{}") : route.apply(call);
        byte[] bytes = reply.body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        reply.headers.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        exchange.sendResponseHeaders(reply.status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = in.read(buffer)) > 0; ) {
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
