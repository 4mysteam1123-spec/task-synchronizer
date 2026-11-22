package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Turns a canonical value into the native value a connector will send (D104).
 *
 * <p>This is the seam mapping-config plugs into: it owns the flow's
 * {@code write} expressions and the built-in resolution functions
 * ({@code $mapEnum()}, {@code $resolveUser()}, {@code $lookup()}) the core
 * registers by field {@code kind} (D100). This capability only fixes
 * <em>that</em> resolution has completed before a value reaches a connector,
 * not how.
 *
 * <p>Keeping it an interface rather than a mapping-config dependency is what
 * makes the boundary testable: a connector's tests need
 * {@code {canonField, nativeValue}} pairs and never an enum table or a
 * user-mapping fixture.
 */
@FunctionalInterface
public interface CanonFieldResolver {

    /**
     * @param canonField the canonical field name being written
     * @param canonValue its canonical value — for a many-cardinality link, one
     *                   element at a time, not the collection
     * @return the value to place in the request body verbatim
     */
    JsonNode resolve(String canonField, JsonNode canonValue);
}
