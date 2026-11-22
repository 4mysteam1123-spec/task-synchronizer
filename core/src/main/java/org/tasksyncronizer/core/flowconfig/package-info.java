/**
 * The per-flow configuration document (F3, §8.3): its storage on the
 * {@code flow} row, the envelope the core itself interprets, the registry
 * through which every other capability contributes its own section, and the
 * validating save path and startup validation D11 requires.
 *
 * <p><b>The envelope is three levels and nothing else.</b> A flow declares
 * exactly two sides, labelled {@code A} and {@code B} — the labels
 * {@code entity_pair} already identifies sides by (D79) — each naming the
 * connector that serves it, with exactly one designated as the organization's
 * own system. Beneath the flow sits a selection level, because watermark
 * and load progress are keyed by {@code (flow_id, selection, scope)} (D78)
 * and a selection therefore has to be addressable, not a flat field.
 *
 * <p><b>Everything else in the document is a section owned by another
 * capability.</b> Each registers a {@link
 * org.tasksyncronizer.core.flowconfig.SectionDescriptor}: the key it reserves,
 * the level that key sits at, and the JSON Schema its subtree is validated
 * against. The envelope never learns what a section means, and its own schema
 * does not change as capabilities land — the alternative, one growing schema
 * document every capability edits, drifts from the specs of the capabilities
 * editing it and surfaces the conflict as a merge rather than as a failed test.
 * See {@code docs/flow-configuration.md} for the registration contract and a
 * worked example.
 *
 * <p><b>A key matching no registered section is rejected, not ignored.</b> A
 * typo'd section name that is tolerated means a flow runs with a rule its
 * author believes is in force and nothing reports it — the silent drift D11
 * exists to catch at save time. Being unable to configure a capability that is
 * not deployed is the correct outcome, not a limitation.
 *
 * <p><b>Validation is a precondition of persistence.</b> The envelope, every
 * registered section and every rule its owner registered beside it all run
 * inside the save transaction, before the row is written; the identical
 * {@link org.tasksyncronizer.core.flowconfig.FlowConfigValidator} runs over
 * stored documents at startup, so a rule cannot pass at one and fail at the
 * other. No part of it asks an external system anything, which is what makes
 * the two halves give the same answer without qualification — and what leaves
 * native field names unchecked until the first write that uses one.
 *
 * <p><b>The save path deliberately does not take the flow's advisory lock</b>
 * (D34) — see {@link org.tasksyncronizer.core.flowconfig.FlowConfigService}
 * for why, and {@code SavePathTakesNoFlowLockTest} for the guard.
 *
 * <p><b>No credential ever enters this document</b> (N10, D90, D91). A side
 * names its connector; how that connector reaches its system, and with what,
 * is the connector's alone.
 *
 * <p><b>Not delivered here: runtime reload of a live flow's configuration</b>
 * (F12, D81). Until the change that owns it exists, a running flow does not
 * observe a configuration edit without a restart, and no capability may assume
 * otherwise.
 */
package org.tasksyncronizer.core.flowconfig;
