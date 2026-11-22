package org.tasksyncronizer.api;

/** Поверхность разбора инцидентов (OPS-17). */
public final class ConsoleHttpSurface implements DeployedHttpSurface {

    @Override
    public String enabledProperty() {
        return ConsoleProperties.ENABLED_PROPERTY;
    }

    @Override
    public String describe() {
        return "the operator console";
    }
}
