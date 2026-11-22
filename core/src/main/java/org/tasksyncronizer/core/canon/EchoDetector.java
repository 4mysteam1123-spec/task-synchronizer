package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Distinguishes a side's own prior write showing back up on a poll from a
 * genuinely new change, by comparing the freshly polled field hash against
 * the persisted snapshot hash for that field — pull-based polling has no
 * reliable "author of change" signal to use instead.
 */
public final class EchoDetector {

    private EchoDetector() {
    }

    /**
     * @return {@code true} if {@code polledValue} hashes equal to the
     * snapshot's recorded hash for {@code field} (an echo, not a change).
     * A field absent from the snapshot has no baseline to echo against, so
     * it is never reported as an echo.
     */
    public static boolean isEcho(EntityPairSnapshot snapshot, String field, JsonNode polledValue) {
        String snapshotHash = snapshot.fieldHashes().get(field);
        return snapshotHash != null && snapshotHash.equals(CanonCodec.hashFieldValue(polledValue));
    }
}
