package io.mtms.infrastructure.persistence.memory;

import io.mtms.application.port.TicketData;
import io.mtms.application.port.TicketRepository;
import io.mtms.domain.model.Discussions;
import io.mtms.domain.model.Tickets;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/**
 * Tickets over {@link InMemoryDatabase}. A thread with no ticket row reads back the way a fresh
 * MySQL row does: an unnumbered question with no stage.
 */
@Repository
@ConditionalOnProperty(name = "mtms.storage", havingValue = "memory", matchIfMissing = true)
public class InMemoryTicketRepository implements TicketRepository {

  private final InMemoryDatabase db;

  public InMemoryTicketRepository(InMemoryDatabase db) {
    this.db = db;
  }

  @Override
  public TicketData load(UUID projectId) {
    return new TicketData(
        stages(projectId),
        db.threads.stream()
            .filter(thread -> thread.projectId().equals(projectId))
            .map(this::ticketOf)
            .toList(),
        db.ticketEvents.stream().filter(event -> event.projectId().equals(projectId)).toList(),
        settings(projectId));
  }

  private Tickets.Ticket ticketOf(Discussions.Thread thread) {
    Tickets.Ticket stored = db.tickets.get(thread.id());
    return stored != null
        ? stored
        : new Tickets.Ticket(
            thread.id(), thread.projectId(), 0, Tickets.Type.QUESTION, null, null, null, null, null,
            null, null, null, null, null);
  }

  @Override
  public List<Tickets.Stage> stages(UUID projectId) {
    return db.ticketStages.stream()
        .filter(stage -> stage.projectId().equals(projectId))
        .sorted(Comparator.comparingInt(Tickets.Stage::orderIndex).thenComparing(Tickets.Stage::label))
        .toList();
  }

  @Override
  public Optional<Tickets.Stage> findStage(UUID projectId, UUID stageId) {
    return db.ticketStages.stream()
        .filter(stage -> stage.id().equals(stageId) && stage.projectId().equals(projectId))
        .findFirst();
  }

  @Override
  public void insertStage(Tickets.Stage stage) {
    db.ticketStages.add(stage);
  }

  @Override
  public void updateStage(Tickets.Stage stage) {
    db.ticketStages.replaceAll(existing -> existing.id().equals(stage.id()) ? stage : existing);
  }

  @Override
  public Optional<Tickets.Ticket> find(UUID projectId, UUID threadId) {
    return db.threads.stream()
        .filter(thread -> thread.id().equals(threadId) && thread.projectId().equals(projectId))
        .findFirst()
        .map(this::ticketOf);
  }

  @Override
  public void saveTicket(Tickets.Ticket ticket) {
    db.tickets.put(ticket.threadId(), ticket);
  }

  @Override
  public int nextNumber(UUID projectId) {
    return db.tickets.values().stream()
            .filter(ticket -> ticket.projectId().equals(projectId))
            .mapToInt(Tickets.Ticket::number)
            .max()
            .orElse(0)
        + 1;
  }

  @Override
  public void insertEvent(Tickets.Event event) {
    db.ticketEvents.add(event);
  }

  @Override
  public Tickets.Settings settings(UUID projectId) {
    return db.ticketSettings.getOrDefault(projectId, Tickets.Settings.defaults(projectId));
  }

  @Override
  public void saveSettings(Tickets.Settings settings, String by) {
    db.ticketSettings.put(settings.projectId(), settings);
  }
}
