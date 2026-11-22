package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.RevisionRef;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An external system that keeps a per-entity history, and a target system that
 * records what was written to it — the two halves a replay is judged by.
 */
class RevisionCapableFake extends FakeConnectorBase {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, String> statesByRevision = new LinkedHashMap<>();
    private final List<String> writes = new ArrayList<>();
    private final List<EntityDraft> drafts = new ArrayList<>();
    private final List<EntityPatch> patches = new ArrayList<>();
    private final List<Optional<String>> anchorsAskedFor = new ArrayList<>();
    private final List<String> reads = new ArrayList<>();

    /** One revision, whose native state is {@code summary}/{@code state}. */
    RevisionCapableFake withRevision(String revision, String summary, String state) {
        statesByRevision.put(revision, """
                {"summary": "%s", "state": "%s"}""".formatted(summary, state));
        return this;
    }

    /**
     * One revision that also carries its own metadata, the way D85 requires a
     * connector to: as ordinary native fields of that revision's payload, with
     * nothing resolved.
     */
    RevisionCapableFake withRevisionBy(String revision, String summary, String state, String author) {
        statesByRevision.put(revision, """
                {"summary": "%s", "state": "%s", "revisionAuthor": "%s"}""".formatted(summary, state, author));
        return this;
    }

    /**
     * One revision whose payload also names an attachment, the way both systems
     * report one — as an ordinary native field of the record (LINK-27).
     */
    RevisionCapableFake withRevisionAttaching(
            String revision, String summary, String state, String attachmentId) {

        statesByRevision.put(revision, """
                {"summary": "%s", "state": "%s",
                 "attachments": [{"id": "%s", "name": "evidence.log"}]}"""
                .formatted(summary, state, attachmentId));
        return this;
    }

    List<String> writes() {
        return List.copyOf(writes);
    }

    List<EntityDraft> drafts() {
        return List.copyOf(drafts);
    }

    List<EntityPatch> patches() {
        return List.copyOf(patches);
    }

    /** Every current-state read of the target, by id. */
    List<String> reads() {
        return List.copyOf(reads);
    }

    /**
     * The counterpart as the target serves it: the own system puts every
     * created task into its first phase, whatever it was sent.
     */
    @Override
    public Optional<ExternalEntity> get(String id) {
        reads.add(id);
        try {
            return Optional.of(new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false,
                    MAPPER.readTree("""
                            {"name": "as served", "phase": "todo"}""")));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    List<Optional<String>> anchorsAskedFor() {
        return List.copyOf(anchorsAskedFor);
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsRevisions(true)
                .build();
    }

    @Override
    public List<RevisionRef> listRevisions(String id, Optional<String> sinceRevision) {
        anchorsAskedFor.add(sinceRevision);
        List<String> revisions = new ArrayList<>(statesByRevision.keySet());
        if (sinceRevision.isPresent()) {
            int at = revisions.indexOf(sinceRevision.get());
            if (at < 0) {
                throw new ConnectorException(
                        "revision '" + sinceRevision.get() + "' is not part of " + id + "'s history");
            }
            revisions = revisions.subList(at + 1, revisions.size());
        }
        List<RevisionRef> refs = new ArrayList<>();
        int n = 0;
        for (String revision : revisions) {
            refs.add(new RevisionRef(revision, Instant.parse("2026-01-01T00:00:00Z").plusSeconds(++n)));
        }
        return refs;
    }

    @Override
    public ExternalEntity getAtRevision(String id, String revision) {
        String state = statesByRevision.get(revision);
        if (state == null) {
            throw new ConnectorException("revision '" + revision + "' of " + id + " is no longer held");
        }
        try {
            return new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false, MAPPER.readTree(state));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public String create(EntityDraft draft) {
        drafts.add(draft);
        writes.add("create");
        return "own-1";
    }

    @Override
    public void update(String id, EntityPatch patch) {
        patches.add(patch);
        writes.add("update " + id);
    }
}
