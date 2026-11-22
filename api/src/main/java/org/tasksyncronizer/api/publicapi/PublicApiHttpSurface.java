package org.tasksyncronizer.api.publicapi;

import org.tasksyncronizer.api.DeployedHttpSurface;

/** Публичная группа путей для других сервисов (PUB-1). */
public final class PublicApiHttpSurface implements DeployedHttpSurface {

    @Override
    public String enabledProperty() {
        return PublicApiProperties.ENABLED_PROPERTY;
    }

    @Override
    public String describe() {
        return "the public API";
    }
}
