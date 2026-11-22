/**
 * Which records of each side a flow's selection covers (F16, D78, D98).
 *
 * <p>A key under {@code selections} names a <em>selection</em> this flow
 * addresses — a label belonging to the flow, never a type code an external
 * system recognizes. What that selection covers is declared per side, in that
 * side's own query language, by the {@code scope} section this package owns;
 * and it reaches the connector serving that side as the
 * {@link org.tasksyncronizer.core.connector.ScopeDescriptor} the D8 surface has
 * taken since {@code connector-contract} shipped.
 *
 * <p>Two things live here and nothing else: the section
 * ({@link org.tasksyncronizer.core.selection.ScopeSections}) and the one
 * place a declared selection becomes a scope
 * ({@link org.tasksyncronizer.core.selection.FlowSelection}). It is a capability
 * of its own rather than a setting inside the backfill because the backfill is
 * not its only reader — steady-state polling reads both sides too, and a
 * section key that had to move would have to be moved in every document that
 * used it.
 *
 * <p><b>The package is called {@code selection} while the section it owns is
 * called {@code scope}, and that is deliberate.</b> The capability is
 * {@code flow-selection}, its requirements are numbered {@code SEL-1}…{@code
 * SEL-3}, and specifications of other capabilities cite those numbers; a
 * retired number is never reissued in this project, so renaming the capability
 * to {@code flow-scope} would buy the cosmetic match at the price of citations
 * leading nowhere. The name is also still true of what lives here: this
 * package owns <em>which records a selection covers</em> — only the key it
 * declares that under changed, from {@code selection} to {@code scope}, so
 * that the word would not stand on two nested levels at once
 * ({@code selections.milestone.selection.A}). Do not "finish" the rename by
 * renaming the package, the capability, or {@link
 * org.tasksyncronizer.core.selection.FlowSelection}.
 */
package org.tasksyncronizer.core.selection;
