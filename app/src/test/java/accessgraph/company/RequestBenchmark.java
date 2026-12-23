package accessgraph.company;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import accessgraph.AuthorizationEngine.Mode;
import accessgraph.app.AccessGraphApplication;

/**
 * Measures a whole request to a running server with its database, and the parts it consists of. The policies go straight
 * into the database, because the site itself allows only 60. See docs/measurements.md.
 */
public final class RequestBenchmark {
    private static final int WARMUP = 400, SAMPLES = 400;

    public static void main(String[] args) throws Exception {
        try (var context = new SpringApplicationBuilder(AccessGraphApplication.class).profiles("test")
                .properties("server.port=0", "spring.main.banner-mode=off", "logging.level.root=warn").run()) {
            var store = context.getBean(CompanyStore.class);
            var address = "http://localhost:" + context.getEnvironment().getProperty("local.server.port") + "/api/simulations/";
            var http = HttpClient.newHttpClient();
            System.out.println("policies,part,mode,median_us,p95_us");
            for (int count : new int[] {10, 100, 1000}) {
                var id = UUID.randomUUID();
                // The case where Standard saves the most, so a difference between the modes shows if there is any.
                var company = SyntheticPolicies.company(count, SyntheticPolicies.Case.FIRST);
                store.create(id, company);
                try {
                    var names = new ArrayList<String>();
                    var parts = new ArrayList<Callable<?>>();
                    for (var mode : Mode.values()) {
                        var request = HttpRequest.newBuilder(URI.create(address + id + "/decisions")).header("View-As", "sally").header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"employee\":\"sally\",\"action\":\"read\",\"resource\":\"api\",\"mode\":\"" + mode.name().toLowerCase() + "\"}")).build();
                        names.add("request," + mode);
                        parts.add(() -> {
                            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                            if (response.statusCode() != 200 || !response.body().contains("PERMIT")) throw new IllegalStateException(response.body());
                            return response;
                        });
                        names.add("decision," + mode);
                        parts.add(() -> company.decide(SyntheticPolicies.request(), mode));
                    }
                    names.add("load,-");
                    parts.add(() -> store.load(id));
                    var times = parts.stream().map(p -> new ArrayList<Long>()).toList();
                    // Takes turns, so that anything else the computer does affects every part alike.
                    for (int i = 0; i < (WARMUP + SAMPLES) / (count == 1000 ? 2 : 1); i++) for (int p = 0; p < parts.size(); p++) {
                        long start = System.nanoTime();
                        parts.get(p).call();
                        long time = System.nanoTime() - start;
                        if (i >= WARMUP / (count == 1000 ? 2 : 1)) times.get(p).add(time);
                    }
                    for (int p = 0; p < parts.size(); p++) System.out.printf("%d,%s,%.1f,%.1f%n", count, names.get(p), at(times.get(p), 0.5), at(times.get(p), 0.95));
                } finally {
                    store.delete(id);
                }
            }
        }
    }

    private static double at(List<Long> times, double part) {
        Collections.sort(times);
        return times.get((int) Math.ceil(part * times.size()) - 1) / 1000.0;
    }
}
