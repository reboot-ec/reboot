package com.reboot.common.web;

import org.slf4j.MDC;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** One configured origin per client. Credentials belong to a single GET. */
public final class BearerClient {
    private final RestClient client;
    private final URI origin;

    public BearerClient(String value, boolean allowLocalDockerHttp, String dockerOrigin,
                        int connectMillis, int readMillis) {
        if (connectMillis <= 0 || readMillis <= 0) {
            throw new IllegalArgumentException("Timeouts must be positive.");
        }
        if (value.isBlank()) {
            origin = null;
            client = null;
            return;
        }
        origin = URI.create(value);
        boolean loopback = "localhost".equals(origin.getHost()) || "127.0.0.1".equals(origin.getHost());
        boolean localDocker = allowLocalDockerHttp && dockerOrigin.equals(value);
        if (origin.getHost() == null || origin.getUserInfo() != null || origin.getQuery() != null
                || origin.getFragment() != null || !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))
                || !("https".equals(origin.getScheme()) || ((loopback || localDocker) && "http".equals(origin.getScheme())))) {
            throw new IllegalArgumentException("Service URL must use HTTPS or an authorized local HTTP origin.");
        }

        var requests = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        requests.setConnectTimeout(connectMillis);
        requests.setReadTimeout(readMillis);
        client = RestClient.builder().requestFactory(requests).build();
    }

    public <T> T get(String path, String token, Class<T> type,
                     IntFunction<? extends RuntimeException> rejection,
                     Supplier<? extends RuntimeException> unavailable) {
        if (client == null) {
            throw unavailable.get();
        }
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("#")) {
            throw new IllegalArgumentException("Expected a service path.");
        }
        URI target = origin.resolve(path);
        if (!origin.getScheme().equals(target.getScheme()) || !origin.getRawAuthority().equals(target.getRawAuthority())) {
            throw new IllegalArgumentException("Unexpected destination.");
        }
        try {
            T body = client.get().uri(target).headers(headers -> {
                headers.setBearerAuth(token);
                String requestId = MDC.get("requestId");
                if (requestId != null) {
                    headers.set("X-Request-Id", requestId);
                }
            }).retrieve().onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                throw rejection.apply(response.getStatusCode().value());
            }).body(type);
            if (body == null) {
                throw unavailable.get();
            }
            return body;
        } catch (RestClientException failure) {
            throw unavailable.get();
        }
    }
}
