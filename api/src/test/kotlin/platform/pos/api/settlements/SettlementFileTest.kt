package platform.pos.api.settlements

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate

class SettlementFileTest {
    private val header = "processor_ref,settled_on,amount,fee"

    @Test
    fun `amounts are read to the cent, below zero for a refund`() {
        val file = SettlementFile.parse(
            "\uFEFF$header\r\npay_000001,2026-12-01,1234.05,0.30\r\npay_000002,2026-12-01,-5.00,-0.10\r\n",
        )

        assertThat(file.settledOn).isEqualTo(LocalDate.of(2026, 12, 1))
        assertThat(file.payments.map { it.processorRef }).containsExactly("pay_000001", "pay_000002")
        assertThat(file.payments.map { it.amountCents }).containsExactly(123_405, -500)
        assertThat(file.payments.map { it.feeCents }).containsExactly(30, -10)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "ref,day,amount,fee                                     | The first line has to be",
            "HEADER                                                 | There are no payments",
            "HEADER;pay_000001,2026-12-01,1.00                      | Line 2 has 3 fields instead of 4",
            "HEADER;pay 1,2026-12-01,1.00,0.10                      | Line 2: 'pay 1' is no payment reference",
            "HEADER;pay_000001,12/01/2026,1.00,0.10                 | Line 2: '12/01/2026' is no day",
            "HEADER;pay_000001,2026-12-01,1.0,0.10                  | Line 2: '1.0' is no amount",
            "HEADER;pay_000001,2026-12-01,1,0.10                    | Line 2: '1' is no amount",
            "HEADER;pay_000001,2026-12-01,1.00,free                 | Line 2: 'free' is no amount",
            "HEADER;pay_000001,2026-12-01,1.00,0.10;pay_000001,2026-12-01,1.00,0.10 | Line 3: pay_000001 is in the file twice",
            "HEADER;pay_000001,2026-12-01,1.00,0.10;pay_000002,2026-12-02,1.00,0.10 | more than one day: 2026-12-01, 2026-12-02",
            "HEADER;;pay_000001,2026-12-01,1.00,0.10                | Line 2 has 1 fields",
        ],
    )
    fun `anything odd refuses the whole file, and says where`(content: String, problem: String) {
        assertThatThrownBy { SettlementFile.parse(content.replace("HEADER", header).replace(';', '\n')) }
            .isInstanceOf(SettlementFile.Unreadable::class.java)
            .hasMessageContaining(problem)
    }
}
