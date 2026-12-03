package com.kkokkkok.backend.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.Test;

/** The same cases as kkokkkok-multi-research-poc test/priority.test.mjs: the two are kept alike. */
class CumulativePriorityTest {
    private static final UUID A = id(1), B = id(2), C = id(3), D = id(4), E = id(5);
    private static UUID id(int number) { return UUID.fromString("aaaaaaaa-0000-4000-8000-00000000000" + number); }

    /** A score from places: a place counts while a photo of it is left; the value is what it adds. */
    private static ToDoubleFunction<Set<UUID>> scorer(Map<List<UUID>, Integer> places) {
        return edited -> places.entrySet().stream()
                .filter(place -> place.getKey().stream().anyMatch(photo -> !edited.contains(photo)))
                .mapToInt(Map.Entry::getValue).sum();
    }

    @Test void aPlaceTwoPhotosShowIsChosenTogetherAndSharesTheDrop() {
        var result = CumulativePriority.choose(List.of(List.of(A, B), List.of(C)), scorer(Map.of(List.of(A, B), 40, List.of(C), 10)));
        assertEquals(50, result.before());
        assertEquals(0, result.after());
        assertEquals(List.of(new CumulativePriority.Pick(A, 20, 20), new CumulativePriority.Pick(B, 20, 20),
                new CumulativePriority.Pick(C, 10, 10)), result.picks());
    }

    @Test void noMoreThanThreePhotosAndNoneThatAddsNothing() {
        var result = CumulativePriority.choose(List.of(List.of(A), List.of(B), List.of(C), List.of(D), List.of(E)),
                scorer(Map.of(List.of(A), 30, List.of(B), 20, List.of(C), 10, List.of(D), 5, List.of(E), 0)));
        assertEquals(List.of(A, B, C), result.picks().stream().map(CumulativePriority.Pick::id).toList());
        assertEquals(65, result.before());
        assertEquals(5, result.after());
    }

    @Test void fewerPhotosWhenMoreWouldNotLowerTheScoreFurther() {
        var result = CumulativePriority.choose(List.of(List.of(A), List.of(B, C, D, E)),
                scorer(Map.of(List.of(A), 30, List.of(B, C, D, E), 50)));
        assertEquals(List.of(new CumulativePriority.Pick(A, 30, 30)), result.picks());
    }

    @Test void nothingToChooseWhenNoEditLowersTheScore() {
        assertEquals(new CumulativePriority.Result(42, 42, List.of()), CumulativePriority.choose(List.of(List.of(A)), edited -> 42));
    }

    @Test void wholePointsAddUpToTheRoundedDrop() {
        assertArrayEquals(new int[]{1, 1, 0}, CumulativePriority.apportion(new double[]{1, 1, 1}, 2));
        assertArrayEquals(new int[]{1, 2, 0}, CumulativePriority.apportion(new double[]{0.2, 0.7, 0.1}, 3));
        assertArrayEquals(new int[]{0, 0}, CumulativePriority.apportion(new double[]{1, 2}, 0));
    }

    @Test void levelsAsASinglePhotoResultShowsThem() {
        assertEquals(List.of("high", "caution", "low", "not_assessed"),
                List.of(1.0, 0.6, 0.2, 0.0).stream().map(CumulativePriority::riskLevel).toList());
    }
}
