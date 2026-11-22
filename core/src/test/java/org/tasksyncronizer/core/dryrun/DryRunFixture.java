package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * A deployment serving one external system, assembled around whatever that
 * system is supposed to answer.
 *
 * <p>The flow has no pairs: that is the state a dry run is used in most — a
 * document being written for a flow nobody has started — and it is what makes
 * every link come back waiting rather than resolved (DRY-7.1).
 */
final class DryRunFixture {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Connectors connectors;
    private final LinkTargets targets;

    private DryRunFixture(Connectors connectors) {
        this(connectors, noPairs());
    }

    private DryRunFixture(Connectors connectors, LinkTargets targets) {
        this.connectors = connectors;
        this.targets = targets;
    }

    /** The same deployment, where every link target is claimed by these selections. */
    DryRunFixture withAmbiguousLinkTargets(List<String> selections) {
        return new DryRunFixture(connectors, (flowId, sourceSide, links) -> {
            List<LinkResolver.ResolvedTarget> ambiguous = new ArrayList<>();
            links.forEach((field, ids) -> ids.forEach(id -> ambiguous.add(
                    new LinkResolver.ResolvedTarget(field, id,
                            LinkResolver.TargetVerdict.AMBIGUOUS, null, null, selections))));
            return List.copyOf(ambiguous);
        });
    }

    MappingDryRun dryRun() {
        return new MappingDryRun(connectors, DryRunUsers.empty(), DryRunDictionaries.none(), targets,
                CrossFlowValueSource.noSubscriptions());
    }

    /** A system that answers this one record and keeps no history. */
    static DryRunFixture serving(String nativeJson) {
        return new DryRunFixture(named(new Fake(List.of(json(nativeJson)), false, null)));
    }

    /** A system that keeps history, holding these states oldest first. */
    static DryRunFixture withHistory(List<String> nativeJsonOldestFirst) {
        List<JsonNode> states = new ArrayList<>();
        nativeJsonOldestFirst.forEach(state -> states.add(json(state)));
        return new DryRunFixture(named(new Fake(states, true, null)));
    }

    /** The same system, refusing to serve one revision of the record's history. */
    DryRunFixture refusingRevision(String revision) {
        Connector refusing = connectors.byName("tfs").orElseThrow();
        return new DryRunFixture(named(new Refusing((Fake) refusing, revision)), targets);
    }

    /**
     * A system that answers the record and refuses every read of its history on
     * the credential this deployment holds.
     *
     * <p>A real shape rather than a contrived one: reading an entity and reading
     * its revisions are separate rights in more than one tracker, so a run can
     * get the record and be refused the history of it.
     */
    static DryRunFixture servingButRefusingHistory(String nativeJson) {
        return new DryRunFixture(named(new RefusingHistory(json(nativeJson))));
    }

    /** A system that has no record with the identifier asked for. */
    static DryRunFixture servingNothing() {
        return new DryRunFixture(named(new Fake(List.of(), false, null)));
    }

    /** A system that refuses every read on the credential this deployment holds. */
    static DryRunFixture refusingEveryRead() {
        return new DryRunFixture(named(new Fake(List.of(), false,
                () -> new CredentialRefusedException("the collection refused this credential"))));
    }

    /** A system that did not answer at all — which might change on the next attempt. */
    static DryRunFixture notAnswering() {
        return new DryRunFixture(named(new Fake(List.of(), false,
                () -> new TransientConnectorException("the collection did not answer in time"))));
    }

    /** A deployment that serves no connector by the name the document uses. */
    static DryRunFixture servingNoConnectorAtAll() {
        return new DryRunFixture(Connectors.of(Map.of()));
    }

    private static Connectors named(Connector connector) {
        return Connectors.of(Map.of("tfs", connector, "sfera", connector));
    }

    /**
     * A flow that has never run. Answered through the resolver's own
     * classification rather than by a hand-written "everything waits", so that a
     * change to what waiting means reaches this fixture too.
     */
    private static LinkTargets noPairs() {
        return (flowId, sourceSide, links) -> {
            List<LinkResolver.ResolvedTarget> targets = new ArrayList<>();
            links.forEach((field, ids) -> ids.forEach(id -> targets.add(
                    new LinkResolver.ResolvedTarget(field, id,
                            LinkResolver.TargetVerdict.AWAITING_COUNTERPART, null, null, List.of()))));
            return List.copyOf(targets);
        };
    }

    /** Answers the record, and refuses to enumerate its history at all. */
    private static final class RefusingHistory extends Fake {

        private RefusingHistory(JsonNode state) {
            super(List.of(state), true, null);
        }

        @Override
        public List<RevisionRef> listRevisions(String entityId, Optional<String> sinceRevision) {
            throw new CredentialRefusedException("the collection refused this credential");
        }
    }

    /** Serves everything the system it wraps does, except one revision. */
    private static final class Refusing extends Fake {

        private final String refused;

        private Refusing(Fake serving, String refused) {
            super(serving.states, serving.keepsHistory, null);
            this.refused = refused;
        }

        @Override
        public ExternalEntity getAtRevision(String entityId, String revision) {
            if (revision.equals(refused)) {
                throw new IllegalStateException("the source refused revision " + revision);
            }
            return super.getAtRevision(entityId, revision);
        }
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (Exception e) {
            throw new IllegalArgumentException(text, e);
        }
    }

    /**
     * The external system under test. Every method the dry run does not use
     * throws rather than answering plausibly: reaching one of them means the dry
     * run did something it was not meant to — writing, above all.
     */
    private static class Fake implements Connector {

        private final List<JsonNode> states;
        private final boolean keepsHistory;
        private final java.util.function.Supplier<RuntimeException> refusal;

        Fake(
                List<JsonNode> states,
                boolean keepsHistory,
                java.util.function.Supplier<RuntimeException> refusal) {
            this.states = states;
            this.keepsHistory = keepsHistory;
            this.refusal = refusal;
        }

        @Override
        public ConnectorCapabilities capabilities() {
            return ConnectorCapabilities.builder()
                    .partialUpdate(PartialUpdateSupport.supported())
                    .supportsRevisions(keepsHistory)
                    .build();
        }

        @Override
        public void checkAccess() {
        }

        @Override
        public Optional<ExternalEntity> get(String id) {
            if (refusal != null) {
                throw refusal.get();
            }
            return states.isEmpty()
                    ? Optional.empty()
                    : Optional.of(entity(id, states.get(states.size() - 1)));
        }

        @Override
        public List<RevisionRef> listRevisions(String entityId, Optional<String> sinceRevision) {
            List<RevisionRef> revisions = new ArrayList<>();
            for (int i = 0; i < states.size(); i++) {
                revisions.add(new RevisionRef("r" + (i + 1),
                        Instant.parse("2026-09-0" + (i + 1) + "T00:00:00Z")));
            }
            return List.copyOf(revisions);
        }

        @Override
        public ExternalEntity getAtRevision(String entityId, String revision) {
            return entity(entityId, states.get(Integer.parseInt(revision.substring(1)) - 1));
        }

        private static ExternalEntity entity(String id, JsonNode payload) {
            return new ExternalEntity(id, Instant.parse("2026-09-06T00:00:00Z"), false, payload);
        }

        @Override
        public Page<ExternalEntity> listChanged(
                ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
            throw new UnsupportedOperationException("a dry run enumerates nothing (DRY-15)");
        }

        @Override
        public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
            throw new UnsupportedOperationException("a dry run enumerates nothing (DRY-15)");
        }

        @Override
        public String create(EntityDraft draft) {
            throw new UnsupportedOperationException("a dry run writes nothing (DRY-1)");
        }

        @Override
        public void update(String id, EntityPatch patch) {
            throw new UnsupportedOperationException("a dry run writes nothing (DRY-1)");
        }

        @Override
        public void delete(String id) {
            throw new UnsupportedOperationException("a dry run writes nothing (DRY-1)");
        }

        @Override
        public AttachmentContent downloadAttachment(String attachmentId) {
            throw new UnsupportedOperationException("not exercised here");
        }

        @Override
        public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
            throw new UnsupportedOperationException("a dry run writes nothing (DRY-1)");
        }

        @Override
        public CommentPresence commentPresence(ExternalEntity entity) {
            throw new UnsupportedOperationException("a dry run writes nothing (DRY-1)");
        }

        @Override
        public java.util.List<ExternalComment> listComments(String entityId) {
            throw new UnsupportedOperationException("a dry run writes nothing (DRY-1)");
        }

        @Override
        public ExternalComment addComment(String entityId, CommentDraft draft) {
            throw new UnsupportedOperationException("a dry run writes nothing (DRY-1)");
        }

    }
}
