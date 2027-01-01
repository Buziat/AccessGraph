package accessgraph.company;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** What a policy's name is made from. It is saved with the policy, so the name always uses current names. */
public sealed interface PolicyTitle permits PolicySentence, PolicyTitle.OfFact {
    String words(Company.Names names);

    /** For a policy that came with the company. The text has one %s, where the fact's label goes. */
    record OfFact(String fact, String text) implements PolicyTitle {
        public String words(Company.Names names) { return text.replace("%s", names.attributes().get(fact).label()); }
    }

    /** How a title is saved. Only one of the two is present. */
    record Saved(PolicySentence sentence, OfFact ofFact) {
        private static final JsonMapper JSON = JsonMapper.builder().build();

        static String write(PolicyTitle title) {
            return JSON.writeValueAsString(title instanceof PolicySentence s ? new Saved(s, null) : new Saved(null, (OfFact) title));
        }

        static PolicyTitle read(String json) {
            try {
                var saved = JSON.readValue(json, Saved.class);
                return saved.sentence() != null ? saved.sentence() : saved.ofFact();
            } catch (JacksonException e) {
                throw new IllegalStateException("A saved title cannot be read", e);
            }
        }
    }
}
