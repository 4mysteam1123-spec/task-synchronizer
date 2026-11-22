package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 6.1: the {@code supportsPartialUpdate: true} path (D108).
 *
 * <p>Thin by design — the value is not in the dispatch, it is in the two things
 * the dispatch makes unavoidable: both {@link CanonFieldChange} shapes must be
 * handled (a connector that quietly ignores {@code LinkSetChange} drops every
 * link change, D117), and there is nowhere in the template to put a read.
 */
class PartialUpdateApplierTest {

    @Test
    void routesEachChangeToItsShapeSpecificHandler() {
        RecordingApplier applier = new RecordingApplier();

        applier.apply("OPS-1", new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("title", "summary", FieldKind.SCALAR, new TextNode("new")),
                new CanonFieldChange.LinkSetChange("related_tasks", "related",
                        List.of(new TextNode("OPS-2")), List.of(new TextNode("OPS-3"))))));

        assertThat(applier.handled).containsExactly("value:title", "links:related_tasks");
    }

    @Test
    void preservesThePatchOrderSoAConnectorCanSequenceDependentCalls() {
        RecordingApplier applier = new RecordingApplier();

        applier.apply("OPS-1", new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("status", "state", FieldKind.ENUM, new TextNode("done")),
                new CanonFieldChange.ResolvedValue("title", "summary", FieldKind.SCALAR, new TextNode("new")))));

        assertThat(applier.handled).containsExactly("value:status", "value:title");
    }

    @Test
    void reportsTheEntityIdToEveryHandler() {
        RecordingApplier applier = new RecordingApplier();

        applier.apply("OPS-42", new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("title", "summary", FieldKind.SCALAR, new TextNode("new")))));

        assertThat(applier.entityIds).containsExactly("OPS-42");
    }

    /**
     * A connector that declares partial-update support and then fails on a link
     * change has mis-declared its capabilities; better to say so than to drop
     * the change.
     */
    @Test
    void aHandlerThatRefusesAShapeFailsLoudly() {
        PartialUpdateApplier refusesLinks = new PartialUpdateApplier() {
            @Override
            protected void applyValue(String entityId, CanonFieldChange.ResolvedValue value) {
            }

            @Override
            protected void applyLinkSet(String entityId, CanonFieldChange.LinkSetChange links) {
                throw new ConnectorException("this API has no link operations");
            }
        };

        assertThatThrownBy(() -> refusesLinks.apply("OPS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "related_tasks", "related", List.of(new TextNode("OPS-2")), List.of())))))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("link operations");
    }

    private static final class RecordingApplier extends PartialUpdateApplier {

        private final List<String> handled = new ArrayList<>();
        private final List<String> entityIds = new ArrayList<>();

        @Override
        protected void applyValue(String entityId, CanonFieldChange.ResolvedValue value) {
            handled.add("value:" + value.canonField());
            entityIds.add(entityId);
        }

        @Override
        protected void applyLinkSet(String entityId, CanonFieldChange.LinkSetChange links) {
            handled.add("links:" + links.canonField());
        }
    }
}
