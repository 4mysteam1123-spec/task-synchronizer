package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EchoDetectorTest {

    @Test
    void polledValueMatchingSnapshotHashIsAnEcho() {
        EntityPairSnapshot snapshot = new EntityPairSnapshot(
                UUID.randomUUID(),
                Map.of("summary", TextNode.valueOf("Fix the bug")),
                Map.of("summary", CanonCodec.hashFieldValue(TextNode.valueOf("Fix the bug"))),
                SnapshotLinks.notWritten(), 1);

        boolean echo = EchoDetector.isEcho(snapshot, "summary", TextNode.valueOf("Fix the bug"));

        assertThat(echo).isTrue();
    }

    @Test
    void polledValueDifferingFromSnapshotHashIsNotAnEcho() {
        EntityPairSnapshot snapshot = new EntityPairSnapshot(
                UUID.randomUUID(),
                Map.of("summary", TextNode.valueOf("Fix the bug")),
                Map.of("summary", CanonCodec.hashFieldValue(TextNode.valueOf("Fix the bug"))),
                SnapshotLinks.notWritten(), 1);

        boolean echo = EchoDetector.isEcho(snapshot, "summary", TextNode.valueOf("Fix a different bug"));

        assertThat(echo).isFalse();
    }

    @Test
    void fieldAbsentFromSnapshotIsNeverAnEcho() {
        EntityPairSnapshot snapshot = new EntityPairSnapshot(UUID.randomUUID(), Map.of(), Map.of(), SnapshotLinks.notWritten(), 1);

        boolean echo = EchoDetector.isEcho(snapshot, "summary", TextNode.valueOf("Fix the bug"));

        assertThat(echo).isFalse();
    }
}
