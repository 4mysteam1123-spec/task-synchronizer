package org.tasksyncronizer.app;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogs;

/**
 * Читает каталоги нативных полей из места, объявленного развёртыванием (FLD-1,
 * Р4).
 *
 * <p>Безусловно, в отличие от бинов, которым нужна база: за каталогом не стоит
 * ни строки в таблице, ни состояния синхронизации — это файл, который оператор
 * кладёт на узел тем же способом, что и сам артефакт. Развёртывание, не
 * объявившее места, получает {@link FieldCatalogs#none()} и ведёт себя ровно
 * как до этой способности.
 *
 * <p>Читается один раз, при сборке контекста: перечитывание по запросу
 * означало бы, что подсказки меняются под аналитиком посреди правки документа,
 * а обновляется каталог тем же, чем ставится, — перезапуском узла.
 */
@Configuration
@EnableConfigurationProperties(FieldCatalogProperties.class)
class FieldCatalogConfiguration {

    @Bean
    FieldCatalogs fieldCatalogs(FieldCatalogProperties properties) {
        return FieldCatalogs.readFrom(properties.directory());
    }
}
