package accessgraph.app;

import java.util.UUID;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import accessgraph.company.CompanyStore;
import accessgraph.company.SampleCompany;

@SpringBootApplication(scanBasePackages = "accessgraph")
public class AccessGraphApplication {
    public static void main(String[] args) {
        SpringApplication.run(AccessGraphApplication.class, args);
    }

    /** Saves the sample company on first use, then prints decisions made from the stored copy. */
    @Bean
    @Profile("!test")
    ApplicationRunner demonstrate(CompanyStore store) {
        return args -> {
            if (store.simulations().isEmpty()) store.create(UUID.randomUUID(), SampleCompany.create());
            var simulation = store.simulations().getFirst();
            System.out.println("\nCompany loaded from PostgreSQL, simulation " + simulation);
            SampleCompany.print(store.load(simulation, SampleCompany.defaultRules()));
        };
    }
}
