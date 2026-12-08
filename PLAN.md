# MTMS — project-management additions: plan

Status: **Phases 0–5 done and pushed to `addn` (last code commit f0fc93a, 7 Dec 2026); release V5–V14 built, not yet deployed.** Phase 6 (team leave, planning in days, UI refresh) planned 8 Dec from the PM's review.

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

## Clean-up — V10 — DONE (15af373)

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

## Phase 5 — Oversight: super admin, org admin, people — DONE

Asked for on 7 Dec 2026. Not started.

### What was asked, as read

Three admin levels, from the top:

| Level | Who | Sees | Can do |
|---|---|---|---|
| **Super admin** | the platform | everything, in every organisation | everything |
| **Org admin** (new) | the company owner | every project and every person in the organisation, and every request | comments and requests to project admins; inside a project, whatever role they are given there |
| **Project admin** | today's Admin of a project | their project | run it, as now |

"Organisation" means the company (today's tenant). Where a screen says "organisation" but
means a project, it is reworded. A person is found by **email**, and one email has one name
everywhere: **one email is one person across every organisation**, with one name and one login.

### Decisions taken (7 Dec)

| # | Question | Answer |
|---|---|---|
| 1 | Same email in two organisations | **One person**: one account, one name, one password, and access to several organisations. |
| 2 | Who can make an Org admin | The super admin, and anyone who is Admin over the whole organisation. |
| 3 | What an Org admin can do | Watch everything and send requests, **and** invite people and give out project roles. |
| 4 | Org admin's comments to project admins | Tracked requests, with status and replies. |
| 5 | An "overloaded" flag on people | **Dropped.** The People screen shows the facts (assignments, due dates, hours, leave) and the Org admin judges. The "not on anything" filter stays. |

Projects that belong to no company go into an organisation of their own (e.g. "Singles").
Projects always belong to an organisation.

### Where things stand (checked on the 2 Dec dump)

- A person is a `users` row per organisation. `(tenant_id, email)` is already unique: 14 people,
  14 emails, 1 organisation, 5 projects, 1 super admin.
- **4 of the 14 people have their email as their name**, from onboarding before "Their name"
  existed (Sept).
- Names on records are text copies taken at the time: `audit_entries.who`, `cells.changed_by`,
  `fni_closed_by`, `done_by`, `by_name`, `promoted_by` and others. Today they all still match a
  person, but renaming someone leaves the old name on everything they did.
- Organisation-wide access already exists (a `memberships` row with no project). 2 in
  production. An organisation-wide **Admin** is a full admin on every project. Per-project rows
  add to it; the union is already how permissions are worked out.
- The super admin console shows **counts only, by design**: "a platform operator provisions
  organisations, they do not work inside them" (`PlatformView`). This phase reverses that
  decision on purpose, because the super admin is to see everything.

### 5a. People: one account per email, across organisations — DONE (b7cd2e2)

Today a person is one `users` row **per organisation**: the same email in two organisations is
two accounts, with two passwords and possibly two names. That changes:

- **An account is global**: email (unique, case-insensitive), name, password, super-admin flag.
  The organisation moves off the account onto an **organisation membership** row (account,
  organisation, status, joined), so someone can be active in one organisation and deactivated in
  another. Project and organisation-wide role rows stay as they are, keyed per organisation.
- **Signing in** is by email and password once. Someone in one organisation lands in it, as
  today. Someone in several picks one, and the header gets an **organisation switcher** beside
  the project switcher. The session, and every access check, carries the chosen organisation,
  as it carries the project today.
- **Inviting an email that already has an account** adds that person to the organisation. No
  second account is made, and their name and password are kept. The invite form says so ("already
  has an account; their name is …").
- A suspended organisation shuts its members out of **that** organisation only.
- Migration (V11): production has 1 organisation and 14 unique emails, so every account maps
  one-to-one. The migration refuses to run if two rows share an email, rather than merging them
  silently.
- Emails are trimmed and lower-cased on every way in (invite, console, profile, sign-in).
- A name is required and may not be an email. The 4 people named by their email are flagged on
  the People screen ("set a name") until fixed. Accepting an invitation asks for the name.
- **Names are unique across accounts** (case-insensitive), so a name always means one person.
  The dump has no clashes.
- **Renaming someone renames them everywhere.** In the same transaction, every stored copy of
  the old name, in every organisation they belong to, is rewritten: audit, cells, step records, tickets,
  promotions, process progress and the rest. This is safe because names are unique. It is
  cheaper than adding a user id to every table, and it fixes old records too.
- Every person picker shows **name · email**, so two people can never be confused.

**As built (7 Dec), and where it differs from the above:**

- V11 adds `accounts` (email, name, password, super-admin flag, last sign-in, last organisation).
  `users` stays as the person's **seat** in one organisation (status, invitation) and gains
  `account_id`. Every foreign key to a user is unchanged. `users.email`/`display_name` remain as
  copies, kept in step on every write. No separate membership table was needed.
- Two rows with one email are **merged**, not refused: the row that signed in last gives the name
  and password. Production has none, as checked on the 2 Dec dump (14 users → 14 accounts, every
  email, name, password and super flag unchanged).
- Signing in lands in the organisation used last. The project switcher lists "Other
  organisations". `POST /auth/switch-organisation` issues a new session there.
  `GET /auth/organisations` lists them. Neither needs a project, so someone whose current
  organisation has nothing to open is offered the others on the sign-in screen rather than being stuck.
- Joining a second organisation: the invitation page asks for the **existing** password and
  never replaces it.
- An admin may not reset the password of, or rename, someone who is also in another organisation.
  Only the person or a super admin can. Otherwise one organisation's admin could take over an
  account used in another.
- Forgotten password sends one link per account, not one per organisation.
- Names: trimmed, at most 120 characters, no '@', unique across accounts. A rename rewrites the
  stored name in every organisation the person is in (audit, cells, sign-offs, drift, leave,
  process, tickets, settings). `domain_events` and `platform_audit` are left as history.
- People named by their email show a "needs a name" tag on Access. **Not done yet:** asking for the
  name on acceptance, and name · email in every person picker. These moved to 5c.
- Tests: 325 backend (MySQL), 74 frontend, e2e roles 665/665, shape 0 missing, access 69/69, and a
  live cross-organisation run 25/25. That run covered joining with the existing password, a
  clashing name, an email as a name, switching, landing on the last organisation, and getting out
  of an organisation with no projects.

### 5b. The Org admin role, and what the super admin sees — DONE (209712e, a41c36a)

- Two new permission keys:
  - `org.monitor`: the oversight screens (all projects, all people, all requests).
  - `org.request`: raise requests to project admins.
- A new seeded role, **Org admin**, granted **organisation-wide**, with:
  - `project.view`, `org.monitor`, `org.request`, `admin.audit.view`
  - `admin.users.manage` and `project.members.manage`: invite people, and give or take away
    their project roles
  
  It cannot change the work itself (configuration, deliverables, sub-modules, tickets) or edit
  role definitions. A per-project role on top adds that role's rights in that project only
  ("works as that role").
- Who can make someone an Org admin: the super admin (console, beside today's organisation
  admins) and an organisation-wide Admin (Access screen).
- **Super admin**: holds `org.monitor` and `org.request` in every organisation. From the console,
  "Open" on an organisation goes to its oversight screens, and from there into any project. In
  another organisation's projects this is read-only; in their own, nothing changes. Every
  opening of another organisation is written to the platform log.
- The seeded roles in every existing organisation get the new keys where they belong. Admin
  gets both, because it already has every key.

**As built (7 Dec), and where it differs from the above:**

- V12 adds `org.monitor` and `org.request` to every organisation's Admin role and creates
  the Org admin role (`orgadmin`). Sub-admin does not get them: oversight belongs to the owner.
  `deploy/bootstrap.sql` seeds the same.
- **Org admin = everything except editing role definitions** (changed 7 Dec at the user's
  request; first built as watch-only). It is set **once, organisation-wide**, and covers every
  project, including ones created later: work, configuration, creating projects, people,
  oversight and requests. They can also give any role on a project, including a project's Admin
  role, whose only extra key (editing roles) counts organisation-wide only.
- Making, changing or removing an Org admin needs an organisation-wide Admin (or the super
  admin), so one Org admin cannot appoint another.
- The console lists **Org admins** on their own row under each organisation, with add and remove.
  They are not counted as administrators (that list is now roles with `admin.users.manage`,
  minus Org-admin-shaped ones).
- **Super admin:** holds view, audit, `org.monitor` and `org.request` in every organisation.
  "Open" on the console seats their account in that organisation with **no role**, writes
  `organisation.opened` to the platform log, and switches the session there. They see every
  project, and changing work needs a role, as for anyone. Their existing repair powers (roles,
  people, admins) are unchanged. Signing in afterwards lands where they were last, as for
  everybody.
- Tests: backend 337 (MySQL), including `OrgAdminTest` (11). Frontend 74. e2e-roles 682/682
  (new Org admin and super-admin sections, repeatable on one database), access 69/69, shape 0
  missing, cross-organisation 25/25. V12 applied to a copy of the 2 Dec dump.
- Noticed on the 2 Dec dump: in production, the roles Release mgr, DevOps, QA and `engg`
  hold **no permissions at all**. That is unrelated to this change, but anyone on them can see
  nothing. Worth a look before the deploy.

### 5c. Oversight screens — DONE (ddf58e5)

A new **Organisation** item in the top nav, shown with `org.monitor`. Tabs use `?tab=`, like
Configure and the sub-module screen. The screens are built from the existing parts (`PageTitle`,
`SectionHeading`, `Chip`, `StatusMarker`, `Bar`) and laid out like Overview and Schedule, so
they look like the rest of the app.

- **Projects**: one row per project:
  - readiness, sub-modules per process stage and how many are late
  - open and overdue tickets, overdue assignments
  - number of people on it, last activity
  
  Clicking a row opens that project's Overview.
- **People**: one row per person, by email:
  - name, email, and each project they are on with their role there
  - active assignments, due this week, overdue
  - hours logged this week and last week
  - on leave today or soon
  
  Filters: *not on anything* (free to take work), *by project*, *on leave*. No "overloaded" label:
  the figures are shown and the Org admin judges.
- **Person**: their assignments across every project on one timeline (the Schedule bars),
  recent work log, leave, and the requests about them. Reached from People or from any name.
- **Requests**: see 5d.

The super admin console gets the same figures per organisation (projects, people, open
requests), with "Open" going to the screens above.

**As built (7 Dec):**

- `GET /api/v1/organisation/oversight?today=` (`OversightService`), for `org.monitor` held
  organisation-wide or the super admin. Each project is read through `SnapshotService` as the
  reader sees it, so the figures equal that project's Overview, Pipeline and Schedule. The stage
  a sub-module is at uses the same rule as the Pipeline screen. `today` comes from the browser.
- **Organisation** in the top nav, with tabs Projects, People and Person (`?tab=`, `?person=`).
  - Projects shows readiness, sub-modules per process stage, late, open and overdue tickets,
    overdue work, people and last change. Clicking a row opens that project.
  - People shows projects and roles, open, due this week, overdue, hours this and last week, and
    leave. Filters: not on anything, on leave, by project, by name or email.
  - Person shows open assignments across projects on one date line with today marked, leave for
    the next two weeks, and the recent work log.
- The console's **Open** now lands on the Organisation screen.
- Tests: `OversightServiceTest` (4), backend 340 on MySQL, e2e-roles 685/685 (oversight checks for
  the Org admin, the super admin and a refused developer), access 69/69, shape 0 missing,
  cross-organisation 25/25, and the production build passes.
- **Leftovers, done 7 Dec after 5e:**
  - Names link to the person's page on the Organisation screen for an Org admin or the super
    admin, and are plain text for everyone else. This covers the Access tables, the Schedule
    rows, a sub-module's team chips and the Assignments grid.
  - Every person picker shows "name · email": tickets, teams, assignments, leave, Access and the
    Schedule filter.
  - An invitation link is checked first (`POST /api/v1/auth/invitation`), which tells the page
    whether it is a new account, an existing account joining, or a reset. A new person confirms
    or changes their name when they accept; a name that is taken or contains an email is
    refused, and the link still works. An existing account keeps its name.
  - Tests: backend 348 on MySQL, e2e-roles 704/704 twice, access 69/69, shape 0 missing,
    cross-organisation 25/25, and the build passes. (Open requests in the console came with
    5d.)

### 5d. Requests: comments from the Org admin to project admins — DONE (33f569d)

- A request belongs to a project and names a **kind**:
  - *Release*: free this person from the project.
  - *Assign*: give this person work here.
  - *Note*: a plain comment to the project's admins.
  
  Release and Assign name a person, by email. Every request carries a note and an optional
  date.
- Status: **open → accepted / declined → done**. Each change is stamped with who and when. There
  is a reply thread on every request.
- **Who gets it**: everyone who can manage people on that project (`assignment.manage` or
  `project.members.manage`). They are notified (new notification kind `request`), and the raiser
  is notified of replies and status changes.
- **Where it shows**:
  - the Org admin's Requests tab, across all projects
  - a Requests tab in the project's Admin menu, with a count badge
  - the person's page
- Accepting a *Release* request does not take anyone off anything by itself. The project admin
  ends the person's assignments, as they would today, and marks the request done. A request is a
  conversation, not a hidden switch.
- Migration: `resource_requests` and `resource_request_comments`, plus the new notification
  kind.

**As built (7 Dec):**

- V13: `resource_requests` and `resource_request_comments`. Names on them follow a rename like
  every other recorded name.
- `RequestUseCases` and `/api/v1/requests`:
  - `GET` lists the open project's requests; `?scope=organisation` lists every one.
  - `POST` sends one. It needs `org.request` held organisation-wide, or the super admin.
  - `PATCH /{id}/status` and `POST /{id}/comments` answer and reply.
  - Statuses only move open → accepted or declined, then accepted → done. Each move records who
    and when.
  - Somebody who cannot see a request is told it does not exist.
- **Who is notified:** whoever manages people on that project through a role there. Org admins
  and Admins hear only when the project has no such person, so they are not told about every
  request in the organisation. The sender hears of each status change and reply.
- **Screens:**
  - The Organisation screen has a **Requests** tab with a send form and the list. The person
    picker shows name · email.
  - The Person tab lists requests about that person, with a "Send a request about…" button.
  - The Admin menu has **Requests** for people managers, with a count of open requests on the
    menu and the entry.
  - The console shows open requests per organisation.
- **Tests:**
  - `RequestsTest` (7).
  - Backend: 347 on MySQL.
  - e2e-roles: 702/702 twice, with 17 request checks.
  - access 69/69, shape 0 missing, cross-organisation 25/25.
  - The production dump copy upgrades to V13.
  - The production build passes.

### 5e. Wording — DONE

- One meaning per word on every screen: **Organisation** is the company, **Project** is a
  project.
- Every screen that says "organisation" but means a project is reworded. There are about 8 files
  with organisation text.
- Role names as shown: Super admin, Org admin, Admin (all projects, when granted
  organisation-wide), and the project roles as they are.

**As built (7 Dec):**

- Checked every "organisation" on screen and in service messages. None of them meant a project.
  Teams and roles do belong to the organisation, so "not in this organisation" is right there.
- The role names are now used everywhere. "Organisation administrator" was ambiguous next to
  "Org admin", so it now reads "an Org admin, an Admin of all projects or the super admin".
- An organisation-wide grant reads "all projects" on screen: the "All projects" column,
  "Grant on all projects", "Access to all projects". The console says Admin instead of
  administrator.
- The Access page legend lists Super admin, Org admin, Admin, Sub-admin and the other roles. The
  Admin and Sub-admin descriptions no longer say "everything in the organisation".
- The refusal text on the Organisation screen was garbled; it is fixed.
- Left alone: the sign-in tagline "Organization Management System", because it is the product's
  name, and the general "ask an administrator" hints.

### Order

1. **5a** (accounts, names and emails): V11. It is the largest step, because sign-in, the
   session and access checks change. It goes first because everything after it relies on "one
   email, one person".
2. **5b** (role and access): migration V12, `e2e-roles.js` extended to the Org admin (sees
   everything, changes nothing) and to the super admin in another organisation.
3. **5c** (screens).
4. **5d** (requests): migration V13.
5. **5e** (wording).

Each step can be deployed on its own.

### Still to decide

- Whether an Org admin can edit role definitions (`admin.roles.manage`). Planned: no.
- How the account and the organisation are named once someone is in several organisations: the
  header shows "Organisation · Project".

## Phase 6 — Team leave, planning in days, a livelier UI, allocation — PLANNED

### What was asked (project manager's review, 8 Dec)

> Team leaves and plan missing. Plan in calendar days or work days, that also shows interleaving
> leaves of the team. UI: have a look at many other tools to improve it; the UI is very dull.

Read as four things:

1. **Team leave** — one place to see who is away, for the whole team, by day.
2. **A plan** — a timeline of the work: what runs when and who is doing it.
3. **Planned in days** — work is given as "5 working days" or "7 calendar days", not only as two
   dates, and the end date moves around weekends, holidays and that person's leave.
4. **A livelier UI** — learn from the tools people already use, and stop looking grey.

### Where things stand

- **Production has none of it yet.** Production is at V4. Leave, holidays, working days, the
  work log and the Schedule screen came in Phase 2 (V6) and ship with the undeployed V5–V14
  release. Some of this review may be about production as it is today. **Deploy first, then
  show the PM the Schedule screen** before building more.
- **What exists after the deploy:**
  - Leave and holidays are recorded in Configure → Work log & leave, or by each person under
    My work → My leave.
  - Schedule shows one row per person per assignment over six weeks:
    - a planned bar from `planned_start` to `due_date`
    - an actual line
    - log dots
    - hatched leave days
  - "Due in N days" counts working days.
- **The gaps:**
  - **Leave belongs to a project.** `leave_entries.project_id` is NOT NULL. Someone on leave
    has to be entered once per project, and leave entered in project A is invisible to
    project B's plan. Holidays are per project too.
  - **No team leave view.** Leave only appears inside a row of work. Someone with no
    assignment, or leave outside the six weeks, is never seen. There is no month grid of
    people × days.
  - **Plans are two dates.** There is no duration and no unit, and nothing notices when leave
    lands inside planned work.
  - **The Schedule is a list of rows, not a plan.** There is no module/sub-module grouping, no
    zoom, no drag, no today line across the work, and no per-person lane.
  - **The look.** The design tokens (`globals.css`) are monochrome on purpose: "status is
    carried by fill, outline and glyph, never by red/amber/green", square corners, one steel
    accent. That is the "dull".

### What other tools do (the review asked for this)

| Tool | What is worth taking |
|---|---|
| **Float**, **Resource Guru**, **Teamdeck** (resource planners) | People as rows, days as columns. Work bars and leave blocks on the same lane, so a clash shows by itself. Each person's daily load shown as hours or %. Weekends collapsible. |
| **Jira Plans / Timeline**, **TeamGantt**, **monday Gantt** | Grouped timeline (epic → story); drag to move, drag the end to resize; today line; zoom week / month / quarter; dependencies as arrows; durations in working days that skip non-working days. |
| **Asana** | Timeline plus Workload views of the same data; a project colour that follows the work everywhere; avatars on every task. |
| **Linear** | Calm but not grey: a coloured status icon per state, a project colour, small radius, quick keyboard use (⌘K), crisp empty states, fast feel. |
| **ClickUp**, **monday** | Status as coloured pills; "Everything" views across projects; colourful but busy. Take the colour and leave the noise. |
| **BambooHR**, **Google Calendar** (team leave) | "Who's out" strip: today / this week / next week. Month calendar with leave types in colour; public holidays as full columns. |

Shared lessons:
- Colour carries meaning: status, leave type and project.
- People are faces or initials, not text.
- One timeline is shared by work and leave.
- Drag to plan.
- Durations count working days.

### 6a. Leave belongs to the person — V16

- `leave_entries` gains `tenant_id`, and `project_id` becomes NULLable:
  - personal leave is org-wide (`project_id` NULL);
  - a holiday is org-wide (`user_id` NULL, `project_id` NULL), or project-only if a project is
    set (a client's holiday, say).
- Working days and leave types move to an organisation default. A project may override working
  days. `work_settings` keeps its row; its working days become an override.
- **Migration:**
  - copy `tenant_id` from the project;
  - the same person with the same dates and type in several projects becomes one org-wide
    entry;
  - every other personal leave becomes org-wide;
  - project holidays stay project-only. An admin can widen one to the organisation in a click.
- **Who records:**
  - a person records their own leave while "self leave" is on;
  - anyone with `assignment.manage` in any project the person works on records it for them;
  - Org admins record anyone's.
- **Seen by:** everyone in the organisation sees dates and type. The note is shown only to the
  person and to managers, as now.
- **Read by:** every working-day calculation (Schedule flags, "due in N working days",
  reminders, the plan below) reads org-wide leave plus project holidays.

### 6b. Team calendar — new screen "Leave"

- **Grid:** people × days for a month, scrollable.
  - leave as coloured blocks, one colour per leave type, with half days as half cells;
  - holidays as full grey columns, weekends shaded;
  - today's column marked.
- **"Who's out" strip** on top: today, this week, next week, with avatars.
- **Filter:** this project's team (default), one team/role, or the whole organisation. Org
  admins and the super admin get the whole organisation; it also appears as a tab on the
  Organisation page.
- **Adding leave:** click or drag over a person's cells, then pick a type, half day and note.
  The same rules as 6a decide whose row you can write on.
- **Under each day:** "N of M away", and the cell turns amber past a threshold the admin sets
  (default: a third of the team).
- **Later, not in this step:** an iCal feed per person, for Outlook/Google.

### 6c. Planning in working days or calendar days — V16

- `owners` gains two columns:
  - `duration_days` (INT NULL);
  - `duration_unit` (`working` | `calendar`, NULL when the plan is just two dates).
- **Project setting** "Plan durations in": working days (default) or calendar days. The
  assignment form offers both and starts on the project's.
- **The assignment form** (TeamPanel, AssignmentsGrid) takes a start and either a due date or a
  duration, and keeps the other in step:
  - **Working days:** the due date is found by counting forward from the start, skipping
    weekends, holidays and *that person's* leave. Example: start Mon 14 Dec, 5 working days,
    leave on Wed → due Mon 21 Dec. The form says "6 calendar days, includes 1 day of leave".
  - **Calendar days:** due = start + N − 1. Leave inside the range is shown as a warning
    ("2 days of leave inside this plan") and does not move the date.
- **Leave added later** that lands inside a planned working-days assignment:
  - the assignment gets a new flag, **leave in plan**;
  - the managers and the person get a notification;
  - the assignment row offers **"Shift due by 2 days"** in one click.
  - Dates are never moved silently. A lead may already have promised them.
- Calculated in one shared function (`lib/shared/schedule.ts`, mirrored in Java for reminders
  and the flag), with tests for weekends, holidays, half days, leave on the start day, and a
  leave that spans the whole plan.

### 6d. The Plan — the Schedule screen becomes a timeline

The Schedule screen is kept and grows, rather than being replaced. Its route, flags and filters
stay.

- **Two views of the same data:**
  - **By work:** module → sub-module → sub-activity, collapsible. Each row shows its
    assignments as bars, coloured by team/role, with initials on each bar.
  - **By person** (Float-style): one lane per person. It shows every assignment they hold *in
    this project* and *all their leave*, so the interleaving is visible at a glance. A thin
    load line under the lane shows assignments per day; for Org admins it counts across
    projects.
- **Timeline:**
  - zoom: 2 weeks / 6 weeks / quarter;
  - a today line;
  - "Working days only" toggle, which collapses weekends and holidays;
  - prod and FNI dates shown as milestones where a sub-module has them.
- **Drag:**
  - drag a bar to move it, or its end to resize it, with `assignment.manage`;
  - in working-days mode, moving keeps the duration and re-counts the end;
  - every move goes through the same API as the form, so audit and notifications are unchanged.
- **Leave on bars:** shown inside bars as a hatched gap, not only behind them.
- **Kept:** actual line, log dots, the slipping / quiet / at-risk flags, plus the new **leave in
  plan** flag.
- **Not in this step:** dependencies between assignments (arrows). Worth doing if the PM asks
  after seeing it.

### 6e. A livelier UI

- **Mock-ups first.** Two screens (My work and the Plan) in the new look, shown to the PM
  before any screen changes. Then it rolls out through the tokens and `primitives.tsx`, so most
  screens change without being rewritten one by one.
- **Proposed:**
  - **Colour with meaning:**
    - status pills (Not started grey, Active blue, Done green, Overdue red, At risk amber);
    - one colour per leave type;
    - a colour per project, picked by the admin, shown in the switcher and on Organisation
      rows;
    - the steel accent stays as the brand colour.
  - **People as avatars:** initials in a colour derived from the email, on chips, bars, grids
    and pickers, with the name on hover.
  - **Softer surfaces:** 6px radius on cards, inputs and buttons; light shadow on cards; more
    white space on dense tables; zebra rows on big grids.
  - **Navigation:** a left sidebar (icons + labels, collapsible) instead of the long top tab
    row, which already wraps on smaller screens. Project switcher at the top of the sidebar;
    inbox and profile top-right.
  - **Feel:**
    - skeleton loading instead of blank screens;
    - toasts for saved/failed;
    - empty states with one clear action ("No leave this month — Add leave");
    - ⌘K quick jump to a project, person, sub-module or ticket.
  - **Charts where numbers are lists today:** readiness rings on modules, a small burn-down on
    the project overview, a load bar per person on Organisation.
  - **Dark mode:** a token set, nearly free once the colours are tokens. Low priority.
- **Kept:** Barlow / Barlow Condensed, the density scale, and keyboard and screen-reader
  behaviour. Status still has an icon or text besides its colour, so it reads in greyscale and
  for colour-blind people.

### 6f. Allocation: how much of a person each project has — DONE (V15)

**Asked (8 Dec):** someone on two or three projects is, say, 20% on one and 30% on another; the
rest of their time is free. The admins should see that, so another project can use the free
part, or ask a project admin to give some of theirs up. The aim is to use people well across the
organisation. **Only admins and above see it.**

**What it is.** An *allocation* is a share of a person's working time that a project holds:
20%, 30%. It is what was agreed, set by hand. It is not the same as the work assigned:
Workload (the tab built in `cab1143`) counts assignments; allocation is the share promised. Both
are shown side by side, and a difference between them is itself useful. For example, 50%
allocated with nothing assigned, or 10% allocated with six open assignments.

**As built (8 Dec):**

- **V15** creates `allocations`, adds `share_project_id`, `share_percent`, `share_from` and
  `share_to` to `resource_requests`, and gives `allocation.view` and `allocation.manage` to the
  Admin, Sub-admin and Org admin roles. `deploy/bootstrap.sql` seeds them too. The super admin
  sees allocation everywhere (`SUPER_ADMIN_OVERSIGHT`) but, as with all work, sets nothing
  without a role. This differs from the plan below, which had the super admin setting shares.
- **Rules** (`AllocationUseCases`, arithmetic in `AllocationMath`):
  - a change covers only its own days, splitting the rows around it, so "70% until the 20th"
    leaves the share after the 20th as it was;
  - a change starts today or later;
  - a raise past 100% is refused with who holds the rest. An Org admin may over-allocate by
    ticking it;
  - lowering is always allowed.
- **A `share` request** is asked of the project holding the time and lists under both projects.
  Only `allocation.manage` on the giving project answers it. **Accept and give** moves the share
  at once (refused if the giver no longer holds that much) and closes the request as done.
  Accepting does **not** add the person to the asking project: Access still does that.
- **Screens:**
  - **Admin → Allocation** (`/allocation`), for a project's admins: the project's people with
    their shares here and elsewhere, and **Who is free** with **Allocate to …** and **Ask for
    more…**.
  - **Organisation → Allocation**: everybody; an Org admin sets any project's share.
  - **People** gets an "Allocated today" column and a free-time filter; **Workload** an
    allocation line under each name; **Person** an Allocation section.
  - **Requests** show what a share asks for.
- **Not built:** notifying Org admins when a project lowers a share, and the 12-week
  allocated-vs-free strip on the Person tab.
- **Verified:**
  - backend 361 tests on MySQL, including `AllocationMathTest`, `AllocationsTest` and the JDBC
    round trips;
  - frontend 88 tests and the build;
  - `e2e-roles.js` 720/720, including 16 allocation checks; `e2e-access.js` 69/69; `e2e-shape.js`
    0 missing;
  - the 2 Dec production dump upgrades through V15, with Admin, Sub-admin and Org admin gaining
    both keys.

**Data — `allocations`** (as planned):

| Column | |
|---|---|
| `tenant_id`, `user_id`, `project_id` | one person in one project |
| `percent` | 5–100, in steps of 5 |
| `from_date`, `to_date` | `to_date` optional: "50% until 31 Jan" |
| `note` | why, optional, up to 300 characters |
| `set_by`, `set_at` | who set it and when |

- A person may have several rows per project as long as their dates do not overlap. This allows
  "50% until 31 Jan, then 20%".
- **Free** = 100% − the sum of allocations on a given day. Leave is not taken from it: leave is
  shown beside it, as in Workload.
- Every change goes to the audit feed of the project it belongs to.

**Who sees it:**
- **Super admin, Org admin, and Admin of all projects:** every person, every project.
- **A project's own admins** (Admin or Sub-admin on that project): everybody on their project,
  plus *each of those people's totals elsewhere*, as project key and %. That is the point: the
  admin of ALPHA sees that Dev is 20% here, 30% on BETA and 50% free.
  - They don't see people who aren't on their project, other than through the "Who is free"
    list below.
  - They don't see notes written in other projects.
- **Nobody else.** The person themselves doesn't see it either. That is as asked; say so if the
  person should see their own allocation.
- **Rule:** shown with `allocation.view`, a new permission held by Admin, Sub-admin and Org
  admin. Super admin sees it always.

**Who sets it:**
- **A project's admin** (`allocation.manage`, new; Admin and Sub-admin) sets their own
  project's share. They can take **only what is free**: a save that would take the person over
  100% is refused with "Dev has 50% free from 14 Dec; ask BETA's admins for more" and a button
  that opens the request (below). One project can never quietly take time another was given.
- **Org admin and super admin** set any project's share. They may go over 100% only by ticking
  "over-allocate", which is shown as such everywhere. Sometimes it is meant, for a short crunch.
- Lowering or ending your own project's share is always allowed. It frees the time at once, and
  the Org admins are told.

**Asking for someone — Requests (5d) grow one kind:**
- **New kind `share`:** "Can ALPHA have 30% of Dev from 14 Dec to 31 Jan?"
  - **Who can raise it:** the admin of the project that wants the person, as well as the Org
    admin. Today only `org.request` holders raise requests, so a project admin's right to raise
    is limited to this one kind.
  - **Who it goes to:** the admins of the project(s) the person is allocated to, or the Org
    admins if the person is not allocated anywhere.
- **Accepting it applies it.** The giving project's share goes down and the asking project's
  share goes up, in one step, audited under both projects. This is the one request that changes
  something by itself. It is safe because it is the owner of the time who accepts. If the
  person is not yet a member of the asking project, accepting adds them with the role named in
  the request.
- **Declined:** nothing changes; the reply thread says why.

**Where it shows:**
- **Organisation → People:**
  - a column "Allocated", e.g. `ALPHA 20 · BETA 30 · free 50`, plus a small stacked bar;
  - a filter "At least N% free".
- **Organisation → Workload:** an allocation line under each person's name. The leave hatching
  stays.
- **Organisation → a new "Who is free" list:**
  - people with free time from a chosen date, most free first, with their skills/role and
    current projects;
  - a project admin sees this list as well, read-only, so they know whom to ask;
  - "Ask for…" opens a `share` request.
- **Project → Configure → Team & assignments:** each member's share here, their share
  elsewhere, and what is free. "Set share" is shown for those who may set it.
- **Person tab:** allocation history (who set what, when), and a 12-week strip of allocated vs
  free.

**Not in this step:**
- Hours-based capacity, e.g. "Dev works 32 h a week". Percent is enough until someone asks.
- Automatic allocation from assignments.

**Tests:**
- **Allocation:**
  - the 100% rule at the boundaries (exactly 100%, overlapping date ranges, an end date the day
    before the next start);
  - a project admin refused another project's row, and their totals view not leaking notes;
  - over-allocation by an Org admin.
- **The `share` request:**
  - accepted moves both shares atomically;
  - accepted when the giver no longer has that much to give is refused at accept time.
- **e2e:** visibility by role — Developer and QA get 403 on every allocation route.

### Order

1. **Deploy V5–V14** and show the PM the Schedule and leave as they are now. Their answer may
   change 6b–6d.
2. **6e mock-ups**, in parallel with 6a. The look decides how 6b and 6d are drawn.
3. **6a** (leave per person, V16) — everything else reads leave through it.
4. **6c** (durations, same V16) — the shared working-day function first, with tests.
5. **6b** (team calendar).
6. **6d** (the Plan).
7. **6e rollout** across the remaining screens.
8. **6f** (allocation): built first, on 8 Dec, and took V15. 6a and 6c move to V16.

Each step ships on its own. 6a and 6c share one migration if they are built together.

### Still to decide

- **Replacing the design rules.** The tokens file calls the current monochrome rules "final" and
  forbids red/amber/green for status. The review asks for the opposite. Planned: replace them,
  after the PM approves the mock-ups. Whoever owns that design bundle should agree.
- **When leave lands inside planned work:** flag and offer a one-click shift (planned), or move
  due dates automatically.
- **Default unit:** working days (planned) or calendar days.
- **Navigation:** left sidebar (planned) or keep the top tabs and only restyle them.
- **Leave approval:** leave is recorded, not requested, today. Does the PM want request →
  approve? Not planned unless asked.
- **Allocation (6f), built with the planned answers:** the person does not see their own
  allocation; a project admin's save above 100% is refused; Sub-admins set shares for their own
  project. Any of these can be changed if the PM disagrees.

## How each phase is built

- Flyway migration per phase (V5–V8: assignments, work log, process stages, tickets), MySQL.
- Domain rules pure and tested (schedule flags, working-day maths, ticket timing), use cases with
  `actor.require(...)`, `MutationSupport` audit + revision bump, snapshot views.
- Java tests per use case, plus `JdbcRepositoriesMySqlTest` coverage for new repositories.
- TypeScript mirror (`lib/shared/permissions.ts`, views) updated in the same change.
- `scripts/e2e-sweep.js` / `e2e-shape.js` extended with every new write and field.
- Each phase is deployable on its own.
