package accessgraph.app;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Turns the address a database host shows, postgresql://user:password@host/name, into the settings Java needs.
 * This way the whole address is copied as one secret and nothing in it is retyped.
 */
final class HostedDatabase {
    private HostedDatabase() {}

    static Map<String, String> settings(String address) {
        if (address == null || address.isBlank()) return Map.of();
        URI uri;
        try {
            uri = URI.create(address.strip());
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
        var login = uri.getRawUserInfo() == null ? new String[0] : uri.getRawUserInfo().split(":", 2);
        if (!"postgresql".equals(uri.getScheme()) && !"postgres".equals(uri.getScheme()) || uri.getHost() == null
                || login.length != 2 || uri.getRawPath().length() < 2) throw invalid();
        // Neon offers a pooled address first. Migrations need the direct one, which is the same without "-pooler".
        var host = uri.getHost().replaceFirst("-pooler(?=\\.)", "");
        // Always checks the server's certificate, whatever the address says. The default factory would look for a file.
        return Map.of("spring.datasource.url", "jdbc:postgresql://" + host + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + uri.getRawPath()
                        + "?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory",
                "spring.datasource.username", decode(login[0]), "spring.datasource.password", decode(login[1]));
    }

    private static String decode(String text) { return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8); }

    /** Never includes the address, which holds the password and would end up in the log. */
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("DATABASE_URL must look like postgresql://user:password@host/name");
    }
}
