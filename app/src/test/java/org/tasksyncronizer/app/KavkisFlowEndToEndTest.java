package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * What {@link FlowRunCheck} needs to know about the flow over the {@code KAVKIS}
 * team project, and nothing else.
 *
 * <p>The three scenarios are the pair's rather than this flow's — the status key
 * (TSK-7.1), the type outside the inline table (TSK-6.1) and the empty pair
 * dictionary (TSK-6) — so they live in the shared check and this class supplies
 * only what differs: the project, the area, and which types stand for the two
 * fixtures. Written out here instead, the neighbouring flow's copies would drift
 * from these on the first edit to either, and each would go on passing about a
 * slightly different claim.
 *
 * <p>What <em>is</em> this flow's own — that the inline table carries «Сфера»'s
 * type codes rather than the registry's template labels, and that the status key
 * stays two-part — needs no run: it is read off the shipped document, and it is
 * in {@link KavkisFlowShapeTest}.
 */
class KavkisFlowEndToEndTest extends FlowRunCheck {

    @Override
    ObjectNode document() {
        return ShippedFlow.kavkisDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.KAVKIS_SELECTION;
    }

    @Override
    String teamProject() {
        return "KAVKIS";
    }

    @Override
    String areaPath() {
        return "KAVKIS\\Общая";
    }

    @Override
    String spaceCode() {
        return "SPACE-KAVKIS";
    }

    /**
     * {@code Task} and {@code Bug} in {@code Active}: both names are also
     * declared by the neighbouring projects' cards, which is exactly why the
     * native half of the dictionary row must carry no project discriminator
     * (TSK-7) — `Task/Active` here and `Task/Active` there are one row.
     */
    @Override
    OneStateInTwoTypes oneStateInTwoTypes() {
        return new OneStateInTwoTypes("Task", "Bug", "Active",
                "task.inProgress", "bug.inProgress");
    }

    @Override
    String typeOutsideTheTypeTable() {
        return "Feature";
    }
}
