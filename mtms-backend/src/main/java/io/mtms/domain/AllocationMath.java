package io.mtms.domain;

import io.mtms.domain.model.Allocations.Allocation;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.function.IntUnaryOperator;

/**
 * Arithmetic on allocation rows, kept pure so the rules can be tested without a database.
 *
 * <p>A person's share of a project is a step function of the day: rows are runs of days with a
 * percent, open-ended when {@code toDate} is null. A change ("30% from 14 Dec to 31 Jan") is
 * applied by cutting the existing rows at the change's edges and rewriting the days inside, so
 * the days outside keep exactly what they had.
 */
public final class AllocationMath {

  private AllocationMath() {}

  /** A run of days with a percent, before it is given an id and stamped. */
  public record Span(LocalDate from, LocalDate to, int percent, String note) {}

  /** Stands for "no end" when comparing; never stored. */
  private static final LocalDate END = LocalDate.of(9999, 12, 31);

  private static LocalDate end(LocalDate to) {
    return to == null ? END : to;
  }

  private static LocalDate stored(LocalDate to) {
    return to == null || to.equals(END) ? null : to;
  }

  /** The percent one project's rows hold on {@code day}. */
  public static int on(Collection<Allocation> rows, LocalDate day) {
    return rows.stream().filter(row -> row.covers(day)).mapToInt(Allocation::percent).sum();
  }

  /**
   * One project's rows after {@code change} is applied to every day from {@code from} to {@code
   * to} (null: no end): {@code change} maps the percent that day held to the percent it holds
   * now. Days outside the range keep their rows. Zero-percent days are dropped, and neighbouring
   * spans with the same percent and note are merged.
   */
  public static List<Span> rewrite(
      Collection<Allocation> rows,
      LocalDate from,
      LocalDate to,
      IntUnaryOperator change,
      String note) {

    LocalDate last = end(to);
    List<Span> spans = new ArrayList<>();
    // Outside the range: the parts of each row before `from` and after `to`, as they were.
    for (Allocation row : rows) {
      LocalDate rowEnd = end(row.toDate());
      if (row.fromDate().isBefore(from)) {
        LocalDate cut = rowEnd.isBefore(from) ? rowEnd : from.minusDays(1);
        spans.add(new Span(row.fromDate(), cut, row.percent(), row.note()));
      }
      if (rowEnd.isAfter(last)) {
        LocalDate start = row.fromDate().isAfter(last) ? row.fromDate() : last.plusDays(1);
        spans.add(new Span(start, rowEnd, row.percent(), row.note()));
      }
    }
    // Inside the range: one span per stretch where the old percent is constant.
    for (LocalDate[] piece : pieces(rows, from, last)) {
      int before = 0;
      String keptNote = note;
      for (Allocation row : rows) {
        if (row.covers(piece[0])) {
          before += row.percent();
        }
      }
      int after = change.applyAsInt(before);
      if (after > 0) {
        spans.add(new Span(piece[0], piece[1], after, keptNote));
      }
    }
    return merge(spans);
  }

  /**
   * The highest total across every project on any day from {@code from} to {@code to}: {@code
   * others} are the person's rows on every other project, {@code replacement} what the project
   * being changed will hold.
   */
  public static int peak(
      Collection<Allocation> others, List<Span> replacement, LocalDate from, LocalDate to) {
    LocalDate last = end(to);
    TreeSet<LocalDate> edges = new TreeSet<>();
    edges.add(from);
    for (Allocation row : others) {
      edges.add(row.fromDate());
      if (row.toDate() != null) {
        edges.add(row.toDate().plusDays(1));
      }
    }
    for (Span span : replacement) {
      edges.add(span.from());
      if (stored(span.to()) != null) {
        edges.add(span.to().plusDays(1));
      }
    }
    int peak = 0;
    for (LocalDate day : edges.subSet(from, true, last, true)) {
      int total = on(others, day);
      for (Span span : replacement) {
        if (!day.isBefore(span.from()) && !day.isAfter(end(span.to()))) {
          total += span.percent();
        }
      }
      peak = Math.max(peak, total);
    }
    return peak;
  }

  /** The least a set of rows holds on any day from {@code from} to {@code to}. */
  public static int least(Collection<Allocation> rows, LocalDate from, LocalDate to) {
    int least = Integer.MAX_VALUE;
    for (LocalDate[] piece : pieces(rows, from, end(to))) {
      least = Math.min(least, on(rows, piece[0]));
    }
    return least == Integer.MAX_VALUE ? 0 : least;
  }

  /** Splits [from, last] at every row edge inside it, so each piece has one constant percent. */
  private static List<LocalDate[]> pieces(Collection<Allocation> rows, LocalDate from, LocalDate last) {
    TreeSet<LocalDate> starts = new TreeSet<>();
    starts.add(from);
    for (Allocation row : rows) {
      if (row.fromDate().isAfter(from) && !row.fromDate().isAfter(last)) {
        starts.add(row.fromDate());
      }
      if (row.toDate() != null) {
        LocalDate next = row.toDate().plusDays(1);
        if (next.isAfter(from) && !next.isAfter(last)) {
          starts.add(next);
        }
      }
    }
    List<LocalDate> ordered = new ArrayList<>(starts);
    List<LocalDate[]> pieces = new ArrayList<>();
    for (int i = 0; i < ordered.size(); i++) {
      LocalDate pieceEnd = i + 1 < ordered.size() ? ordered.get(i + 1).minusDays(1) : last;
      pieces.add(new LocalDate[] {ordered.get(i), pieceEnd});
    }
    return pieces;
  }

  private static List<Span> merge(List<Span> spans) {
    List<Span> sorted = new ArrayList<>(spans);
    sorted.sort(Comparator.comparing(Span::from));
    List<Span> merged = new ArrayList<>();
    for (Span span : sorted) {
      Span previous = merged.isEmpty() ? null : merged.get(merged.size() - 1);
      if (previous != null
          && previous.percent() == span.percent()
          && previous.note().equals(span.note())
          && end(previous.to()).plusDays(1).equals(span.from())) {
        merged.set(merged.size() - 1, new Span(previous.from(), span.to(), span.percent(), span.note()));
      } else {
        merged.add(span);
      }
    }
    return merged.stream()
        .map(span -> new Span(span.from(), stored(span.to()), span.percent(), span.note()))
        .toList();
  }
}
