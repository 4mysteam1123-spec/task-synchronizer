package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.flowconfig.SideLabel;

/**
 * The things a coverage report has to say out loud, because its numbers are
 * silent about them and the silence reads as the opposite: four on every
 * report (COV-17), and one more on a report over a side the flow did not poll
 * when the pass was computed (COV-20).
 *
 * <p>An enum with its own text rather than a code the reader words: a shell
 * that composed these sentences would be stating a fact of its own about the
 * platform, which is the one thing it does not do (D133, D135, UI-5). The
 * surface hands them down; the screen prints them.
 *
 * <p>The third is the most expensive: "covered" reads as "the selection is
 * covered", when what was covered is the subset the declared scope let through.
 */
public enum CoverageCaveat {

    /**
     * Coverage promises nothing about whether the receiving system will accept
     * the patch: the platform reads no external system's schema (D9 and D10 are
     * withdrawn), and the field catalogue is an operator's artifact that
     * renders no verdict about any document (D134).
     */
    SAYS_NOTHING_ABOUT_WHETHER_THE_PATCH_IS_ACCEPTED(
            "Покрытие ничего не обещает о том, примет ли приёмная система патч: схем внешних"
                    + " систем платформа не читает, а каталог полей вердикта о документе не выносит."),

    /** It is a statement about the data as it stood when the enumeration ran. */
    SPEAKS_OF_THE_DATA_AT_THE_TIME_OF_THE_PASS(
            "Отчёт утверждает о данных на момент перечисления, а не на момент чтения."),

    /** Only what the declared scope let through was enumerated. */
    COVERS_ONLY_THE_DECLARED_SCOPE(
            "Перечислено только то, что попало в объявленный скоуп: «покрыто» значит «покрыто"
                    + " подмножество, пропущенное скоупом», а не «покрыта выборка»."),

    /** A value may have a correspondence, and the correspondence may be wrong. */
    COVERAGE_IS_NOT_CORRECTNESS(
            "Покрытие не есть корректность: у значения может быть строка соответствия, и она"
                    + " может быть неверной."),

    /**
     * The side enumerated is one the flow did not poll (COV-20, FC-10): the
     * report is computed as usual — its coverage is wanted most just before
     * polling is turned back on — and what it counts is what would travel
     * once it is. Said only on such a report, once, and unlike the four above
     * it names the side, which is why it is worded through
     * {@link #textFor}. Not a verdict about the document (D133).
     *
     * <p>Worded about the document the pass was computed against and never in
     * the present tense: the flag is read from that document (COV-3), turning
     * polling back on after a finished pass is the ordinary next edit, and a
     * sentence saying what the flow does "today" would then be false beside
     * correspondences resolved against the current dictionary.
     */
    SIDE_IS_NOT_POLLED(
            "В документе, против которого посчитан проход, сторона %s не опрашивалась (polled: false),"
                    + " и по нему из неё не переносилось ничего: посчитанное относится к тому, что"
                    + " из неё повезёт поток с включённым опросом.");

    private final String text;

    CoverageCaveat(String text) {
        this.text = text;
    }

    public String text() {
        return text;
    }

    /**
     * The sentence as a report over {@code side} says it — the side named where
     * the caveat names one, and the text as it is everywhere else.
     */
    public String textFor(SideLabel side) {
        return String.format(text, side.name());
    }
}
