package io.mtms.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Tickets: a discussion thread that can be tracked — a type, a stage, an assignee and dates.
 *
 * <p>A ticket <em>is</em> a thread. The topic and comments live in {@link Discussions}; this holds
 * only what makes it trackable, stored on the same row. Defects are one type of ticket.
 */
public final class Tickets {

  private Tickets() {}

  public enum Type {
    QUESTION("question", "Question"),
    ISSUE("issue", "Issue"),
    DELAY("delay", "Delay"),
    REDESIGN("redesign", "Redesign"),
    DEFECT("defect", "Defect");

    private final String wire;
    private final String label;

    Type(String wire, String label) {
      this.wire = wire;
      this.label = label;
    }

    public String wire() {
      return wire;
    }

    public String label() {
      return label;
    }

    public static Type fromWire(String wire) {
      String value = wire == null ? "" : wire.trim().toLowerCase(Locale.ROOT);
      for (Type type : values()) {
        if (type.wire.equals(value)) {
          return type;
        }
      }
      throw new IllegalArgumentException("Unknown ticket type: " + wire);
    }
  }

  /** What a stage means, whatever it is called. */
  public enum Category {
    /** Raised, not yet picked up. New tickets start in the first open stage. */
    OPEN("open"),
    /** Being worked on. */
    ACTIVE("active"),
    /** Finished, one way or another. Entering one stamps the ticket resolved. */
    CLOSED("closed");

    private final String wire;

    Category(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    public static Category fromWire(String wire) {
      String value = wire == null ? "" : wire.trim().toLowerCase(Locale.ROOT);
      for (Category category : values()) {
        if (category.wire.equals(value)) {
          return category;
        }
      }
      throw new IllegalArgumentException("Unknown stage category: " + wire);
    }
  }

  public record Stage(
      UUID id,
      UUID projectId,
      String label,
      Category category,
      int orderIndex,
      Instant archivedAt,
      Instant createdAt) {

    public boolean isArchived() {
      return archivedAt != null;
    }

    public Stage edited(String newLabel, Category newCategory) {
      return new Stage(id, projectId, newLabel, newCategory, orderIndex, archivedAt, createdAt);
    }

    public Stage at(int newOrder) {
      return new Stage(id, projectId, label, category, newOrder, archivedAt, createdAt);
    }

    public Stage archived(Instant at) {
      return new Stage(id, projectId, label, category, orderIndex, at, createdAt);
    }
  }

  /** The stages every project starts with. */
  public record StageTemplate(String label, Category category) {}

  public static final List<StageTemplate> DEFAULT_STAGES =
      List.of(
          new StageTemplate("Open", Category.OPEN),
          new StageTemplate("In progress", Category.ACTIVE),
          new StageTemplate("Resolved", Category.CLOSED),
          new StageTemplate("Won't fix", Category.CLOSED));

  public static List<Stage> defaultStages(UUID projectId, Instant now) {
    List<Stage> stages = new ArrayList<>();
    for (int i = 0; i < DEFAULT_STAGES.size(); i++) {
      StageTemplate template = DEFAULT_STAGES.get(i);
      stages.add(
          new Stage(UUID.randomUUID(), projectId, template.label(), template.category(), i, null, now));
    }
    return stages;
  }

  public static final List<String> DEFAULT_DELAY_CAUSES =
      List.of("Dependency", "Environment", "CIQ / input", "Defect", "Resources", "Redesign", "Other");

  public record Settings(UUID projectId, List<String> delayCauses) {

    public Settings {
      delayCauses = delayCauses == null || delayCauses.isEmpty() ? DEFAULT_DELAY_CAUSES : List.copyOf(delayCauses);
    }

    public static Settings defaults(UUID projectId) {
      return new Settings(projectId, DEFAULT_DELAY_CAUSES);
    }
  }

  /**
   * The trackable part of one thread.
   *
   * @param number the project's own running number, "#12".
   * @param delayDays for a delay: how many days it costs.
   * @param ticketKey for a defect: the key in the team's external tracker, if one was raised.
   */
  public record Ticket(
      UUID threadId,
      UUID projectId,
      int number,
      Type type,
      UUID stageId,
      UUID assigneeId,
      String severity,
      LocalDate dueDate,
      Instant resolvedAt,
      Integer delayDays,
      String cause,
      String ticketKey,
      String childReqId,
      String phase) {

    public Ticket withStage(UUID nextStage, Instant nextResolvedAt) {
      return new Ticket(threadId, projectId, number, type, nextStage, assigneeId, severity, dueDate,
          nextResolvedAt, delayDays, cause, ticketKey, childReqId, phase);
    }

    public Ticket withAssignee(UUID nextAssignee) {
      return new Ticket(threadId, projectId, number, type, stageId, nextAssignee, severity, dueDate,
          resolvedAt, delayDays, cause, ticketKey, childReqId, phase);
    }

    public Ticket withDetails(
        Type nextType, String nextSeverity, LocalDate nextDue, Integer nextDelayDays,
        String nextCause, String nextTicketKey, String nextChildReqId, String nextPhase) {
      return new Ticket(threadId, projectId, number, nextType, stageId, assigneeId, nextSeverity,
          nextDue, resolvedAt, nextDelayDays, nextCause, nextTicketKey, nextChildReqId, nextPhase);
    }

    /** Past its due date and not in a closed stage. */
    public boolean isOverdue(Category stageCategory, LocalDate today) {
      return dueDate != null && stageCategory != Category.CLOSED && today.isAfter(dueDate);
    }
  }

  public enum EventKind {
    CREATED("created"),
    STAGE("stage"),
    ASSIGN("assign"),
    EDIT("edit");

    private final String wire;

    EventKind(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    public static EventKind fromWire(String wire) {
      for (EventKind kind : values()) {
        if (kind.wire.equals(wire)) {
          return kind;
        }
      }
      throw new IllegalArgumentException("Unknown ticket event: " + wire);
    }
  }

  /**
   * One thing that happened to a ticket.
   *
   * @param toStageId on CREATED and STAGE, the stage it is now in.
   */
  public record Event(
      UUID id,
      UUID projectId,
      UUID threadId,
      EventKind kind,
      UUID fromStageId,
      UUID toStageId,
      String what,
      String byName,
      Instant at) {

    public boolean entersStage() {
      return (kind == EventKind.CREATED || kind == EventKind.STAGE) && toStageId != null;
    }
  }

  /** A stretch of time one ticket spent in one stage. {@code end} is null while it is still there. */
  public record Spell(UUID threadId, UUID stageId, Instant start, Instant end) {

    public double days(Instant now) {
      Instant until = end == null ? now : end;
      return Math.max(0, Duration.between(start, until).toMinutes()) / 1440.0;
    }
  }

  /**
   * Every stage spell, from the events: each stage entry runs until the next entry on the same
   * ticket. The same pairing as step timing — measured from what happened, not from estimates.
   */
  public static List<Spell> spells(List<Event> events) {
    Map<UUID, List<Event>> byThread = new HashMap<>();
    for (Event event : events) {
      if (event.entersStage()) {
        byThread.computeIfAbsent(event.threadId(), key -> new ArrayList<>()).add(event);
      }
    }
    List<Spell> spells = new ArrayList<>();
    for (List<Event> entries : byThread.values()) {
      entries.sort(Comparator.comparing(Event::at).thenComparing(event -> event.kind() == EventKind.CREATED ? 0 : 1));
      for (int i = 0; i < entries.size(); i++) {
        Event entry = entries.get(i);
        Instant end = i + 1 < entries.size() ? entries.get(i + 1).at() : null;
        spells.add(new Spell(entry.threadId(), entry.toStageId(), entry.at(), end));
      }
    }
    return spells;
  }

  /** When the ticket entered the stage it is in now, or null if no event says. */
  public static Instant inStageSince(List<Spell> spells, UUID threadId) {
    return spells.stream()
        .filter(spell -> spell.threadId().equals(threadId) && spell.end() == null)
        .map(Spell::start)
        .findFirst()
        .orElse(null);
  }

  /** Median of a list of numbers, or null when there are none. */
  public static Double median(List<Double> values) {
    if (values.isEmpty()) {
      return null;
    }
    List<Double> sorted = values.stream().sorted().toList();
    int middle = sorted.size() / 2;
    return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
  }
}
