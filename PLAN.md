# MTMS — project-management additions: plan

Status: **Phase 0 done (3 Dec 2026, uncommitted); Phases 1–4 not started.**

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

## Phase 1 — Team assignments — DONE (uncommitted)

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

## Phase 2 — Daily work log, leave, schedule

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

## Phase 3 — Tickets (discussions become trackable; Defects merged)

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

## Phase 4 — Navigation and screens

- **Top nav:** Overview · Matrix · Schedule · Tickets · My work · Drift, and an admin menu with
  Configure · Access · Audit.
- **Overview** takes over from the Pipeline page (removed): stage buckets stay, driven by the
  same `stageIndex` rule, plus delay analytics (days lost by cause, open tickets by stage,
  overdue assignments).
- **Sub-module screen tabs:** Deliverables · Checklist · Team · Timeline · Tickets · Links.
- **Configure tabs:** Project · Columns & environments · Workflow (pipeline stages, ticket stages,
  delay causes, work-log settings, leave types) · Checklists · Team & assignments · Wording.
  Library moves into "Add sub-module".
- Hard-coded "sub-module" text replaced with the project's own wording (`AppShell.tsx:30`,
  `audit/page.tsx:95,125`, `pipeline/page.tsx:32`).

## How each phase is built

- Flyway migration per phase (V5–V8), MySQL.
- Domain rules pure and tested (schedule flags, working-day maths, ticket timing), use cases with
  `actor.require(...)`, `MutationSupport` audit + revision bump, snapshot views.
- Java tests per use case, plus `JdbcRepositoriesMySqlTest` coverage for new repositories.
- TypeScript mirror (`lib/shared/permissions.ts`, views) updated in the same change.
- `scripts/e2e-sweep.js` / `e2e-shape.js` extended with every new write and field.
- Each phase is deployable on its own.
