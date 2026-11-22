package org.tasksyncronizer.api;

/** Поверхность управления жизненным циклом потока (FAPI-1). */
public final class FlowAdminHttpSurface implements DeployedHttpSurface {

    @Override
    public String enabledProperty() {
        return FlowAdminProperties.ENABLED_PROPERTY;
    }

    @Override
    public String describe() {
        return "the flow-admin surface";
    }
}
