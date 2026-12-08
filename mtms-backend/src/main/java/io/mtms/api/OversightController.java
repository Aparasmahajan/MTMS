package io.mtms.api;

import io.mtms.application.Actor;
import io.mtms.application.OversightService;
import io.mtms.application.ServiceException;
import io.mtms.domain.view.OversightView;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Organisation screens: every project and person, for an Org admin or the super admin.
 *
 * <p>{@code today} comes from the reader's screen, so "overdue" and "this week" mean what they
 * mean where the reader is. It is a date and nothing else, so it can only shift which day the
 * figures are counted for.
 */
@RestController
@RequestMapping("/api/v1/organisation")
public class OversightController {

  private final OversightService oversight;

  public OversightController(OversightService oversight) {
    this.oversight = oversight;
  }

  @GetMapping("/oversight")
  public ApiResponse.Success<OversightView> oversight(
      @RequestParam(value = "today", required = false) String today, Actor actor) {
    LocalDate date;
    try {
      date = today == null || today.isBlank() ? LocalDate.now(ZoneOffset.UTC) : LocalDate.parse(today);
    } catch (DateTimeParseException e) {
      throw ServiceException.validation("today must be a date like 2026-12-07.");
    }
    return ApiResponse.ok(oversight.of(actor, date));
  }
}
