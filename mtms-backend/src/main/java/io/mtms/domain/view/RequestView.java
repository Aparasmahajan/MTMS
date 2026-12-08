package io.mtms.domain.view;

import java.util.List;

/**
 * One request from the organisation to a project's admins, as a reader sees it.
 *
 * @param shareProjectId for a share request, the project wanting the time; null otherwise.
 * @param next the statuses this reader may move it to now; empty when they may not move it.
 * @param canReply whether this reader may add to the thread.
 */
public record RequestView(
    String id,
    String projectId,
    String projectKey,
    String kind,
    String subjectUserId,
    String subjectName,
    String subjectEmail,
    String note,
    String dueDate,
    String shareProjectId,
    String shareProjectKey,
    Integer sharePercent,
    String shareFrom,
    String shareTo,
    String status,
    String raisedBy,
    String raisedAt,
    String statusBy,
    String statusAt,
    List<CommentView> comments,
    List<String> next,
    boolean canReply) {

  public record CommentView(String author, String body, String at) {}
}
