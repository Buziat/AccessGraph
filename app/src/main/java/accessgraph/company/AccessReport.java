package accessgraph.company;

import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;

/** Everything each person holds and can do today. The engine answers for every document, like in a preview. */
public record AccessReport(List<Document> documents, List<Person> people) {
    public record Document(String id, String name) {}
    /** The access has one list of actions per document, in the same order as the documents. An empty list means hidden.
     *  The exceptions are part of that access, and are listed because they do not go away on their own. */
    public record Person(String id, String name, boolean administrator, List<String> roles, List<String> departments, List<String> projects,
                         List<String> rights, List<String> exceptions, List<List<String>> access) {}

    public static AccessReport of(Company company, LocalDate date) {
        var documents = new TreeMap<>(company.resources()).entrySet().stream().map(e -> new Document(e.getKey(), e.getValue().name())).toList();
        var people = new TreeMap<>(company.employees()).entrySet().stream().map(e -> new Person(e.getKey(), e.getValue().name(), company.isAdministrator(e.getKey()),
                e.getValue().roles().stream().map(company::nameOf).toList(),
                e.getValue().departments().stream().map(id -> company.departments().get(id).name()).sorted().toList(),
                e.getValue().projects().stream().map(id -> company.projects().get(id).name()).sorted().toList(),
                Preview.administration(company, e.getKey(), date),
                new TreeMap<>(e.getValue().exceptions()).entrySet().stream().map(x -> company.resources().get(x.getKey()).name()
                        + company.past(x.getValue())).toList(),
                documents.stream().map(d -> Preview.access(company, e.getKey(), d.id(), date)).toList())).toList();
        return new AccessReport(documents, people);
    }
}
