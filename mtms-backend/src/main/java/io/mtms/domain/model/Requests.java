package io.mtms.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Requests from the organisation to a project's admins: release somebody, give somebody work,
 * or a note. Tracked with a status and a reply thread. A request changes nothing by itself.
 */
public final class Requests {

  private Requests() {}

  public enum Kind {
    /** Free this person from the project. */
    RELEASE("release"),
    /** Give this person work here. */
    ASSIGN("assign"),
    /** A plain comment to the project's admins. */
    NOTE("note"),
    /**
     * Give some of this person's time to another project: "can ALPHA have 30% of Dev from 14
     * Dec?". Asked of the project holding the time; accepting it moves the share.
     */
    SHARE("share");

    private final String wire;

    Kind(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    /** Whether the request is about one person. */
    public boolean namesPerson() {
      return this != NOTE;
    }

    public static Optional<Kind> fromWire(String wire) {
      String value = wire == null ? "" : wire.trim().toLowerCase(Locale.ROOT);
      for (Kind kind : values()) {
        if (kind.wire.equals(value)) {
          return Optional.of(kind);
        }
      }
      return Optional.empty();
    }
  }

  public enum Status {
    OPEN("open"),
    ACCEPTED("accepted"),
    DECLINED("declined"),
    DONE("done");

    private final String wire;

    Status(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    /** open → accepted or declined; accepted → done. Declined and done are where it ends. */
    public Set<Status> next() {
      return switch (this) {
        case OPEN -> Set.of(ACCEPTED, DECLINED);
        case ACCEPTED -> Set.of(DONE);
        case DECLINED, DONE -> Set.of();
      };
    }

    public boolean isOpen() {
      return this == OPEN || this == ACCEPTED;
    }

    public static Optional<Status> fromWire(String wire) {
      String value = wire == null ? "" : wire.trim().toLowerCase(Locale.ROOT);
      for (Status status : values()) {
        if (status.wire.equals(value)) {
          return Optional.of(status);
        }
      }
      return Optional.empty();
    }
  }

  /**
   * @param subjectUserId the person a release, assign or share is about; null for a note.
   * @param share what a share request asks for; null for every other kind.
   * @param raisedBy the raiser's name as it was, kept as text like every other record.
   */
  public record Request(
      UUID id,
      UUID tenantId,
      UUID projectId,
      Kind kind,
      UUID subjectUserId,
      String note,
      LocalDate dueDate,
      Share share,
      Status status,
      UUID raisedById,
      String raisedBy,
      Instant raisedAt,
      String statusBy,
      Instant statusAt) {

    public Request moved(Status next, String by, Instant at) {
      return new Request(
          id, tenantId, projectId, kind, subjectUserId, note, dueDate, share, next, raisedById,
          raisedBy, raisedAt, by, at);
    }
  }

  /**
   * What a share request asks for: {@code percent} of the person's time, from {@code fromDate} to
   * {@code toDate} (null: no end), moved from the request's project to {@code forProjectId}.
   */
  public record Share(UUID forProjectId, int percent, LocalDate fromDate, LocalDate toDate) {}

  public record Comment(
      UUID id, UUID requestId, UUID authorId, String author, String body, Instant createdAt) {}
}
