package io.mtms.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.SnapshotService;
import io.mtms.application.usecase.TicketUseCases;
import io.mtms.domain.model.Scope;
import io.mtms.domain.view.Snapshot;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tickets. Comments and archiving go through {@code /api/v1/discussions}, because a ticket is a
 * thread. Bodies are read as {@link JsonNode}: most fields are tri-state (absent keeps, null
 * clears).
 */
@RestController
@RequestMapping("/api/v1/tickets")
public class TicketController {

  private final TicketUseCases tickets;
  private final SnapshotService snapshots;

  public TicketController(TicketUseCases tickets, SnapshotService snapshots) {
    this.tickets = tickets;
    this.snapshots = snapshots;
  }

  @PostMapping
  public ApiResponse.Success<Snapshot> open(@RequestBody JsonNode body, Actor actor) {
    tickets.open(actor, openRequest(body, "question"));
    return ApiResponse.ok(snapshots.of(actor));
  }

  /**
   * Changes a ticket. Any of: details ({@code topic}, {@code type}, {@code severity}, {@code
   * due_date}, {@code delay_days}, {@code cause}, {@code ticket_key}, {@code child_req_id},
   * {@code phase}), {@code assignee_id}, {@code stage_id}. Applied in that order, each with its
   * own permission.
   */
  @PatchMapping("/{id}")
  public ApiResponse.Success<Snapshot> update(
      @PathVariable("id") UUID threadId, @RequestBody JsonNode body, Actor actor) {
    boolean details =
        List.of("topic", "type", "severity", "due_date", "delay_days", "cause", "ticket_key",
                "child_req_id", "phase")
            .stream()
            .anyMatch(body::has);
    if (details) {
      tickets.edit(
          actor,
          threadId,
          new TicketUseCases.Details(
              text(body, "topic"),
              text(body, "type"),
              text(body, "severity"),
              body.has("severity"),
              date(body, "due_date"),
              body.has("due_date"),
              integer(body, "delay_days"),
              body.has("delay_days"),
              text(body, "cause"),
              body.has("cause"),
              text(body, "ticket_key"),
              body.has("ticket_key"),
              text(body, "child_req_id"),
              body.has("child_req_id"),
              text(body, "phase"),
              body.has("phase")));
    }
    if (body.has("assignee_id")) {
      tickets.assign(actor, threadId, uuid(body, "assignee_id"));
    }
    if (body.has("stage_id")) {
      tickets.move(actor, threadId, uuid(body, "stage_id"));
    }
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PostMapping("/stages")
  public ApiResponse.Success<Snapshot> addStage(@RequestBody JsonNode body, Actor actor) {
    tickets.addStage(actor, text(body, "label"), text(body, "category"));
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PatchMapping("/stages/{id}")
  public ApiResponse.Success<Snapshot> updateStage(
      @PathVariable("id") UUID stageId, @RequestBody JsonNode body, Actor actor) {
    Boolean archived =
        body.has("archived") && !body.get("archived").isNull() ? body.get("archived").asBoolean() : null;
    tickets.updateStage(actor, stageId, text(body, "label"), text(body, "category"), archived);
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PostMapping("/stages/order")
  public ApiResponse.Success<Snapshot> reorder(@RequestBody JsonNode body, Actor actor) {
    JsonNode ids = body.get("stage_ids");
    if (ids == null || !ids.isArray()) {
      throw ServiceException.badRequest("Send stage_ids: the active stages in their new order.");
    }
    List<UUID> order = new ArrayList<>();
    ids.forEach(node -> order.add(parseUuid(node.asText(), "stage_ids")));
    tickets.reorderStages(actor, order);
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PatchMapping("/settings")
  public ApiResponse.Success<Snapshot> settings(@RequestBody JsonNode body, Actor actor) {
    JsonNode causes = body.get("delay_causes");
    if (causes == null || !causes.isArray()) {
      throw ServiceException.badRequest("Send delay_causes: a list of names.");
    }
    List<String> list = new ArrayList<>();
    causes.forEach(node -> list.add(node.asText()));
    tickets.updateDelayCauses(actor, list);
    return ApiResponse.ok(snapshots.of(actor));
  }

  // ---------------------------------------------------------------------------

  /** Shared with the old discussion route, which opens a question. */
  public static TicketUseCases.OpenRequest openRequest(JsonNode body, String defaultType) {
    String type = text(body, "type");
    return new TicketUseCases.OpenRequest(
        scope(text(body, "scope_type")),
        uuid(body, "scope_id"),
        type == null ? defaultType : type,
        text(body, "topic"),
        text(body, "body"),
        text(body, "severity"),
        date(body, "due_date"),
        integer(body, "delay_days"),
        text(body, "cause"),
        text(body, "ticket_key"),
        text(body, "child_req_id"),
        text(body, "phase"),
        uuid(body, "assignee_id"));
  }

  private static Scope scope(String wire) {
    try {
      return Scope.fromWire(wire);
    } catch (IllegalArgumentException | NullPointerException e) {
      throw ServiceException.validation(
          "A ticket attaches to a \"module\", a \"sub_module\" or a \"sub_activity\".");
    }
  }

  private static String text(JsonNode body, String field) {
    JsonNode node = body.get(field);
    return node == null || node.isNull() ? null : node.asText();
  }

  private static Integer integer(JsonNode body, String field) {
    JsonNode node = body.get(field);
    if (node == null || node.isNull() || (node.isTextual() && node.asText().isBlank())) {
      return null;
    }
    if (node.isInt() || (node.isTextual() && node.asText().trim().matches("-?\\d{1,6}"))) {
      return node.isInt() ? node.asInt() : Integer.parseInt(node.asText().trim());
    }
    throw ServiceException.validation(field + " must be a whole number.");
  }

  private static UUID uuid(JsonNode body, String field) {
    String value = text(body, field);
    return value == null || value.isBlank() ? null : parseUuid(value, field);
  }

  private static UUID parseUuid(String value, String field) {
    try {
      return UUID.fromString(value.trim());
    } catch (IllegalArgumentException e) {
      throw ServiceException.badRequest(field + " must be an id.");
    }
  }

  private static LocalDate date(JsonNode body, String field) {
    String value = text(body, field);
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
