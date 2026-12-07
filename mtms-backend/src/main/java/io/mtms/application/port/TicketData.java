package io.mtms.application.port;

import io.mtms.domain.model.Tickets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** One project's ticket stages, the ticket fields of its threads, their events and settings. */
public record TicketData(
    List<Tickets.Stage> stages,
    List<Tickets.Ticket> tickets,
    List<Tickets.Event> events,
    Tickets.Settings settings) {

  public TicketData {
    stages = stages == null ? List.of() : stages;
    tickets = tickets == null ? List.of() : tickets;
    events = events == null ? List.of() : events;
  }

  public static TicketData empty() {
    return new TicketData(List.of(), List.of(), List.of(), null);
  }

  /** Stages in board order, archived ones included (a ticket may still sit in one). */
  public List<Tickets.Stage> orderedStages() {
    return stages.stream()
        .sorted(
            Comparator.comparing(Tickets.Stage::isArchived)
                .thenComparingInt(Tickets.Stage::orderIndex)
                .thenComparing(Tickets.Stage::label))
        .toList();
  }

  public Map<UUID, Tickets.Stage> stagesById() {
    return stages.stream().collect(Collectors.toMap(Tickets.Stage::id, Function.identity(), (a, b) -> a));
  }

  public Optional<Tickets.Ticket> ticketOf(UUID threadId) {
    return tickets.stream().filter(ticket -> ticket.threadId().equals(threadId)).findFirst();
  }

  /** Oldest first. */
  public List<Tickets.Event> eventsOf(UUID threadId) {
    return events.stream()
        .filter(event -> event.threadId().equals(threadId))
        .sorted(Comparator.comparing(Tickets.Event::at))
        .toList();
  }
}
