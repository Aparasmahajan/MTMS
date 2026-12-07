package io.mtms.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.mtms.application.Actor;
import io.mtms.application.SnapshotService;
import io.mtms.application.usecase.DiscussionUseCases;
import io.mtms.application.usecase.TicketUseCases;
import io.mtms.domain.view.Snapshot;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Discussions — topics raised on a module, a sub-module or a sub-activity.
 *
 * <p>Reading them is not here: threads and their comments arrive inside the {@link Snapshot}, on
 * the thing they were raised against. Whole, not as counts — a discussion is a handful of
 * comments, and fetching each thread on open would be a request per row for no saving.
 *
 * <p>Every route answers with the whole snapshot, so a comment posted from the sub-module screen
 * updates the mention markers everywhere else in the same round trip.
 */
@RestController
@RequestMapping("/api/v1/discussions")
public class DiscussionController {

  private final DiscussionUseCases discussions;
  private final TicketUseCases tickets;
  private final SnapshotService snapshots;

  public DiscussionController(
      DiscussionUseCases discussions, TicketUseCases tickets, SnapshotService snapshots) {
    this.discussions = discussions;
    this.tickets = tickets;
    this.snapshots = snapshots;
  }

  /**
   * Raises a topic. Every topic is a ticket now, so this is {@code POST /api/v1/tickets} with the
   * type defaulting to a question; it stays for clients that still post here.
   */
  @PostMapping("/threads")
  public ApiResponse.Success<Snapshot> openThread(@RequestBody JsonNode body, Actor actor) {
    tickets.open(actor, TicketController.openRequest(body, "question"));
    return ApiResponse.ok(snapshots.of(actor));
  }

  public record CommentRequest(@NotBlank String body) {}

  /**
   * Adds a comment.
   *
   * <p>Anybody named with an {@code @} is resolved against the organisation's own accounts and
   * recorded — which is what makes a mention something that can be acted on later rather than
   * decoration in the text.
   */
  @PostMapping("/threads/{id}/comments")
  public ApiResponse.Success<Snapshot> comment(
      @PathVariable("id") UUID threadId, @Valid @RequestBody CommentRequest request, Actor actor) {

    discussions.comment(actor, threadId, request.body());
    return ApiResponse.ok(snapshots.of(actor));
  }

  /**
   * Closes a topic.
   *
   * <p>DELETE, and nothing is deleted — the thread leaves the screen and everything said on it
   * stays. Its author or an admin.
   */
  @DeleteMapping("/threads/{id}")
  public ApiResponse.Success<Snapshot> archiveThread(
      @PathVariable("id") UUID threadId, Actor actor) {

    discussions.archiveThread(actor, threadId);
    return ApiResponse.ok(snapshots.of(actor));
  }

  @DeleteMapping("/comments/{id}")
  public ApiResponse.Success<Snapshot> archiveComment(
      @PathVariable("id") UUID commentId, Actor actor) {

    discussions.archiveComment(actor, commentId);
    return ApiResponse.ok(snapshots.of(actor));
  }
}
