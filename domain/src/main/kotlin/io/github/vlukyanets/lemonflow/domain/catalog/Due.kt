package io.github.vlukyanets.lemonflow.domain.catalog

import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import java.time.LocalDate

/** Whether a catalog item is suggested for a day (PLAN-5, PLAN-8, CAT-10). */
object Due {

    /**
     * A recurring item is due by its recurrence. A one-off item with a date is due from that
     * date on while it waits in the backlog, so a missed one keeps being suggested until it is
     * planned or done. Occasional items ([ItemKind.TIME_BOX]) are never suggested.
     */
    fun isDue(kind: ItemKind, state: ItemState, recurrence: Recurrence?, date: LocalDate?, on: LocalDate): Boolean = when (kind) {
        ItemKind.RECURRING -> recurrence?.isDue(on) == true
        ItemKind.ONE_OFF -> state == ItemState.BACKLOG && date != null && date <= on
        ItemKind.TIME_BOX -> false
    }

    /**
     * CAT-13: a one-off item waiting in the backlog with a date from tomorrow on, [today] being the
     * logical day. Tomorrow's are also suggested on Tomorrow (PLAN-8); today's and missed ones are
     * suggested on Today instead.
     */
    fun isUpcoming(kind: ItemKind, state: ItemState, date: LocalDate?, today: LocalDate): Boolean =
        kind == ItemKind.ONE_OFF && state == ItemState.BACKLOG && date != null && date > today
}
