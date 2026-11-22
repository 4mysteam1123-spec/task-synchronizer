package org.tasksyncronizer.core.mapping;

/**
 * Where the resolve functions say what they were <em>asked</em> about (COV-5).
 *
 * <p>Off by default, and the default is not a micro-optimization: a transfer
 * resolves the same handful of values for every record of a whole selection and
 * reads none of this. The one reader that does want it — a mapping coverage
 * pass — is enumerating a selection precisely in order to find out what values
 * occur in it.
 *
 * <p>Reported per call rather than drained per field, unlike {@link
 * ResolutionTrace}: an encounter already carries its own address, and a
 * coverage pass folds encounters into one accumulation per record rather than
 * attributing them to a field a reader happened to open.
 *
 * <p><b>An implementation of this must not decide anything.</b> It is handed
 * the question on the way in, while the registry is still about to answer it;
 * an implementation that consulted a registry here would be computing the
 * verdict this interface exists to defer.
 */
@FunctionalInterface
public interface EncounteredValues {

    void encountered(Encounter encounter);

    /** What a transfer runs with: nothing is kept and nothing is allocated. */
    static EncounteredValues ignored() {
        return Ignored.INSTANCE;
    }

    /** A named singleton rather than a lambda, so that a computation can test for it. */
    final class Ignored implements EncounteredValues {

        private static final Ignored INSTANCE = new Ignored();

        private Ignored() {
        }

        @Override
        public void encountered(Encounter encounter) {
            // Deliberately nothing: a transfer asks no question this answers.
        }
    }
}
