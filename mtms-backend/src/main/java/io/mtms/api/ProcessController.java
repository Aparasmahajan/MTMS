package io.mtms.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.SnapshotService;
import io.mtms.application.usecase.ProcessUseCases;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * Process stages (configured by the project admin) and each sub-module's progress on them.
 *
 * <p>Bodies are read as {@link JsonNode} because dates and the team are tri-state: absent keeps,
 * null clears, a value sets.
 */
@RestController
public class ProcessController {

  private final ProcessUseCases process;
  private final SnapshotService snapshots;

  public ProcessController(ProcessUseCases process, SnapshotService snapshots) {
    this.process = process;
    this.snapshots = snapshots;
  }

  @PostMapping("/api/v1/process/stages")
  public ApiResponse.Success<Snapshot> addStage(@RequestBody JsonNode body, Actor actor) {
    process.addStage(
        actor, text(body, "name"), text(body, "description"), uuid(body, "role_id"),
        columnKeys(body, "column_keys"),
        columnKeys(body, "optional_column_keys"));
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PatchMapping("/api/v1/process/stages/{id}")
  public ApiResponse.Success<Snapshot> updateStage(
      @PathVariable("id") UUID stageId, @RequestBody JsonNode body, Actor actor) {
    Boolean archived =
        body.has("archived") && !body.get("archived").isNull() ? body.get("archived").asBoolean() : null;
    process.updateStage(
        actor,
        stageId,
        text(body, "name"),
        text(body, "description"),
        uuid(body, "role_id"),
        body.has("role_id"),
        archived,
        columnKeys(body, "column_keys"),
        columnKeys(body, "optional_column_keys"));
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PostMapping("/api/v1/process/stages/order")
  public ApiResponse.Success<Snapshot> reorder(@RequestBody JsonNode body, Actor actor) {
    JsonNode ids = body.get("stage_ids");
    if (ids == null || !ids.isArray()) {
      throw ServiceException.badRequest("Send stage_ids: the active stages in their new order.");
    }
    List<UUID> order = new ArrayList<>();
    ids.forEach(node -> order.add(parseUuid(node.asText(), "stage_ids")));
    process.reorder(actor, order);
    return ApiResponse.ok(snapshots.of(actor));
  }

  @PatchMapping("/api/v1/sub-modules/{id}/process/{stageId}")
  public ApiResponse.Success<Snapshot> update(
      @PathVariable("id") UUID subModuleId,
      @PathVariable("stageId") UUID stageId,
      @RequestBody JsonNode body,
      Actor actor) {
    process.update(
        actor,
        subModuleId,
        stageId,
        new ProcessUseCases.ProgressChange(
            text(body, "status"),
            date(body, "planned_date"),
            body.has("planned_date"),
            date(body, "done_date"),
            body.has("done_date"),
            text(body, "note")));
    return ApiResponse.ok(snapshots.of(actor));
  }

  /** Absent → null (keep); an array → the keys, empty meaning marked by hand. */
  private static List<String> columnKeys(JsonNode body, String field) {
    JsonNode node = body.get(field);
    if (node == null) {
      return null;
    }
    if (node.isNull()) {
      return List.of();
    }
    if (!node.isArray()) {
      throw ServiceException.badRequest(field + " must be a list of deliverable column keys.");
    }
    List<String> keys = new ArrayList<>();
    node.forEach(key -> keys.add(key.asText()));
    return keys;
  }

  private static String text(JsonNode body, String field) {
    JsonNode node = body.get(field);
    return node == null || node.isNull() ? null : node.asText();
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
