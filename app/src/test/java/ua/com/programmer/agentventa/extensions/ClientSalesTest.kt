package ua.com.programmer.agentventa.extensions

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import ua.com.programmer.agentventa.data.local.entity.ClientSale

class ClientSalesTest {

    @Test
    fun `quantities lose trailing zeros`() {
        val cases = mapOf(
            2.0 to "2",
            1.5 to "1.5",
            0.125 to "0.125",
            10.0 to "10",
            1.2000001 to "1.2",
            -3.0 to "-3",
        )
        for ((value, expected) in cases) {
            assertThat(formatSaleQuantity(value)).isEqualTo(expected)
        }
    }

    @Test
    fun `sales join oldest first with a middle dot`() {
        val sales = listOf(
            ClientSale(clientGuid = "c", itemGuid = "p1", date = 300, quantity = 4.0),
            ClientSale(clientGuid = "c", itemGuid = "p1", date = 100, quantity = 2.0),
            ClientSale(clientGuid = "c", itemGuid = "p2", date = 200, quantity = 1.5),
        )

        val result = sales.salesByProduct()

        assertThat(result).containsExactly("p1", "2 · 4", "p2", "1.5")
    }

    @Test
    fun `sales with the same date are kept apart and ordered by document`() {
        val sales = listOf(
            ClientSale(clientGuid = "c", itemGuid = "p1", documentGuid = "b", date = 100, quantity = 4.0),
            ClientSale(clientGuid = "c", itemGuid = "p1", documentGuid = "a", date = 100, quantity = 2.0),
        )

        assertThat(sales.salesByProduct()).containsExactly("p1", "2 · 4")
    }

    @Test
    fun `no sales give no line`() {
        assertThat(emptyList<ClientSale>().salesByProduct()).isEmpty()
    }

    @Test
    fun `window goes the given days back`() {
        assertThat(clientSalesWindowStart(31L * 86_400_000, 30)).isEqualTo(86_400_000L)
        assertThat(clientSalesWindowStart(31L * 86_400_000, 10)).isEqualTo(21L * 86_400_000)
    }
}
