package dev.codecircle.core.room;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RoomHelpersTest {

    @Test
    void codesUseOnlyUnambiguousCharacters() {
        RoomCodes codes = new RoomCodes(new Random(42));
        for (int i = 0; i < 1000; i++) {
            String c = codes.next();
            assertThat(c).hasSize(RoomCodes.LENGTH).doesNotContainPattern("[01OIL]");
        }
    }

    @Test
    void normalizeUppercasesAndTrims() {
        assertThat(RoomCodes.normalize("  abc234 ")).isEqualTo("ABC234");
    }

    @Test
    void pickerSkipsExcludedProblems() {
        var a = new ProblemPicker.Picked(1, "A", "a", 800);
        var b = new ProblemPicker.Picked(2, "B", "b", 900);

        assertThat(ProblemPicker.firstNotExcluded(List.of(a, b), Set.of("1A"))).contains(b);
        assertThat(ProblemPicker.firstNotExcluded(List.of(a, b), Set.of("1A", "2B"))).isEmpty();
    }
}
