package accessgraph.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "accessgraph")
public class AccessGraphApplication {
    public static void main(String[] args) {
        SpringApplication.run(AccessGraphApplication.class, args);
    }
}
