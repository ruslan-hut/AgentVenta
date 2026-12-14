package ua.com.programmer.agentventa.presentation.features.client

import android.content.res.Resources
import android.widget.TextView
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.data.local.entity.LClient
import ua.com.programmer.agentventa.extensions.visibleIf

/** Warning shown when 1C reports the client's overdue debt limit as exceeded; null otherwise. */
fun LClient.overdueDebtWarning(resources: Resources): String? = when {
    !debtOverdue -> null
    debtDays > 0 -> resources.getString(R.string.debt_overdue_warning, debtDays)
    else -> resources.getString(R.string.debt_overdue_warning_no_days)
}

/** Fills a warning line with [overdueDebtWarning] and hides it when there is nothing to warn about. */
fun TextView.showOverdueDebtWarning(client: LClient?) {
    val warning = client?.overdueDebtWarning(resources)
    text = warning.orEmpty()
    visibleIf(warning != null)
}
