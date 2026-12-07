package ir.devwebs.staffgen.storage;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * Persistence boundary for one server's case ledger. Records are immutable and keyed by UUID.
 * Providers must put a unique constraint on the identifier. CaseBook serializes live writes.
 */
interface CaseStore extends AutoCloseable {
    /** Read persisted records and pass them to the shared index builder. */
    void load(Consumer<CaseBook.Entry> accept) throws Exception;

    /** Store the complete case under its stable identifier. */
    void insert(CaseBook.Entry entry) throws Exception;

    /** Look up the case with the supplied persistent ID. */
    CaseBook.Entry find(UUID id) throws Exception;

    /** Release the resources owned by this component at shutdown. */
    default void close() throws Exception {}
}
