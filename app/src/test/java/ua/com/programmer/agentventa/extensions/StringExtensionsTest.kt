package ua.com.programmer.agentventa.extensions

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StringExtensionsTest {

    @Test
    fun `sum in kopecks does not lose a kopeck to floating point`() {
        assertThat("19.99".toInt100()).isEqualTo(1999)
        assertThat("1.10".toInt100()).isEqualTo(110)
        assertThat("100".toInt100()).isEqualTo(10000)
    }

    @Test
    fun `PIN shows only its last four characters`() {
        assertThat("1234567890".maskedPin()).isEqualTo("••••7890")
        assertThat("12345".maskedPin()).isEqualTo("••••2345")
    }

    @Test
    fun `short PIN is hidden entirely and an unset one stays empty`() {
        assertThat("1234".maskedPin()).isEqualTo("••••")
        assertThat("".maskedPin()).isEmpty()
    }

    @Test
    fun `text that is not a number gives zero`() {
        assertThat("".toInt100()).isEqualTo(0)
        assertThat("abc".toInt100()).isEqualTo(0)
    }
}
