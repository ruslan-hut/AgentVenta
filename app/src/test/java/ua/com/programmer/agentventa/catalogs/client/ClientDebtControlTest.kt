package ua.com.programmer.agentventa.catalogs.client

import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.data.local.database.AppDatabase
import ua.com.programmer.agentventa.data.local.entity.Client
import ua.com.programmer.agentventa.data.local.entity.LClient
import ua.com.programmer.agentventa.presentation.features.client.ClientListAdapter
import ua.com.programmer.agentventa.presentation.features.client.overdueDebtWarning
import ua.com.programmer.agentventa.utility.XMap

/** Debt control fields of a client: parsing from 1C, storage, and the overdue warning. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ClientDebtControlTest {

    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun `fields are parsed from client data`() {
        val client = Client.build(clientData("debt_control" to 1, "debt_days" to 12, "debt_overdue" to 1))

        assertThat(client.debtControl).isEqualTo(1)
        assertThat(client.debtDays).isEqualTo(12)
        assertThat(client.debtOverdue).isEqualTo(1)
    }

    @Test
    fun `missing fields read as zero`() {
        val client = Client.build(clientData())

        assertThat(client.debtControl).isEqualTo(0)
        assertThat(client.debtDays).isEqualTo(0)
        assertThat(client.debtOverdue).isEqualTo(0)
    }

    @Test
    fun `client list and card queries carry the flags`() = runBlocking<Unit> {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.dataExchangeDao().upsertClientList(listOf(
            Client(databaseId = "account", guid = "c1", description = "Shop", descriptionLc = "shop",
                debtControl = 1, debtDays = 12, debtOverdue = 1),
            Client(databaseId = "account", guid = "c2", description = "Kiosk", descriptionLc = "kiosk"),
        ))

        val list = db.clientDao().getClients("account", "", "", "").first().associateBy { it.guid }
        val card = db.clientDao().getClientInfo("account", "c1", "").first()

        assertThat(list.getValue("c1").debtOverdue).isTrue()
        assertThat(list.getValue("c1").debtDays).isEqualTo(12)
        assertThat(list.getValue("c2").debtControl).isFalse()
        assertThat(list.getValue("c2").debtOverdue).isFalse()
        assertThat(card!!.debtControl).isTrue()
        assertThat(card.debtDays).isEqualTo(12)
        db.close()
    }

    @Test
    fun `warning only for an exceeded limit`() {
        val res = context.resources

        assertThat(LClient(debtOverdue = true, debtDays = 12).overdueDebtWarning(res))
            .isEqualTo(res.getString(R.string.debt_overdue_warning, 12))
        assertThat(LClient(debtOverdue = true).overdueDebtWarning(res))
            .isEqualTo(res.getString(R.string.debt_overdue_warning_no_days))
        assertThat(LClient(debtControl = true, debtDays = 40).overdueDebtWarning(res)).isNull()
        assertThat(LClient().overdueDebtWarning(res)).isNull()
    }

    @Test
    fun `client list row shows the warning only for overdue clients`() {
        val overdue = bindRow(LClient(guid = "c1", description = "Shop", debtOverdue = true, debtDays = 12))
        val fine = bindRow(LClient(guid = "c2", description = "Kiosk", debtControl = true, debtDays = 3))

        assertThat(overdue.visibility).isEqualTo(View.VISIBLE)
        assertThat(overdue.text.toString()).isEqualTo(context.getString(R.string.debt_overdue_warning, 12))
        assertThat(fine.visibility).isEqualTo(View.GONE)
    }

    private fun bindRow(client: LClient): TextView {
        val themed = ContextThemeWrapper(context, R.style.AppTheme)
        val adapter = ClientListAdapter {}
        adapter.submitList(listOf(client))
        val holder = adapter.onCreateViewHolder(FrameLayout(themed), 0)
        adapter.onBindViewHolder(holder, 0)
        return holder.itemView.findViewById(R.id.item_debt_overdue)
    }

    private fun clientData(vararg extra: Pair<String, Any>): XMap {
        val map = mutableMapOf<String, Any>(
            "value_id" to "client",
            "guid" to "c1",
            "description" to "Shop",
        )
        map.putAll(extra)
        return XMap(map).apply { setDatabaseId("account") }
    }
}
