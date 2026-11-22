package org.tasksyncronizer.core.connector;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One page of a listing, plus how to ask for the next one (D119).
 *
 * <p>The core drives pagination: it calls the listing method again with
 * {@link #nextCursor()} until a page comes back without one. What the cursor
 * <em>is</em> stays the connector's business — see {@link PageCursor}.
 *
 * @param items      this page's records, in the connector's guaranteed order
 * @param nextCursor present iff another page may follow
 */
public record Page<T>(List<T> items, Optional<PageCursor> nextCursor) {

    public Page {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        Objects.requireNonNull(nextCursor, "nextCursor");
    }

    /** The last page of a listing. */
    public static <T> Page<T> last(List<T> items) {
        return new Page<>(items, Optional.empty());
    }

    /** A page with more to follow. */
    public static <T> Page<T> of(List<T> items, PageCursor nextCursor) {
        return new Page<>(items, Optional.of(Objects.requireNonNull(nextCursor, "nextCursor")));
    }

    public boolean hasMore() {
        return nextCursor.isPresent();
    }
}
