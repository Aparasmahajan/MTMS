package io.mtms.domain.view;

import java.util.List;

/**
 * Every person in the organisation with the shares projects hold of their time, for admins and
 * above. Rows that ended before today are left out; their history is in each project's audit feed.
 *
 * @param manageable the projects the reader may set shares on.
 * @param mayOverAllocate whether the reader may take somebody past 100% on purpose.
 */
public record AllocationsView(
    String today,
    List<ProjectRef> projects,
    List<PersonRow> people,
    List<String> manageable,
    boolean mayOverAllocate) {

  public record ProjectRef(String id, String key, String name, boolean archived) {}

  /**
   * @param allocatedToday what every project together holds today.
   * @param freeToday 100 less that, never below zero.
   * @param memberOf the projects they have a role on; empty with {@code allProjects}.
   */
  public record PersonRow(
      String userId,
      String displayName,
      String email,
      String status,
      boolean allProjects,
      List<String> memberOf,
      int allocatedToday,
      int freeToday,
      List<Row> rows) {}

  /** @param note shown only to those who manage that project, or see the whole organisation. */
  public record Row(
      String projectId,
      String projectKey,
      int percent,
      String fromDate,
      String toDate,
      String note,
      String setBy,
      String setAt) {}
}
