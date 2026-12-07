package io.mtms.application.port;

import io.mtms.domain.model.Tickets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Ticket stages, settings, events, and the ticket fields that live on each thread row.
 *
 * <p>The thread itself (topic, scope, author) and its comments are written by {@link
 * DiscussionRepository}; this writes only the trackable part.
 */
public interface TicketRepository {

  TicketData load(UUID projectId);

  List<Tickets.Stage> stages(UUID projectId);

  Optional<Tickets.Stage> findStage(UUID projectId, UUID stageId);

  void insertStage(Tickets.Stage stage);

  /** Label, category, order and archived stamp. */
  void updateStage(Tickets.Stage stage);

  Optional<Tickets.Ticket> find(UUID projectId, UUID threadId);

  /** Writes the ticket fields onto an existing thread row. */
  void saveTicket(Tickets.Ticket ticket);

  /** The next running number in this project. */
  int nextNumber(UUID projectId);

  void insertEvent(Tickets.Event event);

  Tickets.Settings settings(UUID projectId);

  void saveSettings(Tickets.Settings settings, String by);
}
