/**
 * Who a person is on both sides of a flow (F10, D25–D26, §8.3).
 *
 * <p>{@code mapping-config} cut the seam and left it empty: a field declares
 * {@code kind: user}, {@code $resolveUser()} is registered in both directions
 * (D100, D105), and behind it stands
 * {@link org.tasksyncronizer.core.mapping.UserIdentityResolver}, whose only
 * implementation was {@code empty()} — nobody mapped, every person-carrying
 * field of every record falling through to the field's {@code onUnmapped}
 * policy (D26). This package fills that seam: the matching rule, the store
 * behind it, the precedence of what an operator confirmed over what was
 * inferred, and the edges resolution refuses to go past.
 *
 * <p>Four things about it a reader needs.
 *
 * <p><b>The identity is the platform's key, not either system's identifier.</b>
 * Taking one system's login as the canonical identity would be one entity
 * cheaper and read better in an incident, and it would bind the canon to that
 * system's identifier scheme — a rename devaluing history, a third system
 * forcing a recalculation of what is already recorded. The star topology says
 * the opposite (D6). So {@code user_mapping} holds its own key and each
 * system's identifier as a row of its own, keyed by the <em>connector</em>
 * rather than the flow: a directory belongs to a system, and two flows over one
 * system have to see one mapping or an operator confirms the same person once
 * per flow that touches them.
 *
 * <p><b>Nothing here reads a directory.</b> D8 has no method that lists users,
 * and adding one is {@code connector-contract}'s work. The registry is filled
 * by {@link org.tasksyncronizer.core.usermapping.UserMappingService} — an
 * imported snapshot, an inference run over the two catalogues a flow connects,
 * and what an operator states by hand — so the platform knows exactly what it
 * was handed rather than pretending to read a catalogue.
 *
 * <p><b>The resolver is bound to a side, and the interface is unchanged.</b>
 * {@code resolve("ivanov", "login")} cannot answer without knowing whose
 * records to look in, so
 * {@link org.tasksyncronizer.core.usermapping.UserIdentityResolvers} stands in
 * front of the interface {@code mapping-config} owns rather than changing it.
 * Both channels of one field still go through one bound instance.
 *
 * <p><b>It never guesses.</b> No fuzzy matching, no matching on a display name,
 * no default of its own: not found is not found, and the field's policy (D26)
 * decides what happens next. A wrong guess here assigns one person's work to
 * another, which is a far more expensive way to fail than saying nothing.
 */
package org.tasksyncronizer.core.usermapping;
