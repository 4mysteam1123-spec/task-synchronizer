package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the {@code Products} document says: the checks live in
 * {@link FlowShapeTest}, and this class says which flow they are aimed at.
 */
class ProductsFlowShapeTest extends FlowShapeTest {

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.productsDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.SELECTION;
    }

    @Override
    String readReadme() {
        return ShippedFlow.flowReadme();
    }

    @Override
    String teamProject() {
        return "Products";
    }

    /** The seven work item types of the {@code Products} team project (TSP-16). */
    @Override
    List<String> workItemTypes() {
        return List.of("Product or Program", "Major Version", "Product Release", "Application",
                "Milestone", "Certificate of Compatibility", "Service");
    }

    @Override
    Map<String, List<String>> takenOutRules() {
        Map<String, List<String>> rules = new LinkedHashMap<>();
        rules.put("снятый статус", List.of("'Removed'"));
        // `PRL` spells being taken out differently, and the rule names the type
        // rather than spreading one type's status over all seven.
        rules.put("снятие у `PRL`",
                List.of("'Out of acceptance scope'", "'Product Release'"));
        return rules;
    }
}
