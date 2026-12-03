package io.mtms.api;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.SnapshotService;
import io.mtms.application.usecase.OwnerUseCases;
import com.fasterxml.jackson.databind.JsonNode;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Scope;
import io.mtms.domain.view.Snapshot;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owners — one overall, plus one per team, at any of the three levels.
 *
 * <p>Two routes, because ownership has two operations and neither is an edit: a row says "this
 * person owns this thing for this team", which has nothing in it to change that is not a
 * different row. Reassigning is a remove and an add.
 *
 * <p>Reading them is not here: they arrive inside the {@link Snapshot}, on the module,
 * sub-module or sub-activity they belong to.
 */
@RestController
@RequestMapping("/api/v1/owners")
public class OwnerController {

  private final OwnerUseCases owners;
  private final SnapshotService snapshots;

  public OwnerController(OwnerUseCases owners, SnapshotService snapshots) {
    this.owners = owners;
    this.snapshots = snapshots;
  }

  /**
   * @param scopeType {@code module}, {@code sub_module} or {@code sub_activity}.
   * @param roleId the team. Absent or null makes them the <em>overall</em> owner — the one name
   *     to ask when you do not know whose problem it is.
   * @param plannedStart optional, {@code yyyy-mm-dd}.
   * @param dueDate optional, {@code yyyy-mm-dd}.
   * @param cascade modules only: also assign on every sub-module under it, now and later.
   */
  public record AssignRequest(
      String scopeType,
      UUID scopeId,
      UUID roleId,
      UUID userId,
      String plannedStart,
      String dueDate,
      Boolean cascade) {}

  @PostMapping
  public ApiResponse.Success<Snapshot> assign(@RequestBody AssignRequest request, Actor actor) {
    if (request.userId() == null) {
      throw ServiceException.validation("An assignment is a person — send the account to assign.");
    }
    owners.assign(
        actor,
        new OwnerUseCases.Assignment(
            scope(request.scopeType()),
            request.scopeId(),
            request.roleId(),
            request.userId(),
            date(request.plannedStart(), "planned_start"),
            date(request.dueDate(), "due_date"),
            Boolean.TRUE.equals(request.cascade())));
    return ApiResponse.ok(snapshots.of(actor));
  }

  /**
   * Changes dates and status. Every field optional; an explicit {@code null} clears a date.
   *
   * <p>A raw {@link JsonNode} because a record cannot tell "not sent" from "sent as null", and
   * here the two mean different things.
   */
  @PatchMapping("/{id}")
  public ApiResponse.Success<Snapshot> update(
      @PathVariable("id") UUID ownerId, @RequestBody JsonNode body, Actor actor) {
    boolean startSent = body.has("planned_start");
    boolean dueSent = body.has("due_date");
    LocalDate start = startSent ? date(text(body, "planned_start"), "planned_start") : null;
    LocalDate due = dueSent ? date(text(body, "due_date"), "due_date") : null;
    Owners.Status status = null;
    if (body.hasNonNull("status")) {
      try {
        status = Owners.Status.fromWire(body.get("status").asText());
      } catch (IllegalArgumentException e) {
        throw ServiceException.validation(
            "Status is \"not_started\", \"active\" or \"done\".");
      }
    }
    owners.update(actor, ownerId, start, startSent && start == null, due, dueSent && due == null, status);
    return ApiResponse.ok(snapshots.of(actor));
  }

  @DeleteMapping("/{id}")
  public ApiResponse.Success<Snapshot> unassign(@PathVariable("id") UUID ownerId, Actor actor) {
    owners.unassign(actor, ownerId);
    return ApiResponse.ok(snapshots.of(actor));
  }

  /**
   * Parsed here rather than bound by Jackson.
   *
   * <p>Jackson's failure for an unknown enum constant is a 400 naming the Java type and listing
   * its constants — a stack trace wearing a message. This says what the API accepts.
   */
  private static Scope scope(String wire) {
    try {
      return Scope.fromWire(wire);
    } catch (IllegalArgumentException e) {
      throw ServiceException.validation(
          "An assignment attaches to a \"module\", a \"sub_module\" or a \"sub_activity\".");
    }
  }

  private static String text(JsonNode body, String field) {
    JsonNode value = body.get(field);
    return value == null || value.isNull() ? null : value.asText();
  }

  private static LocalDate date(String value, String field) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return LocalDate.parse(value.trim());
    } catch (DateTimeParseException e) {
      throw ServiceException.validation(field + " must be a date written yyyy-mm-dd.");
    }
  }
}
