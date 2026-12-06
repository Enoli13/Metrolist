package com.metrolist.shared.ui.wrapped

import androidx.compose.runtime.Composable
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.wrapped_last_30_days_title
import com.metrolist.shared.generated.resources.wrapped_period_last_30_days
import com.metrolist.shared.generated.resources.wrapped_period_last_month
import com.metrolist.shared.generated.resources.wrapped_period_last_year
import com.metrolist.shared.generated.resources.wrapped_period_this_month
import com.metrolist.shared.generated.resources.wrapped_period_this_year
import com.metrolist.shared.generated.resources.wrapped_year
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.statistics.StatisticsDateRange
import com.metrolist.shared.ui.statistics.rememberStatisticsFormatter
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The span a Wrapped recap covers. Wrapped is available all year; December still defaults to the yearly recap. */
internal enum class WrappedPeriod(
    val label: StringResource,
) {
    THIS_MONTH(Res.string.wrapped_period_this_month),
    LAST_MONTH(Res.string.wrapped_period_last_month),
    LAST_30_DAYS(Res.string.wrapped_period_last_30_days),
    THIS_YEAR(Res.string.wrapped_period_this_year),
    LAST_YEAR(Res.string.wrapped_period_last_year),
    ;

    val yearly: Boolean get() = this == THIS_YEAR || this == LAST_YEAR

    fun range(today: LocalDate): StatisticsDateRange {
        val monthStart = LocalDate(today.year, today.month, 1)
        return when (this) {
            THIS_MONTH -> {
                StatisticsDateRange(monthStart, today)
            }

            LAST_MONTH -> {
                val start = monthStart.minus(1, DateTimeUnit.MONTH)
                StatisticsDateRange(start, monthStart.minus(1, DateTimeUnit.DAY))
            }

            LAST_30_DAYS -> {
                StatisticsDateRange(today.minus(29, DateTimeUnit.DAY), today)
            }

            THIS_YEAR -> {
                StatisticsDateRange(LocalDate(today.year, 1, 1), today)
            }

            LAST_YEAR -> {
                val start = LocalDate(today.year - 1, 1, 1)
                StatisticsDateRange(start, start.plus(1, DateTimeUnit.YEAR).minus(1, DateTimeUnit.DAY))
            }
        }
    }

    companion object {
        fun default(today: LocalDate): WrappedPeriod = if (today.month == Month.DECEMBER) THIS_YEAR else THIS_MONTH
    }
}

/** The period chosen in Statistics for the next Wrapped opening, or the seasonal default. */
internal fun selectedWrappedPeriod(today: LocalDate): WrappedPeriod =
    WrappedPeriod.entries.firstOrNull { it.name == Settings.shared.wrappedPeriod } ?: WrappedPeriod.default(today)

@Composable
internal fun wrappedTitle(
    period: WrappedPeriod,
    range: StatisticsDateRange,
): String {
    val formatter = rememberStatisticsFormatter()
    return when {
        period.yearly -> stringResource(Res.string.wrapped_year, range.start.year.toString())
        period == WrappedPeriod.LAST_30_DAYS -> stringResource(Res.string.wrapped_last_30_days_title)
        else -> stringResource(Res.string.wrapped_year, "${formatter.month(range.start)} ${range.start.year}")
    }
}
