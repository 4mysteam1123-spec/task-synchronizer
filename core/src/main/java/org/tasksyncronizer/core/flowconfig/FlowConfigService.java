package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * The save path for a flow's configuration document (D11, §8.3).
 *
 * <p>Validation is a precondition of persistence, inside the same transaction
 * as the write: persist-then-validate-then-flag would leave an invalid
 * document readable by a flow between the two steps, and the point of D11's
 * save-time half is that an invalid document never takes effect at all.
 *
 * <p><b>Deliberately does not take the flow's advisory lock (D34)</b>, and this
 * is an exception to AGENTS.md's rule rather than an oversight. That rule
 * covers anything mutating a flow's {@code entity_pair} rows; saving a
 * configuration mutates none. Taking the lock would also mean an operator's
 * save waits for however long the flow's current job holds it — the lock is
 * held for a job's whole duration — so configuring a flow would queue behind
 * that flow's running work. Two concurrent editors are ordered by a
 * compare-and-set on {@code config_version} instead, which gives them a
 * definite outcome without coupling configuration to job scheduling.
 */
public final class FlowConfigService {

    private final DSLContext dsl;
    private final FlowConfigRepository repository;
    private final FlowConfigValidator validator;

    public FlowConfigService(DSLContext dsl, FlowConfigRepository repository, FlowConfigValidator validator) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.validator = Objects.requireNonNull(validator, "validator");
    }

    /**
     * The save, over a {@link DSLContext} the caller supplies — so a caller
     * that has already opened a unit of work can put its own write into the
     * same one.
     *
     * <p><b>The only save.</b> There is deliberately no overload taking the
     * flow id alone and saving through this class's own pool: {@code
     * flow-admin-api} records every accepted save in the flow's document
     * history within this call's unit of work (FAPI-8), and a second entry
     * point would advance {@code config_version} with no history row behind it
     * — the state that overload's own contract forbids, reached by a caller
     * doing nothing wrong. History is the layer above's table and cannot be
     * written from here, so the guarantee is kept by there being one way in.
     *
     * <p>It still opens a transaction of its own, which nests as a savepoint
     * when there is one already: validation is a precondition of persistence
     * <em>inside</em> the write's transaction (D11), and that must hold whether
     * this is called with the pool or with a transactional context. The caller
     * gains atomicity with its own writes; it cannot lose the atomicity this
     * path has always had.
     *
     * @param context the context to save through — the caller's transaction, or
     *                the pool
     * @param expectedVersion the {@code config_version} the document being
     *                        replaced was read at — 0 for a flow that has never
     *                        been configured
     */
    public FlowConfigSaveResult save(
            DSLContext context, UUID flowId, JsonNode document, long expectedVersion) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");

        return context.transactionResult(configuration -> {
            DSLContext transactional = DSL.using(configuration);

            OptionalLong currentVersion = repository.versionOf(transactional, flowId);
            if (currentVersion.isEmpty()) {
                return new FlowConfigSaveResult.UnknownFlow(flowId);
            }

            // Validated on the transaction's own context and never on the pool:
            // a rule about a change reads another capability's store, and a
            // second connection taken while holding this one deadlocks a pool
            // of concurrent saves (see ValidatedFlow).
            List<ConfigViolation> violations = validator.validate(transactional, flowId, document);
            if (!violations.isEmpty()) {
                return new FlowConfigSaveResult.Rejected(violations);
            }

            return repository.save(transactional, flowId, document, expectedVersion)
                    .stream()
                    .mapToObj(version -> (FlowConfigSaveResult) new FlowConfigSaveResult.Saved(version))
                    .findFirst()
                    .orElseGet(() -> new FlowConfigSaveResult.VersionConflict(
                            repository.versionOf(transactional, flowId).orElse(currentVersion.getAsLong())));
        });
    }

    /** The stored document and its version, for an editor about to change it. */
    public Optional<StoredFlowConfig> find(UUID flowId) {
        return repository.find(dsl, flowId);
    }

    /**
     * The same validation {@link #save} applies, without persisting anything
     * (FAPI-13). Not a second copy of the rules: it calls the one validator
     * the save path calls, so a rule cannot pass here and fail there, or the
     * reverse.
     *
     * <p><b>Named with its flow, because one rule is about a change.</b> A
     * master may not be moved once the flow has paired records (CR-10.1), and
     * what that is measured against is <em>this</em> flow's stored document. A
     * dry validation that dropped the flow would green a document the save path
     * then refuses, which is the one thing FAPI-13 promises it will not do.
     *
     * @return every violation the document has; empty means save would accept it
     */
    public List<ConfigViolation> validate(UUID flowId, JsonNode document) {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");
        // The pool, which is right here: this path opens no transaction, so
        // there is no connection being held while a rule reads a store.
        return validator.validate(dsl, flowId, document);
    }
}
