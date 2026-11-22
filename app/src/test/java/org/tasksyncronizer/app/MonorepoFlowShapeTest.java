package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the {@code Monorepo} document says (TSMR-2, TSMR-4): the checks live in
 * {@link FlowShapeTest}, and this class says which flow they are aimed at.
 */
class MonorepoFlowShapeTest extends FlowShapeTest {

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.monorepoDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.MONOREPO_SELECTION;
    }

    @Override
    String readReadme() {
        return ShippedFlow.monorepoReadme();
    }

    @Override
    String teamProject() {
        return "Monorepo";
    }

    /** The seven work item types of the {@code Monorepo} team project (TSMR-2). */
    @Override
    List<String> workItemTypes() {
        return List.of("User Story", "Epic", "Feature", "Service Desk Request",
                "Task", "Bug", "Issue");
    }

    /**
     * One rule, and it names the three types that declare the status (TSMR-4).
     *
     * <p>Written on the bare status it would never fire for the other four —
     * {@code Service Desk Request}, {@code Task}, {@code Bug} and {@code Issue}
     * declare no {@code Removed} at all — while looking exactly like a rule that
     * works. Nothing would report the day one of them gained such a status: no
     * suppression happened, the record was created, there was no refusal.
     */
    @Override
    Map<String, List<String>> takenOutRules() {
        Map<String, List<String>> rules = new LinkedHashMap<>();
        rules.put("снятый статус у трёх типов из семи",
                List.of("'Removed'", "'User Story'", "'Epic'", "'Feature'"));
        return rules;
    }
}
