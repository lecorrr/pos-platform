package platform.pos.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RefundShareTest {

    @Test
    void theOddCentComesBackWithTheLastUnit() {
        // Three for 100 cents and 10 cents of tax.
        assertThat(RefundShare.of(100, 10, 3, 0, 1)).isEqualTo(new RefundShare(33, 3));
        assertThat(RefundShare.of(100, 10, 3, 1, 1)).isEqualTo(new RefundShare(33, 3));
        assertThat(RefundShare.of(100, 10, 3, 2, 1)).isEqualTo(new RefundShare(34, 4));
        assertThat(RefundShare.of(100, 10, 3, 0, 3).totalCents()).isEqualTo(110);
    }

    @ParameterizedTest(name = "{2} of {0} units, {1} refunded before")
    @CsvSource({"3, 0, 0", "3, 0, 4", "3, 2, 2", "3, -1, 1"})
    void refusesMoreThanWasSold(int sold, int alreadyRefunded, int quantity) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> RefundShare.of(100, 10, sold, alreadyRefunded, quantity))
                .withMessageContaining("Cannot refund " + quantity);
    }
}
