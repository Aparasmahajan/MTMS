package io.mtms.api;

import io.mtms.application.Actor;
import io.mtms.application.ServiceException;
import io.mtms.application.usecase.AllocationUseCases;
import io.mtms.domain.view.AllocationsView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * How much of each person's time each project holds. See {@link AllocationUseCases} for who may
 * see and set it. {@code today} is the reader's date, as on the Organisation screen, so "free
 * today" means the reader's today.
 */
@RestController
@RequestMapping("/api/v1/allocations")
public class AllocationController {

  private final AllocationUseCases allocations;

  public AllocationController(AllocationUseCases allocations) {
    this.allocations = allocations;
  }

  @GetMapping
  public ApiResponse.Success<AllocationsView> view(
      @RequestParam(value = "today", required = false) String today, Actor actor) {
    return ApiResponse.ok(allocations.view(actor, today(today)));
  }

  /** {@code percent} 0 ends the share over the dates given. */
  public record SetRequest(
      @NotBlank String userId,
      @NotBlank String projectId,
      @NotNull Integer percent,
      @NotBlank String fromDate,
      String toDate,
      String note,
      Boolean overAllocate,
      String today) {}

  @PostMapping
  public ApiResponse.Success<Map<String, Object>> set(@Valid @RequestBody SetRequest body, Actor actor) {
    allocations.set(
        actor,
        RequestIds.uuid(body.userId(), "user_id"),
        RequestIds.uuid(body.projectId(), "project_id"),
        body.percent(),
        date(body.fromDate(), "from_date"),
        body.toDate() == null || body.toDate().isBlank() ? null : date(body.toDate(), "to_date"),
        body.note(),
        Boolean.TRUE.equals(body.overAllocate()),
        today(body.today()));
    return ApiResponse.ok(Map.of("user_id", body.userId()));
  }

  /** The reader's today when they send one within a day of the server's, else the server's. */
  private static LocalDate today(String raw) {
    LocalDate server = LocalDate.now();
    if (raw == null || raw.isBlank()) {
      return server;
    }
    try {
      LocalDate sent = LocalDate.parse(raw.trim());
      return Math.abs(sent.toEpochDay() - server.toEpochDay()) <= 1 ? sent : server;
    } catch (DateTimeParseException e) {
      return server;
    }
  }

  private static LocalDate date(String raw, String field) {
    try {
      return LocalDate.parse(raw.trim());
    } catch (DateTimeParseException e) {
      throw ServiceException.validation(field + " must be a date like 2026-12-31.");
    }
  }
}
