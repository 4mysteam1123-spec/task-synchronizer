/**
 * The connector contract (D8): the single, narrow surface every integration
 * enters the platform through, plus the reusable machinery a connector author
 * is expected to build on rather than re-derive (rate-limit/backoff/circuit-
 * breaker, patch application).
 *
 * <p><b>A connector is a pure structural adapter (D104).</b> It speaks its
 * external system's <em>native</em> representation in both directions and
 * holds no semantics of its own:
 * <ul>
 *   <li>Reading, it returns the native payload as JSON ({@link
 *       org.tasksyncronizer.core.connector.ExternalEntity}). Turning that into
 *       a canonical entity is the core's mapping layer (JSONata {@code read}
 *       expressions, D100) over the <em>native</em> field names the flow's
 *       configuration declares. The platform reads no schema of the external
 *       system, so a name that system does not have is refused by it on the
 *       first write, never here.</li>
 *   <li>Writing, it receives {@code canonField → nativeValue} pairs whose
 *       values the core has already fully resolved (enum, user, lookup —
 *       D104). Its only decision is which endpoint, method, and place in the
 *       request body a given {@code canonField} translates into.</li>
 * </ul>
 *
 * <p>This package lives in {@code core} because connectors depend on the core,
 * never the other way round (D6 star topology): {@code core} declaring a
 * dependency on any {@code connectors:*} module fails the build.
 *
 * <p><b>Secrets never cross this boundary (D90, D91, N10).</b> No type here
 * has a field, parameter, or return value for a credential; a connector
 * acquires its own and hands it straight to its own client.
 */
package org.tasksyncronizer.core.connector;
