package io.mtms.infrastructure.persistence.memory;

import io.mtms.application.port.WorkData;
import io.mtms.application.port.WorkRepository;
import io.mtms.domain.model.Work;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/** The work log, leave and their settings, over {@link InMemoryDatabase}. */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "memory", matchIfMissing = true)
public class InMemoryWorkRepository implements WorkRepository {

  private final InMemoryDatabase db;

  public InMemoryWorkRepository(InMemoryDatabase db) {
    this.db = db;
  }

  @Override
  public WorkData load(UUID projectId, LocalDate since) {
    return new WorkData(
        settings(projectId),
        db.workLogs.stream()
            .filter(log -> log.projectId().equals(projectId) && !log.workDate().isBefore(since))
            .sorted(Comparator.comparing(Work.Log::workDate).reversed())
            .toList(),
        db.leave.stream()
            .filter(leave -> leave.projectId().equals(projectId) && !leave.endDate().isBefore(since))
            .sorted(Comparator.comparing(Work.Leave::startDate))
            .toList());
  }

  @Override
  public Work.Settings settings(UUID projectId) {
    return db.workSettings.getOrDefault(projectId, Work.Settings.defaults(projectId));
  }

  @Override
  public void saveSettings(Work.Settings settings, String updatedBy, Instant at) {
    db.workSettings.put(settings.projectId(), settings);
  }

  @Override
  public Optional<Work.Log> findLog(UUID projectId, UUID logId) {
    return db.workLogs.stream()
        .filter(log -> log.id().equals(logId) && log.projectId().equals(projectId))
        .findFirst();
  }

  @Override
  public List<Work.Log> logsOn(UUID projectId, UUID userId, LocalDate date) {
    return db.workLogs.stream()
        .filter(log -> log.projectId().equals(projectId))
        .filter(log -> log.userId().equals(userId) && log.workDate().equals(date))
        .toList();
  }

  @Override
  public void insertLog(Work.Log log) {
    db.workLogs.add(log);
  }

  @Override
  public void updateLog(Work.Log log) {
    db.workLogs.replaceAll(existing -> existing.id().equals(log.id()) ? log : existing);
  }

  @Override
  public void deleteLog(UUID logId) {
    db.workLogs.removeIf(log -> log.id().equals(logId));
  }

  @Override
  public Optional<Work.Leave> findLeave(UUID projectId, UUID leaveId) {
    return db.leave.stream()
        .filter(leave -> leave.id().equals(leaveId) && leave.projectId().equals(projectId))
        .findFirst();
  }

  @Override
  public List<Work.Leave> leaveOverlapping(
      UUID projectId, UUID userId, LocalDate from, LocalDate to) {
    return db.leave.stream()
        .filter(leave -> leave.projectId().equals(projectId))
        .filter(leave -> userId.equals(leave.userId()) && leave.overlaps(from, to))
        .toList();
  }

  @Override
  public void insertLeave(Work.Leave leave) {
    db.leave.add(leave);
  }

  @Override
  public void deleteLeave(UUID leaveId) {
    db.leave.removeIf(leave -> leave.id().equals(leaveId));
  }
}
