package com.reboot.device;

import java.net.URI;
import java.util.regex.Pattern;

final class DeviceTestJdbcUrl {

    private static final String JDBC_PREFIX = "jdbc:postgresql://";
    private static final String OPTION = "(?:sslmode|stringtype|allowEncodingChanges|ApplicationName"
            + "|connectTimeout|socketTimeout)=[^&]+";
    private static final Pattern LOCAL_OPTIONS = Pattern.compile(OPTION + "(?:&" + OPTION + ")*");

    private DeviceTestJdbcUrl() {
    }

    static boolean isLocal(String url) {
        if (url == null || !url.startsWith(JDBC_PREFIX)) {
            return false;
        }

        URI endpoint;
        try {
            endpoint = URI.create(url.substring("jdbc:".length()));
        } catch (IllegalArgumentException invalidUri) {
            return false;
        }

        String host = endpoint.getHost();
        String query = endpoint.getRawQuery();
        return ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host))
                && endpoint.getPort() >= 1 && endpoint.getPort() <= 65535
                && "/device_test_db".equals(endpoint.getRawPath())
                && endpoint.getRawUserInfo() == null
                && endpoint.getRawFragment() == null
                && (query == null || LOCAL_OPTIONS.matcher(query).matches());
    }
}
