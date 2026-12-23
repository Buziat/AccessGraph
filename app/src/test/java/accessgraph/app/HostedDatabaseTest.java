package accessgraph.app;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostedDatabaseTest {
    @Test
    void theCopiedAddressBecomesSettings() {
        assertEquals(Map.of("spring.datasource.url", "jdbc:postgresql://ep-cool-1.us-east-1.aws.neon.tech/neondb?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory",
                        "spring.datasource.username", "owner", "spring.datasource.password", "a+b:c/d"),
                HostedDatabase.settings(" postgresql://owner:a+b:c%2Fd@ep-cool-1-pooler.us-east-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require\n"));
        assertTrue(HostedDatabase.settings("postgres://u:p@host:5433/db").get("spring.datasource.url").startsWith("jdbc:postgresql://host:5433/db?"));
        assertEquals(Map.of(), HostedDatabase.settings(null));
        assertEquals(Map.of(), HostedDatabase.settings(""));
    }

    @Test
    void aMistakeNeverPrintsThePassword() {
        for (var address : List.of("psql 'postgresql://u:secret@host/db'", "postgresql://u:secret@/db", "postgresql://secret@host/db", "postgresql://u:secret@host", "mysql://u:secret@host/db")) {
            var error = assertThrows(IllegalArgumentException.class, () -> HostedDatabase.settings(address));
            assertTrue(!error.toString().contains("secret") && error.getCause() == null, error.toString());
        }
    }
}
