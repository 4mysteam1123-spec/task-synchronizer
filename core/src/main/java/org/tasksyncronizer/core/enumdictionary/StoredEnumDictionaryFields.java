package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;

import java.util.Objects;
import java.util.Set;

/**
 * Answers the save path's half of MAP-3.9: which canonical field codes this
 * pair of systems already records values for.
 *
 * <p>Binds its {@link DSLContext} at construction rather than taking the save
 * path's. The question is about another capability's table and is asked while a
 * document is being validated, not while a flow's pairs are being written, so
 * there is no advisory lock to stay inside and no transaction whose isolation
 * the answer belongs to. What it does mean is that a value added between this
 * read and the save's commit is not seen — which is why the rule has a second
 * half on the write path into the dictionary (ENM-8), and why neither half is
 * the rule on its own.
 */
public final class StoredEnumDictionaryFields implements EnumDictionaryFields {

    private final DSLContext dsl;
    private final EnumDictionaryRepository repository;

    public StoredEnumDictionaryFields(DSLContext dsl, EnumDictionaryRepository repository) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public Set<String> withValues(String connector, String other) {
        if (Objects.equals(connector, other)) {
            // A flow whose two sides name one connector addresses no pair
            // dictionary at all (ENM-6), so nothing there can collide with what
            // it declares inline.
            return Set.of();
        }
        return repository.canonFieldsOf(dsl, ConnectorPair.of(connector, other));
    }
}
