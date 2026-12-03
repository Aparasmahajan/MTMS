package io.mtms.infrastructure.schedule;

import io.mtms.application.usecase.ReminderUseCases;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends due-date reminders once a day.
 *
 * <p>08:00 in the server's time zone by default; {@code mtms.reminders.cron} and
 * {@code mtms.reminders.zone} change it, and {@code mtms.reminders.enabled=false} turns it off.
 * Safe to run more than once a day, or on several servers: every reminder is claimed before it
 * is sent.
 */
@Component
@ConditionalOnProperty(name = "mtms.reminders.enabled", havingValue = "true", matchIfMissing = true)
public class ReminderJob {

  private static final Logger log = LoggerFactory.getLogger(ReminderJob.class);

  private final ReminderUseCases reminders;
  private final ZoneId zone;

  public ReminderJob(ReminderUseCases reminders, @Value("${mtms.reminders.zone:}") String zone) {
    this.reminders = reminders;
    this.zone = zone == null || zone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(zone);
  }

  @Scheduled(cron = "${mtms.reminders.cron:0 0 8 * * *}", zone = "${mtms.reminders.zone:}")
  public void run() {
    int sent = reminders.sendDue(LocalDate.now(zone));
    if (sent > 0) {
      log.info("Sent {} due-date reminder(s)", sent);
    }
  }
}
