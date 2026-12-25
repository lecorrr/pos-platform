package platform.pos.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class CentsTest {

    @Test
    void leftOverCentsGoToThePartsThatLostMost() {
        // Exact shares: 3.33, 5.56, 1.11.
        assertThat(Cents.split(10, new long[] {3, 5, 1})).containsExactly(3, 6, 1);
    }

    @Test
    void amongEqualPartsTheFirstOnesGetTheCents() {
        assertThat(Cents.split(5, new long[] {1, 1, 1})).containsExactly(2, 2, 1);
    }

    @Test
    void aPartThatWeighsNothingGetsNothing() {
        assertThat(Cents.split(7, new long[] {0, 2, 0, 1})).containsExactly(0, 5, 0, 2);
    }

    @Test
    void nothingCanBeSplitOverNothing() {
        assertThat(Cents.split(0, new long[] {0, 0})).containsExactly(0, 0);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> Cents.split(1, new long[] {0, 0}))
                .withMessageContaining("Cannot split 1 cents");
    }

    @Test
    void overflowIsAnErrorAndNotAWrongPrice() {
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> Cents.atRate(Long.MAX_VALUE / 2, 100));
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> Cents.split(Long.MAX_VALUE / 2, new long[] {3, 5}));
    }
}
