package io.mtms.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.mtms.domain.AllocationMath.Span;
import io.mtms.domain.model.Allocations.Allocation;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("allocation arithmetic")
class AllocationMathTest {

  private static final UUID P = UUID.randomUUID();

  private static LocalDate d(String day) {
    return LocalDate.parse(day);
  }

  private static Allocation row(String from, String to, int percent) {
    return new Allocation(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), P, percent, d(from),
        to == null ? null : d(to), "", "Olga", Instant.now());
  }

  @Test
  @DisplayName("setting a share on part of a row splits it, and the days outside keep theirs")
  void splitsAroundTheChange() {
    List<Span> spans =
        AllocationMath.rewrite(
            List.of(row("2026-12-01", null, 50)), d("2026-12-14"), d("2027-01-31"), old -> 20, "");
    assertEquals(
        List.of(
            new Span(d("2026-12-01"), d("2026-12-13"), 50, ""),
            new Span(d("2026-12-14"), d("2027-01-31"), 20, ""),
            new Span(d("2027-02-01"), null, 50, "")),
        spans);
  }

  @Test
  @DisplayName("zero drops the days, and equal neighbours merge back into one row")
  void dropsAndMerges() {
    assertEquals(
        List.of(new Span(d("2026-12-01"), d("2026-12-13"), 50, "")),
        AllocationMath.rewrite(
            List.of(row("2026-12-01", null, 50)), d("2026-12-14"), null, old -> 0, ""));
    assertEquals(
        List.of(new Span(d("2026-12-01"), null, 50, "")),
        AllocationMath.rewrite(
            List.of(row("2026-12-01", "2026-12-13", 50), row("2026-12-20", null, 50)),
            d("2026-12-14"),
            d("2026-12-19"),
            old -> 50,
            ""));
  }

  @Test
  @DisplayName("a change adds to each day what that day had, where days differ")
  void addsPerDay() {
    List<Span> spans =
        AllocationMath.rewrite(
            List.of(row("2026-12-10", "2026-12-20", 30)), d("2026-12-01"), d("2026-12-31"),
            old -> old + 10, "");
    assertEquals(
        List.of(
            new Span(d("2026-12-01"), d("2026-12-09"), 10, ""),
            new Span(d("2026-12-10"), d("2026-12-20"), 40, ""),
            new Span(d("2026-12-21"), d("2026-12-31"), 10, "")),
        spans);
  }

  @Test
  @DisplayName("the peak is the busiest day, the least the thinnest; 100% exactly is not over")
  void peakAndLeast() {
    List<Allocation> elsewhere = List.of(row("2026-12-01", "2026-12-15", 60), row("2026-12-16", null, 30));
    List<Span> here = List.of(new Span(d("2026-12-10"), null, 40, ""));
    assertEquals(100, AllocationMath.peak(elsewhere, here, d("2026-12-10"), null));
    assertEquals(70, AllocationMath.peak(elsewhere, here, d("2026-12-16"), d("2026-12-31")));
    assertEquals(30, AllocationMath.least(elsewhere, d("2026-12-10"), d("2026-12-20")));
    assertEquals(0, AllocationMath.least(elsewhere, d("2026-11-20"), d("2026-12-05")));
  }
}
