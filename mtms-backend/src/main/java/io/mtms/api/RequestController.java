package io.mtms.api;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.usecase.RequestUseCases;
import io.mtms.domain.model.Requests;
import io.mtms.domain.view.RequestView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Requests from the organisation to a project's admins. See {@link RequestUseCases} for who may
 * do what.
 *
 * <p>{@code GET /requests?scope=organisation} lists every request (Organisation screen);
 * without it, the open project's (its Requests page).
 */
@RestController
@RequestMapping("/api/v1/requests")
public class RequestController {

  private final RequestUseCases requests;

  public RequestController(RequestUseCases requests) {
    this.requests = requests;
  }

  @GetMapping
  public ApiResponse.Success<List<RequestView>> list(
      @RequestParam(value = "scope", required = false) String scope, Actor actor) {
    return ApiResponse.ok(
        "organisation".equals(scope)
            ? requests.forOrganisation(actor)
            : requests.forProject(actor));
  }

  /**
   * {@code projectId} is the project asked. A share request also names the project wanting the
   * time ({@code shareProjectId}), how much and when.
   */
  public record RaiseRequest(
      @NotBlank String projectId, @NotBlank String kind, String subjectUserId,
      @NotBlank String note, String dueDate, String shareProjectId, Integer sharePercent,
      String shareFrom, String shareTo, String today) {}

  @PostMapping
  public ApiResponse.Success<Map<String, Object>> raise(
      @Valid @RequestBody RaiseRequest body, Actor actor) {
    UUID id =
        requests.raise(
            actor,
            RequestIds.uuid(body.projectId(), "project_id"),
            body.kind(),
            body.subjectUserId() == null || body.subjectUserId().isBlank()
                ? null
                : RequestIds.uuid(body.subjectUserId(), "subject_user_id"),
            body.note(),
            date(body.dueDate()),
            body.shareProjectId() == null || body.shareProjectId().isBlank()
                ? null
                : new Requests.Share(
                    RequestIds.uuid(body.shareProjectId(), "share_project_id"),
                    body.sharePercent() == null ? 0 : body.sharePercent(),
                    date(body.shareFrom()),
                    date(body.shareTo())),
            today(body.today()));
    return ApiResponse.ok(Map.of("id", id.toString()));
  }

  public record StatusRequest(@NotBlank String status) {}

  @PatchMapping("/{id}/status")
  public ApiResponse.Success<Map<String, Object>> move(
      @PathVariable("id") UUID id, @Valid @RequestBody StatusRequest body, Actor actor) {
    requests.move(actor, id, body.status());
    return ApiResponse.ok(Map.of("id", id.toString()));
  }

  public record ReplyRequest(@NotBlank String body) {}

  @PostMapping("/{id}/comments")
  public ApiResponse.Success<Map<String, Object>> reply(
      @PathVariable("id") UUID id, @Valid @RequestBody ReplyRequest body, Actor actor) {
    requests.reply(actor, id, body.body());
    return ApiResponse.ok(Map.of("id", id.toString()));
  }

  /** The reader's today when it is within a day of the server's, else the server's. */
  private static LocalDate today(String raw) {
    LocalDate server = LocalDate.now();
    try {
      LocalDate sent = raw == null || raw.isBlank() ? server : LocalDate.parse(raw.trim());
      return Math.abs(sent.toEpochDay() - server.toEpochDay()) <= 1 ? sent : server;
    } catch (DateTimeParseException e) {
      return server;
    }
  }

  private static LocalDate date(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return LocalDate.parse(raw.trim());
    } catch (DateTimeParseException e) {
      throw ServiceException.validation("Dates must look like 2026-12-31.");
    }
  }
}
