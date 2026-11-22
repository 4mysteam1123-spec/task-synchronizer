package org.tasksyncronizer.core.connector;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * D83's gate, from the connector's side: a system without revision history
 * implements nothing for it, and the two methods it inherits refuse loudly.
 *
 * <p>Loudly matters more than it looks. The core is supposed to consult
 * {@code capabilities().supportsRevisions()} before it ever reaches for
 * history; if a future call site forgets, an inherited method returning an
 * empty list would read as "this entity has no history" and creation would
 * quietly collapse to a single latest-state write — exactly what D84 forbids,
 * and invisible in any log.
 */
class RevisionCapabilityGateTest {

    @Test
    void listRevisionsRefusesWhenTheConnectorDeclaresNoRevisionSupport() {
        Connector connector = new NoRevisionsConnector();

        assertThatThrownBy(() -> connector.listRevisions("OPS-1", Optional.empty()))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("supportsRevisions");
    }

    @Test
    void getAtRevisionRefusesWhenTheConnectorDeclaresNoRevisionSupport() {
        Connector connector = new NoRevisionsConnector();

        assertThatThrownBy(() -> connector.getAtRevision("OPS-1", "r1"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("supportsRevisions");
    }

    /**
     * The whole point of the gate: this class implements the required surface
     * and nothing else, and is a conforming connector.
     */
    private static final class NoRevisionsConnector implements Connector {

        @Override
        public ConnectorCapabilities capabilities() {
            return ConnectorCapabilities.builder()
                    .partialUpdate(PartialUpdateSupport.supported())
                    .build();
        }

        @Override
        public void checkAccess() {
        }

        @Override
        public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
            return Page.last(List.of());
        }

        @Override
        public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
            return Page.last(List.of());
        }

        @Override
        public Optional<ExternalEntity> get(String id) {
            return Optional.empty();
        }

        @Override
        public String create(EntityDraft draft) {
            return "OPS-1";
        }

        @Override
        public void update(String id, EntityPatch patch) {
        }

        @Override
        public void delete(String id) {
        }

        @Override
        public AttachmentContent downloadAttachment(String attachmentId) {
            throw new UnsupportedOperationException("not exercised here");
        }

        @Override
        public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
            throw new UnsupportedOperationException("not exercised here");
        }

        @Override
        public CommentPresence commentPresence(ExternalEntity entity) {
            throw new UnsupportedOperationException("not exercised here");
        }

        @Override
        public java.util.List<ExternalComment> listComments(String entityId) {
            throw new UnsupportedOperationException("not exercised here");
        }

        @Override
        public ExternalComment addComment(String entityId, CommentDraft draft) {
            throw new UnsupportedOperationException("not exercised here");
        }

    }
}
