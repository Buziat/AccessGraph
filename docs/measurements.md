# Measurements

## Step 28: Standard and Explain as policies grow

**Question.** Standard stops checking grants once the answer is certain. Explain checks every policy. What happens to each when a company grows from 10 policies to 1,000?

**Prediction, written down before measuring.** It depends on which policy matches. If an early one does, Standard stays about the same and Explain slows down a lot. If a late one or none does, both slow down a lot.

### The engine alone

Average time for one decision in microseconds, with all data already in memory. The ± is JMH's 99.9% confidence interval.

| What matches | Mode | 10 policies | 100 policies | 1,000 policies |
| --- | --- | --- | --- | --- |
| The first grant | Standard | 0.60 ± 0.01 | 2.1 ± 0.5 | 20 ± 4 |
| | Explain | 2.4 ± 0.03 | 22 ± 0.4 | 231 ± 6 |
| The middle grant | Standard | 1.5 ± 0.02 | 13 ± 0.5 | 124 ± 3 |
| | Explain | 2.6 ± 0.1 | 23 ± 1 | 241 ± 64 |
| The last grant | Standard | 2.5 ± 0.1 | 23 ± 0.3 | 235 ± 15 |
| | Explain | 2.5 ± 0.1 | 23 ± 1 | 227 ± 8 |
| No grant | Standard | 2.6 ± 0.1 | 23 ± 0.5 | 258 ± 40 |
| | Explain | 2.5 ± 0.2 | 23 ± 2 | 254 ± 87 |
| The first grant, but a required rule refuses | Standard | 0.22 ± 0.02 | 1.9 ± 0.6 | 15 ± 1 |
| | Explain | 2.5 ± 0.04 | 23 ± 0.6 | 235 ± 25 |

- **The prediction holds.** With an early match and 1,000 policies, Explain takes about 11 times as long as Standard. With a late match or none, the difference between the modes is smaller than the uncertainty.
- **Standard still grows with an early match.** It is 33 times slower at 1,000 policies than at 10. Every required rule is checked in both modes, and here one policy in ten is required. Standard also records each skipped policy.
- **Being refused is not always slow.** When a required rule refuses, Standard skips every grant and is at its fastest. It is slow when nothing refuses and nothing matches.

### A whole request

Median and 95th percentile in milliseconds for one question to the running server, where the first grant matches. This is the case where Standard saves the most.

| | 10 policies | 100 policies | 1,000 policies |
| --- | --- | --- | --- |
| Request, Standard | 3.8 (4.9) | 5.2 (6.2) | 23.7 (25.1) |
| Request, Explain | 3.8 (4.7) | 5.2 (6.2) | 23.7 (26.2) |
| Of which loading the company | 2.2 (2.8) | 3.6 (4.0) | 17.7 (19.2) |
| Of which the decision, Standard | 0.03 (0.05) | 0.04 (0.06) | 0.13 (0.17) |
| Of which the decision, Explain | 0.04 (0.06) | 0.07 (0.10) | 0.44 (0.51) |

- **The mode makes no visible difference to a request.** At 1,000 policies the decision takes at most 2% of the time.
- **Loading takes about three quarters of it at 1,000 policies.** Every request reads the whole company from the database, turns each policy from JSON into logic and checks it again.

### What follows from it

**Step 28 decision.** Every request keeps loading the company from the database. The alternative was to keep it in memory and reload it after each change. The few milliseconds it would save are not worth the trouble at the site's limit of 60 policies.

The accepted cost is that requests get slower as a company grows. The alternative also carries a risk. If a reload were ever missed, someone could keep access that had been taken away. Measure again before raising the limit.

### How it was measured

- **Policies.** [Synthetic ones](../app/src/test/java/accessgraph/company/SyntheticPolicies.java) shaped like those in the sample company. One in ten is required, and half are about another action. A [test](../app/src/test/java/accessgraph/company/SyntheticPoliciesTest.java) confirms that both modes decide the same and that each case checks exactly as many policies as intended.
- **Request.** Sally reads the API design in the sample company of 6 people and 8 documents. It has 9 people since Step 30. Only the number of policies changes.
- **Engine.** [JMH](../app/src/test/java/accessgraph/company/DecisionBenchmark.java) 1.37 with 10 measurements in 2 separate processes, after a warm-up. JMH reports averages here, because one decision is too short to time individually on Windows.
- **Request.** [400 requests](../app/src/test/java/accessgraph/company/RequestBenchmark.java) per mode after as many to warm up, half as many for 1,000 policies. The modes take turns. The program ran twice, before and after the engine measurements, and the medians differed by at most 12%. The table shows the second run.
- **Computer.** AMD Ryzen 7 2700X, 16 GB of memory, Windows 10, JDK 21.0.13, PostgreSQL 18.7 on the same computer, December 23, 2026.

These numbers describe this computer. The public site runs on a much slower server and reaches its database over a network. It also allows at most 60 policies.

### Repeat it

Run this in Git Bash from the project folder, with JDK 21 on the path.

```bash
./mvnw test-compile dependency:build-classpath -pl app -am -Dmdep.outputFile="$PWD/build/classpath.txt"
CP="app/target/test-classes;app/target/classes;$(cat build/classpath.txt)"
java -cp "$CP" org.openjdk.jmh.Main DecisionBenchmark
java -cp "$CP" accessgraph.company.RequestBenchmark
```

On macOS and Linux, separate the parts of the path with a colon.
