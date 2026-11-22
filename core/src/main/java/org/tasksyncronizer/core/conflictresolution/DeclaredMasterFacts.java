package org.tasksyncronizer.core.conflictresolution;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The two things the save path cannot read out of the document in front of it,
 * and which the immutability rule is made of (CR-10.1).
 *
 * <p><b>It is a rule about a change, not about a state.</b> What makes a
 * document unacceptable is not that it declares a master — that is the ordinary
 * case — but that it declares a <em>different</em> one from the flow's stored
 * document while the flow has paired records. So the check needs the stored
 * document's answer and the pairs, neither of which is in the subtree it is
 * handed, and both of which live in other capabilities' stores
 * ({@code flow-config}'s {@code flow.config}, {@code entity-pair-lifecycle}'s
 * {@code entity_pair}).
 *
 * <p>Declared here and implemented elsewhere, exactly as
 * {@code EnumDictionaryFields} is: this capability owns the rule, the rows
 * belong to whoever owns them.
 *
 * <p>The startup half of D11 passes this check by construction: it validates
 * each active flow's <em>stored</em> document as that flow's next one, so the
 * saved and the stored answer are the same answer and nothing has changed
 * (FC-6).
 */
@FunctionalInterface
public interface DeclaredMasterFacts {

    /**
     * @param storedSide what the flow's stored document declares, empty where it
     *                   declares no master — including where the flow has no
     *                   stored document at all
     * @param hasPairs   whether the flow has at least one {@code entity_pair}
     *                   row. The condition is "is there anything to rebase", not
     *                   "was this flow ever started": a flow that stood active
     *                   and paired nothing may still have its master corrected,
     *                   and {@code flow.state} would add nothing, since the save
     *                   path already refuses an active flow
     */
    record Facts(Optional<SideLabel> storedSide, boolean hasPairs) {

        public Facts {
            Objects.requireNonNull(storedSide, "storedSide");
        }
    }

    /**
     * What a deployment with no store answers — and the honest answer for a
     * document nobody has attached to a flow: nothing is declared and nothing is
     * paired, so no change of a declared side is in front of us.
     */
    static DeclaredMasterFacts none() {
        return (context, flowId) -> new Facts(Optional.empty(), false);
    }

    /**
     * @param context the caller's own unit of work, handed down rather than
     *                held: the save path validates inside its transaction (D11),
     *                so an implementation reaching for the pooled context would
     *                take a second connection while the first is held — and at
     *                as many concurrent saves as the pool is wide, each waits on
     *                a connection nobody releases. It is also the weaker read:
     *                the stored document this compares against is the row that
     *                transaction is about to replace
     */
    Facts of(DSLContext context, UUID flowId);
}
