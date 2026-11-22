package org.tasksyncronizer.core.mapping;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The correspondences recorded for one canonical field on one side, in both
 * directions at once (D44).
 *
 * <p>Both directions, because a mapped field has two channels: reading turns
 * the external system's native value into the canonical one, and writing has to
 * arrive back at a value that system accepts. The reverse is built here rather
 * than searched on every write — reversibility is established before the values
 * are ever read, by the save path for an inline section (MAP-3.4) and by the
 * store's own unique indexes for the pair dictionary (ENM-3).
 *
 * @param toCanon  native value → canonical value
 * @param toNative the same correspondences, read backwards
 */
public record EnumTranslation(Map<String, String> toCanon, Map<String, String> toNative) {

    private static final EnumTranslation EMPTY = new EnumTranslation(Map.of(), Map.of());

    public EnumTranslation {
        toCanon = Map.copyOf(Objects.requireNonNull(toCanon, "toCanon"));
        toNative = Map.copyOf(Objects.requireNonNull(toNative, "toNative"));
    }

    /** A canonical field nobody has recorded a correspondence for. */
    public static EnumTranslation empty() {
        return EMPTY;
    }

    /**
     * @param nativeToCanon the correspondences as they are written down — a
     *                      native value per line, the canonical value it stands
     *                      for
     */
    public static EnumTranslation of(Map<String, String> nativeToCanon) {
        Objects.requireNonNull(nativeToCanon, "nativeToCanon");
        if (nativeToCanon.isEmpty()) {
            return EMPTY;
        }
        Map<String, String> back = new LinkedHashMap<>();
        // Reversibility is established before this is built; if something ever
        // got past it, the first entry wins rather than the last, so the same
        // correspondences resolve the same way on every node of a deployment.
        nativeToCanon.forEach((nativeValue, canonical) -> back.putIfAbsent(canonical, nativeValue));
        return new EnumTranslation(nativeToCanon, back);
    }

    public boolean isEmpty() {
        return toCanon.isEmpty();
    }

    /** @return the value in the requested direction, or {@code null} if none is recorded */
    String resolve(String value, boolean reversed) {
        return (reversed ? toNative : toCanon).get(value);
    }
}
