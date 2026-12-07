# MTMS — project-management additions: plan

Status: **Phases 0–4 done and pushed to `addn` (last commit c157e5b, 4 Dec 2026).** Legacy clean-up (V10) done 7 Dec 2026, not committed.

## Where the work happens

Production runs `mtms-backend/` (Spring Boot, MySQL, :6011) and `mtms-frontend/` (Next.js, :6010).
Every change below goes there. `mtms/` is the original single-process app the two were ported
from; nothing runs from it and nothing depends on it. It is left untouched (not deleted, not
updated). `mtms-static/` is deleted in Phase 0.

## Decisions taken

| # | Question | Decision |
|---|---|---|
| 1 | Merge Defects into Tickets | **Yes.** Defects become a ticket type; the Defects page becomes the Tickets board. |
| 2 | Remove Pipeline page and free-text owner | **Yes**, with pipeline stages and sub-module handling verified to work for every role, not only for admins (Phase 0, item 5). |
| 3 | Hours on work-log entries | **Optional by default.** An admin or authorised person can make them mandatory per project. Leave/holiday handling and the other work-log rules are admin settings too. |
| 4 | Legacy `mtms/` | Kept as it is. All work goes into `mtms-backend` + `mtms-frontend`. |
| — | Remove `mtms-static` | **Yes.** |
| — | Ticket stages | Open → In progress → Resolved (+ Won't fix) by default; admin can add stages. |
| — | Assignment | Several people per team per module/sub-module; admin sets it up in Configure. |

---

## Phase 0 — fixes and clean-up — DONE

Result of item 5: `scripts/e2e-roles.js`, 177/177 checks passing against MySQL. The server
enforces every rule correctly for all six seeded roles, and each person's snapshot carries exactly
their permissions. Not covered: whether one person sees another's edit without reloading — the
frontend has no polling (see Phase 1 note).

1. **Suspended organisations are locked out.** Today suspension writes a status and an audit
   row and nothing reads it. Refuse login, refresh and every request (`AuthenticationService.login`,
   `.refresh`, `ActorFactory.build`) for a suspended tenant: "This organisation has been
   suspended." Super admin stays exempt (already cannot suspend their own org). Test in
   `OrganisationMembershipTest`.
2. **Outrank check on project-level member changes.** `AccessUseCases.requireEditableMembership`
   lets anyone with `project.members.manage` remove or re-role a member who holds more access.
   Add the check, comparing both people's effective permissions on this project.
3. **Browser calls the API through the `/api` proxy by default.** `lib/client/config.ts` defaults
   to `https://mtms.azalio.io` (cross-origin). Default becomes relative (`''`) in the browser and
   `http://127.0.0.1:6011` on the server; `next.config.mjs` rewrite default likewise. Confirm
   `scripts/release.sh build` sets `API_PROXY_TARGET` for the production build.
4. **Delete `mtms-static/`** and the demo-export branch in `mtms-frontend` that existed only for it
   (`next.config.mjs` `NEXT_PUBLIC_DEMO`, inert `isDemo`/`switchRole`/`resetToSeed` in
   `TrackerProvider`, `AppShell`'s use of them). Update `README.md`.
5. **Verify updates work for non-admin roles.** Every check so far has been done as an admin, who
   holds every permission, so a broken path for anyone else would not have shown. Extend
   `scripts/e2e-access.js` (or a new `e2e-roles.js`) to run each pipeline-stage, sub-module,
   sub-activity, cell and checklist edit as each seeded role (sub-admin, release, devops, dev,
   qa, viewer) and assert: allowed roles succeed **and the change is visible on re-read**,
   denied roles get 403 with the right reason, and the UI shows the control disabled with that
   reason. Fix whatever it finds.

## Phase 1 — Team assignments — DONE

Built as planned, with these differences and findings:

- `cascade_down` column marks a module assignment that copies to its sub-modules, now and later.
  The copies are separate rows, so a sub-module's dates can then move on their own.
- Status: the assignee or anyone with `assignment.manage` can change it. Dates and who is
  assigned need `assignment.manage`. Assigning someone notifies them in the inbox.
- UI: `TeamPanel` replaces `OwnersPanel` on module and sub-module pages. There is a new
  **My work** tab with an overdue badge, and a Team & assignments grid in Configure (expand a
  module row to see its sub-modules). The free-text owner is gone from the sub-module header,
  matrix, dashboard and Configure. The old value shows as `was "X"` until someone is assigned.
  The `sub_modules.owner` column and the `owners` config list are still in the DB, to be
  dropped later.
- "Log today" on My work waits for Phase 2.
- Found: `deploy/bootstrap.sql` writes the admin role's permissions after migrations run, so the
  V5 backfill never reached a fresh install's admin. Fixed by listing `assignment.manage` there.
- Verified:
  - backend unit tests;
  - `JdbcRepositoriesMySqlTest` on MySQL 8, with V5 applied;
  - `scripts/e2e-roles.js` against a real API, 273/273, with assignment trials per role and a
    cascade check;
  - frontend typecheck, vitest and build.


**Model.** Extend `owners` (already: several people per role per scope, unique per user) rather
than adding a table. Migration **V5** adds `planned_start`, `due_date`, `status`
(`not_started | active | done`), `started_at`, `finished_at`. In code it becomes `Assignment`;
`roleId = null` stays the overall owner.

**Configure → Team & assignments.** A grid: rows are sub-modules grouped by module, columns are
the project's team roles (hidden roles excluded), each cell lists the people assigned with their
dates. Multi-select picker; one sub-module can have two or more developers, each with their own
dates and status. Assigning on a module copies down to every sub-module on it, and to sub-modules
created later — the same copy-down rule checklist defaults already use.

**My work** (new page). My assignments by due date, coloured overdue / due this week / active,
with "log today" inline.

**Permission.** New key `assignment.manage` (assign people, set dates, change work-log settings).
Granted to seeded admin, sub-admin and release roles by migration. Added to `PermissionKey.java`
and `lib/shared/permissions.ts` together.

**Removed.** `sub_modules.owner` (free text) and the `owners` config list; real accounts replace
both. The column is dropped in a later migration after its values have been shown to admins
once, so nothing is lost silently.

## Phase 2 — Daily work log, leave, schedule — DONE

Built as planned, with these specifics:

- **V6** adds `work_settings` (one row per project, defaults until changed; leave types are kept
  here as JSON rather than in `project_config_entries`), `work_logs`, `leave_entries`, and
  `owners.reminded_due` / `reminded_overdue` for the reminder claim.
- **Logging rule**: you can log on a sub-module if you are assigned to it, to one of its
  sub-activities, or to its module, or if you hold `assignment.manage`. Entries are always your
  own. Logging on a not-started assignment marks it active, which gives the schedule its actual
  start.
- **Editing**: the author can edit an entry within the window. A manager can remove any entry
  but never rewrite one. Log entries stay out of the audit feed; leave and settings changes go
  in it.
- **Visibility**: managers see everyone's log, members see their own. Everyone sees leave, but a
  leave note is shown only to the person on leave and to managers.
- **Who changes what**: `assignment.manage` changes settings and leave types, records holidays
  and records leave for others. Members can record their own leave while "self leave" is on.
- **Reminders**: `ReminderJob` runs `ReminderUseCases.sendDue` daily at 08:00. "Due" means today
  or the next working day, so Monday deadlines go out on Friday. "Overdue" is sent once. Each
  reminder is claimed with a conditional UPDATE, so re-runs and multiple servers can't send it
  twice. Config: `MTMS_REMINDERS_ZONE`, `MTMS_REMINDERS_CRON`, `MTMS_REMINDERS_ENABLED`.
- **UI**:
  - My work gets a Log button per row, plus "My log", "My leave" and an "on leave today" note.
  - The sub-module page has a Log work form and a Timeline (work, checklist events and changes),
    which replaces Change history.
  - New **Schedule** tab: planned bar, actual line, log dots, leave hatching, and slipping, quiet
    and at-risk flags, with filters.
  - Configure has a Work log & leave panel (settings, leave types, everyone's leave and
    holidays).
  - The Team panel and grid show "away", and due dates count working days.
  - Flags are computed on the client (`lib/shared/schedule.ts`), because they depend on today.
- **Also fixed**: the frontend notification kinds lacked `assignment` from Phase 1.
- **Verified**:
  - backend tests: 260, including `WorkLogTest`;
  - MySQL tests: 50, with V6 applied;
  - `scripts/e2e-roles.js`: 372/372 against a real API, including the reminder job firing once
    (with `MTMS_E2E_REMINDERS=1` and a fast cron);
  - frontend: typecheck, vitest 45, build;
  - server-rendered My work, Schedule, Configure and sub-module pages with live data.


**Work log.** New table `work_logs`: date, hours (nullable), what was done, process step
(optional link to a checklist entry), blocker (optional), user, sub-module or sub-activity.
Assignees log their own work; anyone with `assignment.manage` sees all of it.

**Admin settings (per project, Configure → Workflow → Work log):**

| Setting | Default |
|---|---|
| Hours required on an entry | off |
| Maximum hours per day | 12 |
| Days an entry stays editable | 7 (then locked, so the log stays a record) |
| "Quiet" after N working days with no entry | 3 |
| Working days | Mon–Fri |
| Members may record their own leave | on |

**Leave and holidays.** New table `leave_entries`: user (or whole project for a holiday), date
range, type, half-day flag, note. Leave types are an admin-editable list (default: Leave, Sick,
Holiday, Comp-off). Admins and `assignment.manage` holders record anyone's leave; members record
their own if the setting allows. Leave days are excluded everywhere time is judged: slipping,
quiet and at-risk flags, "due in N working days", and the Team grid shows who is away.

**Sub-module → Timeline tab.** Work-log entries, checklist events and cell changes in one dated
feed.

**Schedule** (new page). Planned against actual per sub-module and assignee as a Gantt-style
strip, with flags: **slipping** (past due, not done), **quiet** (no entry for N working days),
**at risk** (due within 3 working days, checklist under 50%).

**Notifications.** Assigned to you; due tomorrow; overdue — the last two from a daily
`@Scheduled` job.

## Phase 2.5 — Process stages and sub-module editing — DONE

Asked for after Phase 2 ("minor issues"). What was built:

- **Process stages** (V7: `process_stages`, `process_progress`). These are per-project milestones
  that every sub-module has automatically.
  - Each sub-module records, per stage: status (not started, in progress, done, skipped),
    planned date, done date, done by, note, and days late.
  - The migration seeds CR_AUTOMATION only, with these stages in order:
    1. Requirement done by SME
    2. Requirement clear to developer
    3. Development started
    4. CIQ generation done
    5. Validation YAML
    6. MOP generation
    7. Execution YAML
  - Other projects start with no stages.
- **Who can do what with stages**:
  - Add, rename, reorder, choose a team, or archive/restore a stage: `project.config`
    (Configure → Process stages).
  - Set a planned date: `assignment.manage`.
  - Mark status, done date or note:
    - managers can always;
    - if the stage names a team, members of that team can;
    - if it doesn't, people assigned to the sub-module or holding `deliverable.update` can.
  - Signed-off sub-modules refuse changes.
  - Every change is audited (label PROCESS), so it shows in the timeline.
- **Sub-module page**:
  - rename the sub-module (`module.edit`, name unique on its module);
  - a Process panel;
  - a deliverables editor: a status select per row, and rolled-up rows open to each
    sub-activity's own select;
  - "team & dates" per sub-activity, which assigns people with start and due dates.
- **Timeline**:
  - a "Now" summary on top (status, current stage, late stages, who is working, open defects,
    blockers, last activity);
  - each day collapsed to one line, opening to every event with time, who and detail;
  - repeats merged (×N), filters by kind, and expand/collapse all.
- **Schedule**: a list of process dates that are late or due in the next 14 days.
- **Not changed**: the Drift page compares hashes across environments (code drift), not dates.
  Date slippage lives on Schedule and on process stages.
- **Verified**:
  - backend tests: 272, including `ProcessStagesTest`;
  - MySQL tests: 54, with V7 applied;
  - e2e: 501/501;
  - frontend: vitest 52, typecheck, build;
  - the 2 Dec production dump migrated V4→V7 with the CR_AUTOMATION seed correct, and the real
    snapshot and pages render.

## Phase 3 — Tickets (discussions become trackable; Defects merged) — DONE (3f33a53)

**Model.** `threads` gain (migration **V7**): `type`
(`question | issue | delay | redesign | defect`), `stage_id`, `assignee_id`, `severity`,
`due_date`, `resolved_at`; for delay: `delay_days`, `cause`; for defect: `ticket_key`,
`child_req_id`, `phase`. New `ticket_stages` (label, order, category `open | active | closed`),
seeded Open, In progress, Resolved, Won't fix; admins add more (e.g. Awaiting vendor, In review).
New `ticket_events`: every stage change, for history and time-in-stage (same pairing method as
step timing). Delay causes: admin-editable list (dependency, environment, CIQ/input, defect,
resources, redesign, other).

**Migration of Defects.** Each defect becomes a `defect` ticket on its sub-module, stage mapped
Open→Open, Investigating→In progress, Fixed→Resolved, assignee text matched to an account where
it can be (otherwise kept in the body). The `defects` table is dropped one release later, after
the copy has been checked.

**Screens.** Tickets board (replaces Defects): Kanban by stage, filters by module, sub-module,
type, assignee, overdue. Every module and sub-module screen lists its own tickets with status.
Opening a Delay ticket notifies that sub-module's assignees; assignment and stage changes notify
the assignee and opener.

**Permission.** New key `ticket.manage`: move or assign anyone's ticket. Anyone with
`project.view` opens tickets and comments; the assignee moves their own.

**As built.**

- Migration is **V8** (`V8__tickets.sql`); V7 went to process stages. Ticket columns live on
  `threads`; `ticket_stages`, `ticket_settings` (delay causes) and `ticket_events` are new.
  Existing topics become open questions (archived ones Resolved), numbered per project. Each
  defect is copied to a defect ticket with its description as the first comment, and any name
  that matched no account kept in that text. Roles holding `defect.assign` get `ticket.manage`;
  the `defect.*` keys are removed. `defects` stays, unread, for one release.
- Checked on a copy of the 2 Dec dump through the API (V4 → V8): 3 defects became tickets with
  the right stages, severities, keys and assignee; admin and sub-admin carry `ticket.manage`.
- API: `POST /api/v1/tickets`; `PATCH /api/v1/tickets/{id}` (details, `assignee_id`,
  `stage_id`); `POST|PATCH /api/v1/tickets/stages[/{id}]`; `POST /api/v1/tickets/stages/order`;
  `PATCH /api/v1/tickets/settings`. `POST /api/v1/discussions/threads` still works and raises a
  question. Comments and archiving stay on `/api/v1/discussions`. The Defects API is gone.
- Rules: anyone with `project.view` raises and comments; the opener edits title and fields;
  assignee or `ticket.manage` moves; `ticket.manage` assigns and sets due dates; `project.config`
  edits stages and delay causes (at least one open stage always stays; entering a closed stage
  stamps `resolved_at`, leaving it clears it). A delay needs days and one of the causes; a defect
  needs a severity and a phase.
- Notifications (kind `ticket`, link `/tickets?ticket=<id>`): a delay tells the people assigned
  to its sub-module, sub-activities and module; assignment and stage changes tell the assignee
  and the opener. Never the person acting.
- Snapshot: `tickets` (every live ticket, also hanging off modules, sub-modules and
  sub-activities as `threads`), `config.ticket_stages`, `config.delay_causes`, `ticket_timing`
  (median days per stage over finished stays). Overdue is worked out on the client.
- Screens: **Tickets** board (Kanban by stage, drag to move, filters in the URL — module,
  sub-module, type, assignee, overdue, mine, search — and a drawer from `?ticket=`); `/defects`
  redirects to `/tickets?type=defect`. Module and sub-module screens list their tickets (open
  first, closed on request) with the same detail. The sub-module timeline's Now box shows open,
  overdue and delay tickets, with a "ticket" filter. Configure → Ticket stages and delay causes.
  The nav tab shows how many of your own tickets are overdue.
- Tests: `TicketsTest` (21), MySQL `TicketStorage` (4), `tickets.test.ts` (8); e2e ticket trials
  per role plus types, notifications, closing and the old route — 645/645.
- Follow-up the same day: a searchable sub-module picker (find any sub-module from its own page;
  search box on the Matrix; searchable pickers on the work log and tickets). Logging work now asks
  for module → sub-module → sub-activity; when a sub-module has sub-activities one must be chosen
  (enforced by the server too), and an entry can be moved to another sub-module its author may log
  on. e2e 649/649.
- Follow-up: Pipeline tracks itself (V9 `process_stages.column_keys`, `optional_column_keys`). A
  process stage can follow deliverable columns (Configure → Process stages → "follow deliverables"):
  it is then never marked; in progress once any followed cell moves, done when every required one is
  done or not required (done date and who come from the last cell). Each followed column is
  required or not required for the stage (not required = moves it, never holds it back). Planned
  date, note and skip stay manual; marking it by hand is refused (409). Nothing is linked by the
  migration — links are generic, chosen and changed in Configure.
- New cell status "Not required" (`notrequired`, tone `na`): every column accepts it (not in the
  click cycle; picked on the sub-module's deliverables), it is out of both sides of readiness, never
  "missing", rolls up below done, settles promotion gates and tracked stages; "confirm loaded in
  prod" leaves it alone.
- The Pipeline has one column per process stage plus Finished; each sub-module sits at the first
  unfinished stage after the furthest one reached, and earlier unmarked stages show on the card.
  Readiness buckets stay as a toggle and as the fallback. The sub-module header shows "at <stage>".
  Tests: backend 313, frontend 70, e2e 665/665; dump upgrade V4 → V9 clean.

## Phase 4 — Navigation and screens — DONE (c157e5b)

As built (frontend only, no migration):
- **Top nav:** Overview · My work · Matrix · Pipeline · Schedule · Tickets · Drift, plus an
  **Admin ▾** menu (Configure · Access · Audit). The "Sub-module" and "Library" tabs are gone.
  Pipeline stays — the user asked for it to be linked and tracked after this plan was written.
- **Overview** (`/`): readiness figures as before, plus a delivery block — sub-modules per process
  stage (late counts, finished bar), days lost to delays by cause, open tickets by stage with
  overdue counts, overdue assignments. Helpers in `lib/shared/overview.ts` (tested).
- **Sub-module screen tabs** (`?tab=`): Deliverables (with handover and sub-activities) · Process ·
  Checklist · Team · Tickets · Timeline (log work, timeline, last run, artifacts) · Links. Counts on
  the tabs: readiness, stages done, people, open tickets, links.
- **Configure tabs** (`?tab=`): Project (projects, modules, link types) · Columns & environments
  (columns, environments, status vocabulary) · Workflow (process stages, ticket stages and delay
  causes, work-log settings, readiness buckets) · Checklists · Team & assignments · Wording.
- **Library** became "Add a sub-module": create directly, or clone from the library.
- Hard-coded "sub-module"/"sub-activity" text on the matrix, audit, schedule, deliverables, process
  and checklist screens now uses the project's wording.
- Fix found on the way (user report "adding a key in matrix is not working"): a column name over
  40 characters made a key the database rejected → 500. The UI now caps the derived key (40, or 24
  per-environment) and shows it; the server refuses over-long keys, labels and names with 422.
- Tests: frontend 74, backend 313, e2e 667/667; every screen and tab renders on the real dump.

## Clean-up — V10 — DONE (uncommitted)

Done on 7 Dec 2026, earlier than the "one release later" first planned, at the user's request.
- V10 drops the `defects` table, `threads.legacy_defect_id`, `sub_modules.owner`, and the "owners"
  list in `project_config_entries`, and narrows that table's list CHECK to stages and link types.
- The owner field is gone from the sub-module record, the API (create and PATCH ignore a stray
  `owner`), the snapshot and the frontend types; the `was "X"` hint is gone. The "owners" config
  list returns 422, not 500.
- Upgrading the 2 Dec dump (3 defects, 18 typed owners, 7 owner names) runs V5 → V10 cleanly, and
  the 3 defect tickets remain. **The typed owner names and the old defect rows are deleted for good:
  back up before deploying.**
- `e2e-sweep.js` and `e2e-shape.js` no longer use defects or the owner field (they had been stale
  since Phase 3). The sweep still needs production-like data (a QA role, its own login).
- Tests: backend 313, frontend 74, e2e-roles 665/665, e2e-shape 0 missing.

## How each phase is built

- Flyway migration per phase (V5–V8: assignments, work log, process stages, tickets), MySQL.
- Domain rules pure and tested (schedule flags, working-day maths, ticket timing), use cases with
  `actor.require(...)`, `MutationSupport` audit + revision bump, snapshot views.
- Java tests per use case, plus `JdbcRepositoriesMySqlTest` coverage for new repositories.
- TypeScript mirror (`lib/shared/permissions.ts`, views) updated in the same change.
- `scripts/e2e-sweep.js` / `e2e-shape.js` extended with every new write and field.
- Each phase is deployable on its own.
