package io.mtms.application.usecase;

import io.mtms.application.port.AccessRepository;
import io.mtms.application.port.OwnerRepository;
import io.mtms.application.port.ProjectData;
import io.mtms.application.port.ProjectRepository;
import io.mtms.application.port.WorkRepository;
import io.mtms.domain.model.Modules;
import io.mtms.domain.model.Notifications;
import io.mtms.domain.model.Owners;
import io.mtms.domain.model.Projects;
import io.mtms.domain.model.Scope;
import io.mtms.domain.model.Tenancy;
import io.mtms.domain.model.Work;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Due-date reminders: run once a day by {@code ReminderJob}.
 *
 * <p>Two notifications per assignment, at most, per due date:
 *
 * <ul>
 *   <li><strong>Due</strong> — when the due date is today or the next working day. "Next working
 *       day" so a Monday deadline is announced on Friday, not on Sunday when nobody reads it.
 *   <li><strong>Overdue</strong> — the first run after the date has passed, while not done.
 * </ul>
 *
 * <p>Each is claimed on the row before it is written ({@link OwnerRepository#claimReminder}), so
 * re-running the job, or two servers running it at once, sends nothing twice. Moving the due
 * date arms both again. Suspended organisations and archived projects are skipped.
 */
@Service
public class ReminderUseCases {

  private static final Logger log = LoggerFactory.getLogger(ReminderUseCases.class);

  private final AccessRepository access;
  private final ProjectRepository projects;
  private final OwnerRepository owners;
  private final WorkRepository work;
  private final NotificationUseCases notifications;

  public ReminderUseCases(
      AccessRepository access,
      ProjectRepository projects,
      OwnerRepository owners,
      WorkRepository work,
      NotificationUseCases notifications) {
    this.access = access;
    this.projects = projects;
    this.owners = owners;
    this.work = work;
    this.notifications = notifications;
  }

  /** Sends what is due on {@code today}. Returns how many notifications were written. */
  public int sendDue(LocalDate today) {
    int sent = 0;
    for (Tenancy.Tenant tenant : access.findAllTenants()) {
      if (tenant.status() != Tenancy.TenantStatus.ACTIVE) {
        continue;
      }
      for (Projects.Project project : projects.findAllByTenant(tenant.id())) {
        if (project.archived()) {
          continue;
        }
        try {
          sent += sendForProject(tenant.id(), project.id(), today);
        } catch (RuntimeException failure) {
          // One broken project must not stop everybody else's reminders.
          log.warn("Due-date reminders failed for project {}", project.id(), failure);
        }
      }
    }
    return sent;
  }

  private int sendForProject(UUID tenantId, UUID projectId, LocalDate today) {
    Work.Settings settings = work.settings(projectId);
    LocalDate nextWorkingDay = settings.nextWorkingDay(today);
    ProjectData data = null;
    int sent = 0;

    for (Owners.Owner owner : owners.load(projectId)) {
      LocalDate due = owner.dueDate();
      if (due == null || owner.status() == Owners.Status.DONE) {
        continue;
      }
      OwnerRepository.Reminder kind;
      if (due.isBefore(today)) {
        kind = OwnerRepository.Reminder.OVERDUE;
      } else if (!due.isAfter(nextWorkingDay)) {
        kind = OwnerRepository.Reminder.DUE;
      } else {
        continue;
      }
      if (!owners.claimReminder(owner.id(), kind, due)) {
        continue;
      }

      if (data == null) {
        data = projects.load(tenantId, projectId).orElse(null);
        if (data == null) {
          return sent;
        }
      }
      String label = labelOf(data, owner);
      String title =
          kind == OwnerRepository.Reminder.OVERDUE
              ? "Overdue: " + label
              : "Due " + when(due, today) + ": " + label;
      String body =
          kind == OwnerRepository.Reminder.OVERDUE
              ? "It was due on " + due + " and is not marked done. Update its status or ask for a new date."
              : "Due on " + due + ". Mark it done on My work when it is.";
      if (notifications.notifySystem(
          tenantId,
          projectId,
          owner.userId(),
          kind == OwnerRepository.Reminder.OVERDUE ? Notifications.Kind.OVERDUE : Notifications.Kind.DUE,
          title,
          body,
          linkOf(data, owner))) {
        sent++;
      }
    }
    return sent;
  }

  private static String when(LocalDate due, LocalDate today) {
    if (due.equals(today)) {
      return "today";
    }
    if (due.equals(today.plusDays(1))) {
      return "tomorrow";
    }
    return due.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.UK);
  }

  private static String labelOf(ProjectData data, Owners.Owner owner) {
    if (owner.scopeType() == Scope.MODULE) {
      return data.config().moduleById(owner.scopeId()).map(Modules.Module::name).orElse("a module");
    }
    UUID subModuleId = subModuleIdOf(data, owner);
    String subModule =
        data.subModules().stream()
            .filter(candidate -> candidate.id().equals(subModuleId))
            .map(Modules.SubModule::label)
            .findFirst()
            .orElse("a sub-module");
    if (owner.scopeType() == Scope.SUB_ACTIVITY) {
      return data.subActivities().stream()
          .filter(sub -> sub.id().equals(owner.scopeId()))
          .map(sub -> subModule + " → " + sub.name())
          .findFirst()
          .orElse(subModule);
    }
    return subModule;
  }

  private static String linkOf(ProjectData data, Owners.Owner owner) {
    if (owner.scopeType() == Scope.MODULE) {
      return "/modules/" + owner.scopeId();
    }
    UUID subModuleId = subModuleIdOf(data, owner);
    return subModuleId == null ? "/my-work" : "/sub-modules/" + subModuleId;
  }

  private static UUID subModuleIdOf(ProjectData data, Owners.Owner owner) {
    if (owner.scopeType() == Scope.SUB_MODULE) {
      return owner.scopeId();
    }
    return data.subActivities().stream()
        .filter(sub -> sub.id().equals(owner.scopeId()))
        .map(Modules.SubActivity::subModuleId)
        .findFirst()
        .orElse(null);
  }
}
