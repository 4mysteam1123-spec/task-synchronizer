package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.EnumTranslation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dictionaries over the real store, loaded lazily per canonical field and
 * discarded with the tick that loaded them (ENM-9).
 *
 * <p><b>Not caching across ticks is the feature, not a concession.</b> Adding a
 * value must reach a running flow without stopping it (ENM-7), and the only
 * reason the next tick sees it is that the previous tick carried nothing
 * forward — the same discipline by which both live handlers re-read the flow's
 * document every tick.
 *
 * <p>Lazily per field rather than the pair's whole dictionary, because a pair
 * may record a hundred and thirty-six canonical fields while a tick touches
 * twenty; and whole per field rather than per value, because a few hundred
 * records over a few dozen {@code enum} fields is thousands of point queries
 * under the flow's advisory lock.
 *
 * <p>The tick is identified by the {@link DSLContext} the job was handed — that
 * object's lifetime is exactly one job's — and the map is keyed
 * <em>weakly</em> by it for the same reason
 * {@code RegistryUserIdentityResolvers}'s is: this is a singleton bean, and a
 * thread-held latch would keep every worker's last finished job's values alive
 * for the life of the process.
 */
public final class StoredEnumDictionaries implements EnumDictionaries {

    private static final Logger LOG = LoggerFactory.getLogger(StoredEnumDictionaries.class);

    private final EnumDictionaryRepository repository;

    /**
     * The ticks currently in flight, by the context that identifies each. Each
     * tick holds the dictionaries handed out for it, so a side asked for twice
     * gets the same instance back and the map below it is shared rather than
     * rebuilt.
     */
    private final Map<DSLContext, Map<Addressed, EnumDictionary>> ticks =
            Collections.synchronizedMap(new WeakHashMap<>());

    public StoredEnumDictionaries(EnumDictionaryRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public EnumDictionary forSide(DSLContext pass, FlowConfigEnvelope flow, SideLabel side) {
        Objects.requireNonNull(pass, "pass");
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(side, "side");

        String connector = flow.connectorOf(side);
        ConnectorPair pair;
        try {
            pair = ConnectorPair.of(connector, flow.connectorOf(side.other()));
        } catch (IllegalArgumentException e) {
            // Both sides name one connector, so a row would hold that system's
            // values in both halves and nothing could tell them apart (ENM-6).
            // Such a flow declares its correspondences inline; answering empty
            // is what "no value is recorded for this pair" means, and the
            // field's onUnmapped policy takes it from there (D26).
            // The connector and not the refusal's own message: a log line
            // never carries an exception's text (see LogLinesCarryNoExceptionMessageTest),
            // and here it says nothing this line does not already say.
            LOG.debug("Flow's two sides both name connector '{}'; it addresses no pair dictionary",
                    connector);
            return EnumDictionary.empty();
        }

        Map<Addressed, EnumDictionary> latched =
                ticks.computeIfAbsent(pass, context -> new ConcurrentHashMap<>());
        return latched.computeIfAbsent(
                new Addressed(pair, connector),
                address -> dictionaryFor(pass, address, new ConcurrentHashMap<>()));
    }

    /**
     * One side's dictionary for one tick: a lookup per canonical field into a
     * map of translations loaded on first use.
     *
     * <p>The dictionary object itself is cached, not just the translations
     * behind it. A creation asks for both sides of the flow per record and the
     * link phase asks once per entity, and each of those calls used to build a
     * fresh lambda over a fresh key — an allocation per record per side, and two
     * passes per record through the one monitor the weak map is guarded by. The
     * shape now matches {@code RegistryUserIdentityResolvers}, whose cost per
     * record is one lookup and no allocation.
     */
    private EnumDictionary dictionaryFor(
            DSLContext pass, Addressed address, Map<String, EnumTranslation> byCanonField) {

        return canonField -> byCanonField.computeIfAbsent(
                canonField, field -> load(pass, address, field));
    }

    private EnumTranslation load(DSLContext pass, Addressed address, String canonField) {
        List<EnumDictionaryEntry> entries =
                repository.entriesOf(pass, address.pair(), canonField);
        if (entries.isEmpty()) {
            return EnumTranslation.empty();
        }
        Map<String, String> nativeToCanon = new LinkedHashMap<>();
        for (EnumDictionaryEntry entry : entries) {
            nativeToCanon.put(entry.nativeFor(address.pair(), address.connector()), entry.canonValue());
        }
        LOG.debug("Loaded {} value(s) of '{}' for {} as '{}' reads them",
                entries.size(), canonField, address.pair(), address.connector());
        return EnumTranslation.of(nativeToCanon);
    }

    /**
     * One pair as one side reads it. The connector is part of the key, not only
     * of the value: both sides of a flow are evaluated within one tick, and they
     * read the same row from opposite ends.
     */
    private record Addressed(ConnectorPair pair, String connector) {
    }
}
