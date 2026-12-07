package ir.devwebs.staffgen.storage;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Shared field names keep database transfers and the original YAML layout interchangeable. */
final class CaseDocument {
    /** Keep the case field mapping stateless. */
    private CaseDocument() {}

    /** Expose the serialized case fields in storage order. */
    static Map<String, Object> fields(CaseBook.Entry e) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("id", e.id().toString());
        fields.put("player", e.player().toString());
        fields.put("actor", e.actor());
        fields.put("kind", e.kind());
        fields.put("reason", e.reason());
        fields.put("created", e.created());
        fields.put("expires", e.expires());
        if (e.closes() != null) fields.put("closes", e.closes().toString());
        return fields;
    }

    /** Read the stored data needed to reconstruct the requested record. */
    static CaseBook.Entry read(Map<String, ?> row) {
        String parent = (String) row.get("closes");
        return new CaseBook.Entry(
                UUID.fromString((String) row.get("id")),
                UUID.fromString((String) row.get("player")),
                (String) row.get("actor"),
                (String) row.get("kind"),
                (String) row.get("reason"),
                number(row, "created"),
                number(row, "expires"),
                parent == null ? null : UUID.fromString(parent));
    }

    /** Parse a stored numeric field with its expected bounds. */
    private static long number(Map<String, ?> row, String field) {
        Object value = Objects.requireNonNull(row.get(field), field);
        if (!(value instanceof Number)) throw new IllegalArgumentException("Invalid " + field);
        return ((Number) value).longValue();
    }

    /** Read the YAML configuration used for the storage operation. */
    static String yaml(CaseBook.Entry entry) {
        YamlConfiguration doc = new YamlConfiguration();
        fields(entry).forEach(doc::set);
        return doc.saveToString();
    }

    /** Decode the stored value into the domain object used by StaffGen. */
    static CaseBook.Entry parse(String text) throws Exception {
        YamlConfiguration doc = new YamlConfiguration();
        doc.loadFromString(text);
        return read(doc.getValues(false));
    }
}
