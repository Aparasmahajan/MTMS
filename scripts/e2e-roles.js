// Every edit, as every role: allowed roles must succeed AND the change must be there on re-read;
// denied roles must get 403 AND nothing may change. The snapshot each person receives must also
// carry exactly their role's permissions, because that is what the screens disable controls from.
//
//   node scripts/e2e-roles.js            # against a running API on localhost:6011
//
// Why this exists. Everything else was checked signed in as an administrator, who holds every
// permission, so a path that only breaks for somebody with less access never showed up.
//
// Needs an organisation administrator (or super admin) on a THROWAWAY database: it creates roles,
// invites one user per role, adds columns, stages, a module and sub-modules, and leaves them
// there. MTMS_E2E_EMAIL / MTMS_E2E_PASSWORD give the account; the defaults match what
// deploy/bootstrap.sql creates.

const BASE = process.env.MTMS_E2E_BASE ?? 'http://localhost:6011';
const EMAIL = process.env.MTMS_E2E_EMAIL ?? 'you@yourcompany.com';
const PASSWORD = process.env.MTMS_E2E_PASSWORD ?? 'localtest12345';
const RUN = Date.now().toString(36);
const MEMBER_PASSWORD = `e2e-${RUN}-password`;

// The seeded roles, as Permissions.SEEDED_ROLES defines them. Admin is the account running this.
const ALL = [
  'project.view', 'project.create', 'project.members.manage', 'project.config',
  'module.create', 'module.edit', 'module.clone', 'deliverable.update', 'assignment.manage',
  'prod.confirm', 'fni.date', 'fni.signoff',
  'ticket.manage',
  'admin.users.manage', 'admin.roles.manage', 'admin.audit.view',
  'org.monitor', 'org.request',
  'allocation.view', 'allocation.manage',
];
const ROLES = {
  subadmin: ALL.filter(
    (k) => !['project.create', 'admin.roles.manage', 'org.monitor', 'org.request'].includes(k),
  ),
  release: [
    'project.view', 'module.create', 'module.edit', 'module.clone', 'deliverable.update',
    'assignment.manage', 'prod.confirm', 'fni.date', 'fni.signoff', 'ticket.manage', 'admin.audit.view',
  ],
  devops: ['project.view', 'deliverable.update', 'prod.confirm'],
  dev: ['project.view', 'deliverable.update'],
  qa: ['project.view', 'deliverable.update', 'ticket.manage'],
  viewer: ['project.view'],
};

const results = [];
function check(label, ok, detail) {
  results.push({ label, ok: Boolean(ok), ...(ok ? {} : { detail }) });
  return Boolean(ok);
}

/** One signed-in person, with their own cookie jar. */
class Session {
  constructor(name) {
    this.name = name;
    this.cookie = '';
  }

  async raw(path, method = 'GET', body) {
    const res = await fetch(BASE + path, {
      method,
      headers: {
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...(this.cookie ? { cookie: this.cookie } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    for (const c of res.headers.getSetCookie?.() ?? []) {
      const pair = c.split(';')[0];
      const name = pair.split('=')[0];
      this.cookie = [...this.cookie.split('; ').filter((x) => x && x.split('=')[0] !== name), pair].join('; ');
    }
    const text = await res.text();
    let json = null;
    try {
      json = JSON.parse(text);
    } catch {}
    return { status: res.status, json, text };
  }

  async ok(label, path, method, body) {
    const r = await this.raw(path, method, body);
    if (r.status !== 200) {
      throw new Error(`${this.name}: ${label} failed with ${r.status}: ${r.json?.error?.message ?? r.text.slice(0, 160)}`);
    }
    return r.json;
  }

  async snap() {
    return (await this.ok('read snapshot', '/api/v1/snapshot')).data;
  }
}

const subModuleNamed = (s, name) => s.sub_modules.find((m) => m.name === name);
/** One person's assignment row on a sub-module, for one team (null = overall). */
const assignment = (sm, roleId, userId) =>
  sm?.owners.find((g) => (g.role_id ?? null) === roleId)?.people.find((p) => p.user_id === userId);
const cell = (sm, key) => sm?.cells.find((c) => c.column_key === key)?.status ?? '';
const stageCount = (s) => s.config.stages.length;

// Mirrors StatusVocabulary.stageIndex, so the pipeline bucket can be checked independently.
function expectedStage(percent, count) {
  if (count <= 1) return 0;
  if (percent === 100) return count - 1;
  return Math.min(count - 2, Math.floor(percent / (100 / (count - 1))));
}

/**
 * One edit, tried by one person.
 *
 * @param attempt sends the request.
 * @param changed reads a fresh snapshot (as the admin) and says whether the edit landed.
 */
async function trial(who, role, label, allowed, attempt, changed) {
  const r = await attempt(who);
  const landed = await changed();
  const tag = `${role} · ${label}`;
  if (allowed) {
    check(`${tag} · allowed`, r.status === 200, `expected 200, got ${r.status}: ${r.json?.error?.message ?? r.text.slice(0, 120)}`);
    check(`${tag} · change visible on re-read`, landed, 'the call answered but the change is not there');
  } else {
    check(`${tag} · refused`, r.status === 403, `expected 403, got ${r.status}: ${r.json?.error?.message ?? r.text.slice(0, 120)}`);
    check(`${tag} · nothing changed`, !landed, 'refused, yet the change is there');
    check(`${tag} · refusal says why`, (r.json?.error?.message ?? '').length > 10, 'no reason given');
  }
}

async function main() {
  const admin = new Session('admin');
  await admin.ok('sign in', '/api/v1/auth/login', 'POST', { email: EMAIL, password: PASSWORD });
  let s = await admin.snap();
  const projectId = s.project.id;
  const adminUserId = s.me.user_id;

  // --- A project worth editing --------------------------------------------------------------
  const MODULE = `E2E${RUN.toUpperCase()}`;
  const COL = `ciq_${RUN}`;
  const FNI = 'fni';
  await admin.ok('add module', '/api/v1/config/lists', 'POST', { list: 'modules', action: 'add', value: MODULE });
  for (const stage of ['Planned', 'In lab', 'Ready']) {
    if (!s.config.stages.some((st) => st.label === stage)) {
      await admin.ok('add stage', '/api/v1/config/lists', 'POST', { list: 'stages', action: 'add', value: stage });
    }
  }
  await admin.ok('add column', '/api/v1/config/columns', 'POST', {
    key: COL, label: `CIQ${RUN.slice(-3)}`, full: 'CIQ received', allowed: ['notcreated', 'created'], counts: true,
  });
  {
    const long = await admin.raw('/api/v1/config/columns', 'POST', {
      key: 'x'.repeat(41), label: 'LONG', full: 'Too long a key', allowed: ['notloaded', 'loaded'], counts: true,
    });
    check('columns · a key over 40 characters is refused with a reason, not a crash', long.status === 422, `got ${long.status}`);
    const longGroup = await admin.raw('/api/v1/config/columns/grouped', 'POST', {
      group_key: 'y'.repeat(25), group_label: 'LONG', full: 'Too long', allowed: ['notloaded', 'loaded'],
    });
    check('columns · a per-environment key over 24 characters is refused', longGroup.status === 422, `got ${longGroup.status}`);
  }
  s = await admin.snap();
  if (!s.config.columns.some((c) => c.key === FNI)) {
    await admin.ok('add FNI column', '/api/v1/config/columns', 'POST', {
      key: FNI, label: 'FNI', full: 'FNI final submission', allowed: ['pending', 'completed'], counts: true,
    });
  }

  // --- One person per role --------------------------------------------------------------------
  const people = {};
  for (const [key, permissions] of Object.entries(ROLES)) {
    const name = `E2E ${key} ${RUN}`;
    await admin.ok('create role', '/api/v1/roles', 'POST', { name, note: 'e2e' });
    const role = (await admin.snap()).roles.find((r) => r.name === name);
    for (const permission of permissions) {
      await admin.ok(`grant ${permission}`, `/api/v1/roles/${role.id}/grants`, 'PATCH', { permission, granted: true });
    }
    const email = `e2e-${key}-${RUN}@example.test`;
    const invited = await admin.ok('invite', '/api/v1/invitations', 'POST', {
      email, display_name: `E2E ${key} ${RUN}`, role_id: role.id, org_wide: false, project_id: projectId,
    });
    const token = new URL(invited.meta.accept_url).searchParams.get('token');
    const person = new Session(key);
    await person.ok('accept invitation', '/api/v1/auth/accept-invite', 'POST', { token, password: MEMBER_PASSWORD });
    await person.ok('open project', '/api/v1/projects/select', 'POST', { project_id: projectId });
    people[key] = { session: person, roleId: role.id, permissions, userId: (await person.snap()).me.user_id };

    const mine = await person.snap();
    const held = [...mine.me.permissions].sort();
    check(
      `${key} · snapshot carries exactly the role's permissions`,
      JSON.stringify(held) === JSON.stringify([...permissions].sort()),
      `got ${held.join(', ')}`,
    );
  }

  // --- The matrix of edits --------------------------------------------------------------------
  for (const [key, { session, roleId, permissions, userId }] of Object.entries(people)) {
    const can = (p) => permissions.includes(p);
    const SM = `SM-${key}-${RUN}`;
    await admin.ok('create sub-module', '/api/v1/sub-modules', 'POST', { module_name: MODULE, name: SM });
    const smId = () => admin.snap().then((x) => subModuleNamed(x, SM).id);
    const id = await smId();

    // Cells: deliverable.update.
    await trial(session, key, 'tick a deliverable', can('deliverable.update'),
      (p) => p.raw('/api/v1/cells', 'PATCH', { sub_module_id: id, sub_activity_id: null, column_key: COL }),
      async () => cell(subModuleNamed(await admin.snap(), SM), COL) !== '');

    // Pipeline: the stage must follow readiness, whoever made the change.
    {
      const x = await admin.snap();
      const sm = subModuleNamed(x, SM);
      check(`${key} · pipeline stage follows readiness`,
        sm.stage_index === expectedStage(sm.readiness, stageCount(x)),
        `readiness ${sm.readiness}% with ${stageCount(x)} stages put it in stage ${sm.stage_index}`);
    }

    // Target date: fni.date.
    const date = '2027-01-15';
    await trial(session, key, 'set the target date', can('fni.date'),
      (p) => p.raw(`/api/v1/sub-modules/${id}`, 'PATCH', { fni_target_date: date }),
      async () => subModuleNamed(await admin.snap(), SM).fni_target_date === date);

    // Assignments: adding people and setting dates need assignment.manage; the person assigned
    // may always move their own status, and nobody else's without the permission.
    await trial(session, key, 'assign people', can('assignment.manage'),
      (p) => p.raw('/api/v1/owners', 'POST', {
        scope_type: 'sub_module', scope_id: id, role_id: roleId, user_id: userId, due_date: '2027-01-10',
      }),
      async () => !!assignment(subModuleNamed(await admin.snap(), SM), roleId, userId));
    if (!assignment(subModuleNamed(await admin.snap(), SM), roleId, userId)) {
      await admin.ok('assign', '/api/v1/owners', 'POST', {
        scope_type: 'sub_module', scope_id: id, role_id: roleId, user_id: userId, due_date: '2027-01-10',
      });
    }
    await admin.ok('assign admin', '/api/v1/owners', 'POST', {
      scope_type: 'sub_module', scope_id: id, role_id: null, user_id: adminUserId,
    });
    const mineRow = assignment(subModuleNamed(await admin.snap(), SM), roleId, userId);
    const adminRow = assignment(subModuleNamed(await admin.snap(), SM), null, adminUserId);
    {
      const work = (await session.snap()).my_work.find((w) => w.owner_id === mineRow.owner_id);
      check(`${key} · assignment shows in their My work`, work && work.due_date === '2027-01-10' && work.team.length > 0,
        `got ${JSON.stringify(work)}`);
    }
    await trial(session, key, 'move their own status', true,
      (p) => p.raw(`/api/v1/owners/${mineRow.owner_id}`, 'PATCH', { status: 'active' }),
      async () => assignment(subModuleNamed(await admin.snap(), SM), roleId, userId).status === 'active');
    {
      const row = assignment(subModuleNamed(await admin.snap(), SM), roleId, userId);
      check(`${key} · starting stamps started_at`, !!row.started_at && !row.finished_at, JSON.stringify(row));
    }
    await trial(session, key, 'move their own due date', can('assignment.manage'),
      (p) => p.raw(`/api/v1/owners/${mineRow.owner_id}`, 'PATCH', { due_date: '2027-02-01' }),
      async () => assignment(subModuleNamed(await admin.snap(), SM), roleId, userId).due_date === '2027-02-01');
    await trial(session, key, "move somebody else's status", can('assignment.manage'),
      (p) => p.raw(`/api/v1/owners/${adminRow.owner_id}`, 'PATCH', { status: 'done' }),
      async () => assignment(subModuleNamed(await admin.snap(), SM), null, adminUserId).status === 'done');
    await trial(session, key, 'unassign somebody', can('assignment.manage'),
      (p) => p.raw(`/api/v1/owners/${adminRow.owner_id}`, 'DELETE'),
      async () => !assignment(subModuleNamed(await admin.snap(), SM), null, adminUserId));
    {
      const r = await admin.raw(`/api/v1/owners/${mineRow.owner_id}`, 'PATCH', { planned_start: '2027-03-01' });
      check(`${key} · a start after the due date is refused`, r.status === 422, `got ${r.status}`);
    }

    // Work log: anyone assigned may log on it; elsewhere only with assignment.manage. Entries
    // are visible to their author and to people who assign work.
    const SUMMARY = `E2E work ${key} ${RUN}`;
    await trial(session, key, 'log work on their own assignment', true,
      (p) => p.raw('/api/v1/work-logs', 'POST', { sub_module_id: id, hours: 2, summary: SUMMARY }),
      async () => (await admin.snap()).work.logs.some((l) => l.summary === SUMMARY));
    {
      const OTHER_SM = `UNASSIGNED-${key}-${RUN}`;
      await admin.ok('create sub-module', '/api/v1/sub-modules', 'POST', { module_name: MODULE, name: OTHER_SM });
      const otherId = subModuleNamed(await admin.snap(), OTHER_SM).id;
      const ELSEWHERE = `E2E elsewhere ${key} ${RUN}`;
      await trial(session, key, 'log work on something not assigned to them', can('assignment.manage'),
        (p) => p.raw('/api/v1/work-logs', 'POST', { sub_module_id: otherId, summary: ELSEWHERE }),
        async () => (await admin.snap()).work.logs.some((l) => l.summary === ELSEWHERE));
    }
    {
      const mine = await session.snap();
      const others = mine.work.logs.filter((l) => !l.mine);
      check(`${key} · sees others' work log only with assignment.manage`,
        can('assignment.manage') ? mine.work.sees_all_logs : !mine.work.sees_all_logs && others.length === 0,
        `sees_all_logs=${mine.work.sees_all_logs}, others=${others.length}`);
      const own = mine.work.logs.find((l) => l.summary === SUMMARY);
      check(`${key} · logging started their assignment`,
        assignment(subModuleNamed(mine, SM), roleId, userId)?.status === 'active', 'status not active');
      const r = await session.raw(`/api/v1/work-logs/${own.id}`, 'PATCH', { summary: `${SUMMARY} (edited)`, hours: 3 });
      check(`${key} · edits their own entry`, r.status === 200, `got ${r.status}`);
      const tooMuch = await session.raw('/api/v1/work-logs', 'POST', { sub_module_id: id, hours: 11, summary: 'too much' });
      check(`${key} · the daily hours limit holds`, tooMuch.status === 422, `got ${tooMuch.status}`);
    }

    // Leave: their own (members may by default); somebody else's only with assignment.manage.
    const day = `2027-0${(Object.keys(people).indexOf(key) % 8) + 1}-1${Object.keys(people).indexOf(key)}`;
    await trial(session, key, 'record their own leave', true,
      (p) => p.raw('/api/v1/leave', 'POST', { start_date: day, end_date: day, leave_type: 'Leave' }),
      async () => (await admin.snap()).work.leave.some((l) => l.user_id === userId && l.start_date === day));
    await trial(session, key, "record somebody else's leave", can('assignment.manage'),
      (p) => p.raw('/api/v1/leave', 'POST', { user_id: adminUserId, start_date: day, end_date: day, leave_type: 'Sick' }),
      async () => (await admin.snap()).work.leave.some((l) => l.user_id === adminUserId && l.start_date === day));
    {
      const x = await admin.snap();
      const theirs = x.work.leave.find((l) => l.user_id === adminUserId && l.start_date === day);
      if (theirs) await admin.ok('remove leave', `/api/v1/leave/${theirs.id}`, 'DELETE');
    }

    // Sub-activities: module.edit.
    await trial(session, key, 'add a sub-activity', can('module.edit'),
      (p) => p.raw(`/api/v1/sub-modules/${id}/sub-activities`, 'POST', { name: `part-${key}` }),
      async () => subModuleNamed(await admin.snap(), SM).sub_activities.some((a) => a.name === `part-${key}`));
    // Take it away again so the row is not a roll-up for what follows.
    {
      const sub = subModuleNamed(await admin.snap(), SM).sub_activities[0];
      if (sub) await admin.ok('remove sub-activity', `/api/v1/sub-modules/${id}/sub-activities/${sub.id}`, 'DELETE');
    }

    // Create a sub-module: module.create.
    const NEW = `NEW-${key}-${RUN}`;
    await trial(session, key, 'create a sub-module', can('module.create'),
      (p) => p.raw('/api/v1/sub-modules', 'POST', { module_name: MODULE, name: NEW }),
      async () => !!subModuleNamed(await admin.snap(), NEW));

    // Confirm loaded in prod: prod.confirm. Sets every counted column to done.
    await trial(session, key, 'confirm loaded in prod', can('prod.confirm'),
      (p) => p.raw(`/api/v1/sub-modules/${id}/confirm-prod`, 'POST'),
      async () => subModuleNamed(await admin.snap(), SM).readiness === 100);
    // Make sure it is at 100% for the sign-off, whatever happened above.
    await admin.ok('confirm prod', `/api/v1/sub-modules/${id}/confirm-prod`, 'POST');
    {
      const x = await admin.snap();
      const sm = subModuleNamed(x, SM);
      check(`${key} · a finished sub-module reaches the last stage`,
        sm.readiness === 100 && sm.stage_index === stageCount(x) - 1,
        `readiness ${sm.readiness}%, stage ${sm.stage_index} of ${stageCount(x)}`);
    }

    // FNI sign-off: fni.signoff.
    await trial(session, key, 'sign off FNI', can('fni.signoff'),
      (p) => p.raw(`/api/v1/sub-modules/${id}/fni`, 'POST', { close: true }),
      async () => subModuleNamed(await admin.snap(), SM).closed === true);
    // A closed sub-module refuses cell edits from everyone.
    if (subModuleNamed(await admin.snap(), SM).closed) {
      const r = await admin.raw('/api/v1/cells', 'PATCH', { sub_module_id: id, sub_activity_id: null, column_key: COL });
      check(`${key} · a closed sub-module refuses edits`, r.status === 400, `got ${r.status}`);
      await admin.ok('reopen', `/api/v1/sub-modules/${id}/fni`, 'POST', { close: false });
    }

    // Pipeline stages themselves: project.config.
    const STAGE = `Stage ${key} ${RUN}`;
    await trial(session, key, 'add a pipeline stage', can('project.config'),
      (p) => p.raw('/api/v1/config/lists', 'POST', { list: 'stages', action: 'add', value: STAGE }),
      async () => (await admin.snap()).config.stages.some((st) => st.label === STAGE));
    if ((await admin.snap()).config.stages.some((st) => st.label === STAGE)) {
      await admin.ok('remove stage', '/api/v1/config/lists', 'POST', { list: 'stages', action: 'remove', value: STAGE });
    }

    // Checklist: anyone may tick a step gated to their own role; a step gated to another role
    // only with project.config, and then it is recorded as an override.
    const OWN = `Own step ${key} ${RUN}`;
    const OTHER = `Other step ${key} ${RUN}`;
    const otherRole = people[key === 'viewer' ? 'dev' : 'viewer'].roleId;
    await admin.ok('step', '/api/v1/steps/library', 'POST', { name: OWN, description: '', role_ids: [roleId] });
    await admin.ok('step', '/api/v1/steps/library', 'POST', { name: OTHER, description: '', role_ids: [otherRole] });
    const lib = (await admin.snap()).step_library;
    await admin.ok('checklist', '/api/v1/steps/lists', 'POST', {
      scope_type: 'sub_module', scope_id: id, name: `List ${key}`, enforce_order: false,
      step_ids: [lib.find((d) => d.name === OWN).id, lib.find((d) => d.name === OTHER).id],
    });
    const entries = async () => subModuleNamed(await admin.snap(), SM).step_lists.find((l) => l.name === `List ${key}`).entries;
    const [own, other] = await entries();
    await trial(session, key, 'tick a step gated to their own role', true,
      (p) => p.raw(`/api/v1/steps/entries/${own.id}`, 'PATCH', { state: 'done' }),
      async () => (await entries()).find((e) => e.id === own.id).state === 'done');
    await trial(session, key, "tick a step gated to another role", can('project.config'),
      (p) => p.raw(`/api/v1/steps/entries/${other.id}`, 'PATCH', { state: 'done' }),
      async () => (await entries()).find((e) => e.id === other.id).state === 'done');
    // What the screen is told must agree with what the server just did.
    {
      const mine = subModuleNamed(await session.snap(), SM).step_lists.find((l) => l.name === `List ${key}`).entries;
      const shown = mine.find((e) => e.id === other.id);
      check(`${key} · checklist control matches the server`,
        shown.can_tick === can('project.config') || shown.state === 'done',
        `can_tick=${shown.can_tick}`);
    }

    // Tickets: anybody who can see the project raises one; the assignee moves their own;
    // ticket.manage moves or assigns anybody's; project.config changes the stages.
    {
      const ticketNamed = async (topic) => (await admin.snap()).tickets.find((t) => t.topic === topic);
      const stageNamed = async (label) => (await admin.snap()).config.ticket_stages.find((st) => st.label === label && !st.archived);
      const RAISED = `E2E ticket ${key} ${RUN}`;
      await trial(session, key, 'raise a ticket', true,
        (p) => p.raw('/api/v1/tickets', 'POST', { scope_type: 'sub_module', scope_id: id, type: 'issue', topic: RAISED, body: 'seen in lab' }),
        async () => !!(await ticketNamed(RAISED)));
      const raised = await ticketNamed(RAISED);
      check(`${key} · a raised ticket is numbered and starts open`,
        raised && raised.number > 0 && raised.stage_category === 'open' && raised.type === 'issue', JSON.stringify(raised));

      const OWN = `E2E own ${key} ${RUN}`;
      const OTHERS = `E2E others ${key} ${RUN}`;
      await admin.ok('ticket for them', '/api/v1/tickets', 'POST', { scope_type: 'sub_module', scope_id: id, topic: OWN, assignee_id: userId });
      await admin.ok('ticket for nobody', '/api/v1/tickets', 'POST', { scope_type: 'sub_module', scope_id: id, topic: OTHERS });
      const own = await ticketNamed(OWN);
      const others = await ticketNamed(OTHERS);
      const working = await stageNamed('In progress');
      {
        const seen = await session.snap();
        const mineSeen = seen.tickets.find((t) => t.id === own.id);
        const othersSeen = seen.tickets.find((t) => t.id === others.id);
        check(`${key} · told they may move their own ticket`, mineSeen?.can_move === true, JSON.stringify(mineSeen?.can_move));
        check(`${key} · told whether they may move somebody else's`, othersSeen?.can_move === can('ticket.manage'),
          JSON.stringify(othersSeen?.can_move));
        check(`${key} · told whether they may assign`, othersSeen?.can_assign === can('ticket.manage'),
          JSON.stringify(othersSeen?.can_assign));
      }
      await trial(session, key, 'move a ticket assigned to them', true,
        (p) => p.raw(`/api/v1/tickets/${own.id}`, 'PATCH', { stage_id: working.id }),
        async () => (await ticketNamed(OWN)).stage_id === working.id);
      await trial(session, key, "move somebody else's ticket", can('ticket.manage'),
        (p) => p.raw(`/api/v1/tickets/${others.id}`, 'PATCH', { stage_id: working.id }),
        async () => (await ticketNamed(OTHERS)).stage_id === working.id);
      await trial(session, key, 'assign a ticket', can('ticket.manage'),
        (p) => p.raw(`/api/v1/tickets/${others.id}`, 'PATCH', { assignee_id: userId }),
        async () => (await ticketNamed(OTHERS)).assignee_id === userId);
      await trial(session, key, 'set a due date on a ticket', can('ticket.manage'),
        (p) => p.raw(`/api/v1/tickets/${own.id}`, 'PATCH', { due_date: '2027-01-01' }),
        async () => (await ticketNamed(OWN)).due_date === '2027-01-01');
      await trial(session, key, 'retitle a ticket they raised', true,
        (p) => p.raw(`/api/v1/tickets/${raised.id}`, 'PATCH', { topic: `${RAISED} (edited)` }),
        async () => !!(await ticketNamed(`${RAISED} (edited)`)));
      await trial(session, key, "retitle somebody else's ticket", can('ticket.manage'),
        (p) => p.raw(`/api/v1/tickets/${others.id}`, 'PATCH', { topic: `${OTHERS} (edited)` }),
        async () => !!(await ticketNamed(`${OTHERS} (edited)`)));
      const STAGE = `Stage ${key} ${RUN}`.slice(0, 60);
      await trial(session, key, 'add a ticket stage', can('project.config'),
        (p) => p.raw('/api/v1/tickets/stages', 'POST', { label: STAGE, category: 'active' }),
        async () => !!(await stageNamed(STAGE)));
      const made = await stageNamed(STAGE);
      if (made) await admin.ok('archive ticket stage', `/api/v1/tickets/stages/${made.id}`, 'PATCH', { archived: true });
    }
  }

  // --- Tickets: types, delay notifications, closing, the old route --------------------------------
  {
    const smId = subModuleNamed(await admin.snap(), `SM-dev-${RUN}`).id;
    const ticketNamed = async (topic) => (await admin.snap()).tickets.find((t) => t.topic === topic);
    const post = (who, body) => who.raw('/api/v1/tickets', 'POST', { scope_type: 'sub_module', scope_id: smId, ...body });
    const viewer = people.viewer.session;

    let r = await post(viewer, { type: 'delay', topic: `no days ${RUN}`, cause: 'Dependency' });
    check('tickets · a delay without days is refused', r.status === 422, `got ${r.status}`);
    r = await post(viewer, { type: 'delay', topic: `bad cause ${RUN}`, delay_days: 2, cause: `Not a cause ${RUN}` });
    check("tickets · a delay must use one of the project's causes", r.status === 422, `got ${r.status}`);
    r = await post(viewer, { type: 'defect', topic: `no severity ${RUN}`, phase: 'Staging test' });
    check('tickets · a defect without a severity is refused', r.status === 422, `got ${r.status}`);
    r = await post(viewer, { type: 'defect', topic: `bad run ${RUN}`, severity: 'High', phase: 'Staging test', child_req_id: 'abc' });
    check('tickets · CHILD_REQ_ID must be a number', r.status === 422, `got ${r.status}`);
    r = await post(viewer, { type: 'bug', topic: `bad type ${RUN}` });
    check('tickets · an unknown type is refused', r.status === 422, `got ${r.status}`);
    r = await post(viewer, { topic: `assign while raising ${RUN}`, assignee_id: people.dev.userId });
    check('tickets · assigning while raising needs ticket.manage', r.status === 403, `got ${r.status}`);

    const DEFECT = `E2E defect ${RUN}`;
    await viewer.ok('raise defect', '/api/v1/tickets', 'POST', {
      scope_type: 'sub_module', scope_id: smId, type: 'defect', topic: DEFECT, severity: 'high', phase: 'Staging test',
      ticket_key: 'CRAUT-1', child_req_id: '42',
    });
    const defect = await ticketNamed(DEFECT);
    check('tickets · a defect keeps its fields and links its key',
      defect?.severity === 'High' && defect?.ticket_key === 'CRAUT-1' && (defect?.ticket_url ?? '').endsWith('/CRAUT-1'),
      JSON.stringify(defect));

    const before = (await people.dev.session.snap()).notifications.filter((n) => n.kind === 'ticket').length;
    const DELAY = `E2E delay ${RUN}`;
    await viewer.ok('raise delay', '/api/v1/tickets', 'POST', {
      scope_type: 'sub_module', scope_id: smId, type: 'delay', topic: DELAY, delay_days: 3, cause: 'Dependency',
    });
    const devInbox = (await people.dev.session.snap()).notifications.filter((n) => n.kind === 'ticket');
    check("tickets · a delay tells the people on the sub-module", devInbox.length === before + 1 &&
      devInbox.some((n) => n.title.includes('Delay') && n.link.startsWith('/tickets?ticket=')), JSON.stringify(devInbox.slice(0, 2)));
    const viewerInbox = (await viewer.snap()).notifications.filter((n) => n.kind === 'ticket' && n.title.includes('Delay'));
    check('tickets · the person raising a delay is not told about it', viewerInbox.length === 0, JSON.stringify(viewerInbox));

    const delay = await ticketNamed(DELAY);
    const resolved = (await admin.snap()).config.ticket_stages.find((st) => st.label === 'Resolved');
    await admin.ok('assign delay', `/api/v1/tickets/${delay.id}`, 'PATCH', { assignee_id: people.qa.userId, due_date: '2026-01-01' });
    let seen = await ticketNamed(DELAY);
    check('tickets · a past due date reads as overdue while open',
      seen.due_date === '2026-01-01' && seen.stage_category !== 'closed', JSON.stringify(seen));
    const viewerMoves = (await viewer.snap()).notifications.length;
    await people.qa.session.ok('resolve delay', `/api/v1/tickets/${delay.id}`, 'PATCH', { stage_id: resolved.id });
    seen = await ticketNamed(DELAY);
    check('tickets · a closed stage stamps resolved', seen.stage_category === 'closed' && !!seen.resolved_at, JSON.stringify(seen));
    check('tickets · history records every change',
      seen.history.map((h) => h.kind).join(',') === 'created,edit,assign,stage', seen.history.map((h) => h.kind).join(','));
    check('tickets · a move tells whoever raised it', (await viewer.snap()).notifications.length > viewerMoves, 'no notification');
    const timing = (await admin.snap()).ticket_timing.find((t) => t.label === 'Open');
    check('tickets · time in stage is measured', timing && timing.measured > 0, JSON.stringify(timing));

    r = await people.qa.session.raw('/api/v1/tickets/settings', 'PATCH', { delay_causes: ['Weather'] });
    check('tickets · delay causes need project.config', r.status === 403, `got ${r.status}`);
    await admin.ok('delay causes', '/api/v1/tickets/settings', 'PATCH', { delay_causes: ['Dependency', 'Weather'] });
    r = await post(viewer, { type: 'delay', topic: `weather ${RUN}`, delay_days: 1, cause: 'Weather' });
    check('tickets · a new delay cause can be used', r.status === 200, `got ${r.status}`);

    const open = (await admin.snap()).config.ticket_stages.find((st) => st.label === 'Open');
    r = await admin.raw(`/api/v1/tickets/stages/${open.id}`, 'PATCH', { archived: true });
    check('tickets · the last open stage cannot be archived', r.status === 422, `got ${r.status}`);

    const OLD = `E2E old route ${RUN}`;
    await viewer.ok('old route', '/api/v1/discussions/threads', 'POST', { scope_type: 'sub_module', scope_id: smId, topic: OLD, body: 'hi' });
    const old = await ticketNamed(OLD);
    check('tickets · the old discussion route raises a numbered question',
      old?.type === 'question' && old.number > 0 && old.comments.length === 1, JSON.stringify(old));
    const onScreen = subModuleNamed(await admin.snap(), `SM-dev-${RUN}`).threads.some((t) => t.id === old.id);
    check('tickets · the sub-module lists its tickets', onScreen, 'not on the sub-module');
    await viewer.ok('archive own', `/api/v1/discussions/threads/${old.id}`, 'DELETE');
    check('tickets · an archived ticket leaves the board', !(await ticketNamed(OLD)), 'still there');
  }

  // --- Work settings: assignment.manage; hours become mandatory ---------------------------------
  {
    const settings = (await admin.snap()).work.settings;
    const body = { ...settings, hours_required: true };
    for (const [key, { session, permissions }] of Object.entries(people)) {
      await trial(session, key, 'change work log settings', permissions.includes('assignment.manage'),
        (p) => p.raw('/api/v1/work-settings', 'PATCH', body),
        async () => (await admin.snap()).work.settings.hours_required === true);
      if ((await admin.snap()).work.settings.hours_required) {
        await admin.ok('reset settings', '/api/v1/work-settings', 'PATCH', settings);
      }
    }
    await admin.ok('require hours', '/api/v1/work-settings', 'PATCH', body);
    const smId = subModuleNamed(await admin.snap(), `SM-dev-${RUN}`).id;
    const noHours = await people.dev.session.raw('/api/v1/work-logs', 'POST', { sub_module_id: smId, summary: 'no hours' });
    check('settings · hours required refuses an entry without hours', noHours.status === 422, `got ${noHours.status}`);
    await admin.ok('reset settings', '/api/v1/work-settings', 'PATCH', settings);
  }

  // --- Reminders: only when the API runs the job every few seconds (MTMS_E2E_REMINDERS=1) -------
  if (process.env.MTMS_E2E_REMINDERS === '1') {
    const tomorrow = new Date(Date.now() + 86_400_000).toISOString().slice(0, 10);
    const smId = subModuleNamed(await admin.snap(), `SM-qa-${RUN}`).id;
    const row = assignment(subModuleNamed(await admin.snap(), `SM-qa-${RUN}`), people.qa.roleId, people.qa.userId);
    await admin.ok('due tomorrow', `/api/v1/owners/${row.owner_id}`, 'PATCH', { due_date: tomorrow, status: 'active' });
    let got = null;
    for (let i = 0; i < 20 && !got; i++) {
      await new Promise((resolve) => setTimeout(resolve, 3000));
      got = (await people.qa.session.snap()).notifications.find((n) => n.kind === 'assignment.due' && n.link === `/sub-modules/${smId}`);
    }
    check('reminders · the daily job tells the assignee their work is due', !!got, 'no assignment.due notification arrived');
    await new Promise((resolve) => setTimeout(resolve, 7000));
    const count = (await people.qa.session.snap()).notifications.filter((n) => n.kind === 'assignment.due' && n.link === `/sub-modules/${smId}`).length;
    check('reminders · sent once, however often the job runs', count === 1, `got ${count}`);
  }

  // --- Cascade: a module assignment reaches sub-modules created afterwards ---------------------
  {
    const moduleId = (await admin.snap()).config.modules.find((m) => m.name === MODULE).id;
    await admin.ok('assign on module', '/api/v1/owners', 'POST', {
      scope_type: 'module', scope_id: moduleId, role_id: people.dev.roleId, user_id: people.dev.userId,
      due_date: '2027-04-30', cascade: true,
    });
    const LATE = `LATE-${RUN}`;
    await admin.ok('create sub-module', '/api/v1/sub-modules', 'POST', { module_name: MODULE, name: LATE });
    const copied = assignment(subModuleNamed(await admin.snap(), LATE), people.dev.roleId, people.dev.userId);
    check('cascade · a new sub-module gets the module assignment', copied && copied.due_date === '2027-04-30',
      JSON.stringify(copied));
    const earlier = assignment(subModuleNamed(await admin.snap(), `SM-dev-${RUN}`), people.dev.roleId, people.dev.userId);
    check('cascade · an existing sub-module keeps its own row', !!earlier, 'missing');
  }


  // --- Process stages: defined with project.config; planned with assignment.manage; marked by the
  // stage's team, or by people on the sub-module (or with deliverable.update) when it has none. ---
  {
    const stageOf = (sm, name) => sm?.process?.find((st) => st.name === name);
    for (const [key, { session, permissions }] of Object.entries(people)) {
      const NAME = `Stage ${key} ${RUN}`;
      await trial(session, key, 'add a process stage', permissions.includes('project.config'),
        (p) => p.raw('/api/v1/process/stages', 'POST', { name: NAME }),
        async () => (await admin.snap()).config.process_stages.some((st) => st.name === NAME));
      const made = (await admin.snap()).config.process_stages.find((st) => st.name === NAME);
      if (made) await admin.ok('archive stage', `/api/v1/process/stages/${made.id}`, 'PATCH', { archived: true });
    }
    const OPEN = `Development started ${RUN}`;
    const GATED = `Requirement done by QA ${RUN}`;
    await admin.ok('open stage', '/api/v1/process/stages', 'POST', { name: OPEN });
    await admin.ok('gated stage', '/api/v1/process/stages', 'POST', { name: GATED, role_id: people.qa.roleId });
    {
      const x = await admin.snap();
      const configured = x.config.process_stages.filter((st) => !st.archived);
      const sm = subModuleNamed(x, `SM-dev-${RUN}`);
      check('process · every sub-module carries the active stages, in order',
        JSON.stringify(sm.process.map((st) => st.name)) === JSON.stringify(configured.map((st) => st.name)),
        `${sm.process.map((st) => st.name)} vs ${configured.map((st) => st.name)}`);
      check('process · archived stages are not on sub-modules',
        !sm.process.some((st) => st.name.startsWith('Stage ')), 'an archived stage is showing');
      const dup = await admin.raw('/api/v1/process/stages', 'POST', { name: OPEN.toUpperCase() });
      check('process · stage names are unique', dup.status === 409, `got ${dup.status}`);
      const order = configured.map((st) => st.id).reverse();
      await admin.ok('reorder', '/api/v1/process/stages/order', 'POST', { stage_ids: order });
      const after = (await admin.snap()).config.process_stages.filter((st) => !st.archived).map((st) => st.id);
      check('process · stages reorder', JSON.stringify(after) === JSON.stringify(order), 'order did not stick');
      const partial = await admin.raw('/api/v1/process/stages/order', 'POST', { stage_ids: order.slice(1) });
      check('process · a partial reorder is refused', partial.status === 422, `got ${partial.status}`);
    }
    for (const [key, { session, permissions }] of Object.entries(people)) {
      const can = (p) => permissions.includes(p);
      const SM = `SM-${key}-${RUN}`;
      const OTHER_SM = `UNASSIGNED-${key}-${RUN}`;
      const read = async (name, stage) => stageOf(subModuleNamed(await admin.snap(), name), stage);
      const ids = async (name, stage) => {
        const x = await admin.snap();
        const sm = subModuleNamed(x, name);
        return { sm: sm.id, stage: stageOf(sm, stage).stage_id };
      };
      {
        const shown = stageOf(subModuleNamed(await session.snap(), SM), OPEN);
        check(`${key} · told they may mark an open stage on their own work`, shown?.can_mark === true, JSON.stringify(shown));
        const gated = stageOf(subModuleNamed(await session.snap(), SM), GATED);
        check(`${key} · told whether they may mark a team's stage`,
          gated?.can_mark === (key === 'qa' || can('assignment.manage')), JSON.stringify(gated));
      }
      let t = await ids(SM, OPEN);
      await trial(session, key, 'mark an open stage on their own sub-module', true,
        (p) => p.raw(`/api/v1/sub-modules/${t.sm}/process/${t.stage}`, 'PATCH', { status: 'in_progress' }),
        async () => (await read(SM, OPEN)).status === 'in_progress');
      t = await ids(SM, GATED);
      await trial(session, key, "mark a stage gated to QA", key === 'qa' || can('assignment.manage'),
        (p) => p.raw(`/api/v1/sub-modules/${t.sm}/process/${t.stage}`, 'PATCH', { status: 'done' }),
        async () => (await read(SM, GATED)).status === 'done');
      t = await ids(SM, OPEN);
      await trial(session, key, 'plan a stage date', can('assignment.manage'),
        (p) => p.raw(`/api/v1/sub-modules/${t.sm}/process/${t.stage}`, 'PATCH', { planned_date: '2027-06-01' }),
        async () => (await read(SM, OPEN)).planned_date === '2027-06-01');
      t = await ids(OTHER_SM, OPEN);
      await trial(session, key, 'mark a stage on a sub-module not theirs',
        can('deliverable.update') || can('assignment.manage'),
        (p) => p.raw(`/api/v1/sub-modules/${t.sm}/process/${t.stage}`, 'PATCH', { status: 'in_progress' }),
        async () => (await read(OTHER_SM, OPEN)).status === 'in_progress');
    }
    {
      const x = await admin.snap();
      const sm = subModuleNamed(x, `SM-dev-${RUN}`);
      const stage = stageOf(sm, OPEN).stage_id;
      const past = new Date(Date.now() - 5 * 86_400_000).toISOString().slice(0, 10);
      const future = new Date(Date.now() + 2 * 86_400_000).toISOString().slice(0, 10);
      await admin.ok('plan in the past', `/api/v1/sub-modules/${sm.id}/process/${stage}`, 'PATCH', { planned_date: past });
      const late = stageOf(subModuleNamed(await admin.snap(), `SM-dev-${RUN}`), OPEN);
      check('process · an open stage past its plan is late', late.days_late === 5, JSON.stringify(late));
      const ahead = await admin.raw(`/api/v1/sub-modules/${sm.id}/process/${stage}`, 'PATCH', { status: 'done', done_date: future });
      check('process · a done date in the future is refused', ahead.status === 422, `got ${ahead.status}`);
      await admin.ok('done', `/api/v1/sub-modules/${sm.id}/process/${stage}`, 'PATCH', { status: 'done' });
      const finished = stageOf(subModuleNamed(await admin.snap(), `SM-dev-${RUN}`), OPEN);
      check('process · marking done stamps today and who',
        finished.done_date === new Date().toISOString().slice(0, 10) && !!finished.done_by && finished.days_late === 5,
        JSON.stringify(finished));
      const audited = (await admin.snap()).audit.some((a) => a.label === 'PROCESS' && a.sub_module_id === sm.id);
      check('process · changes reach the timeline', audited, 'no PROCESS audit entry');
      const bad = await admin.raw(`/api/v1/sub-modules/${sm.id}/process/${stage}`, 'PATCH', { status: 'finished' });
      check('process · an unknown status is refused', bad.status === 422, `got ${bad.status}`);
    }
  }

  // --- Tracked process stages: follow deliverable columns and move on their own ---------------
  {
    const TRACKED = `Tracked ${RUN}`;
    const SM = `TRK-${RUN}`;
    await admin.ok('tracked stage', '/api/v1/process/stages', 'POST', { name: TRACKED, column_keys: [COL] });
    await admin.ok('create sub-module', '/api/v1/sub-modules', 'POST', { module_name: MODULE, name: SM });
    const smId = subModuleNamed(await admin.snap(), SM).id;
    const stepOn = async () => subModuleNamed(await admin.snap(), SM).process.find((st) => st.name === TRACKED);
    const configured = (await admin.snap()).config.process_stages.find((st) => st.name === TRACKED);
    check('tracked · the stage stores the columns it follows',
      JSON.stringify(configured.column_keys) === JSON.stringify([COL]), JSON.stringify(configured));
    let step = await stepOn();
    check('tracked · starts not started, and says it is tracked',
      step.tracked === true && step.status === 'not_started', JSON.stringify(step));
    const marked = await admin.raw(`/api/v1/sub-modules/${smId}/process/${step.stage_id}`, 'PATCH', { status: 'done' });
    check('tracked · marking it by hand is refused', marked.status === 409, `got ${marked.status}`);
    await admin.ok('tick', '/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: COL, status: 'created' });
    step = await stepOn();
    check('tracked · done once its cell is done, dated today, by whoever ticked it',
      step.status === 'done' && step.done_date === new Date().toISOString().slice(0, 10) && !!step.done_by,
      JSON.stringify(step));
    await admin.ok('untick', '/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: COL, status: 'notcreated' });
    check('tracked · goes back when the cell goes back', (await stepOn()).status === 'not_started', JSON.stringify(await stepOn()));
    const na = await admin.raw('/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: COL, status: 'notrequired' });
    check('not required · any column takes it, even one whose list lacks it', na.status === 200, `got ${na.status}`);
    let row = subModuleNamed(await admin.snap(), SM);
    check('not required · a not-required cell settles the stage', (await stepOn()).status === 'done', JSON.stringify(await stepOn()));
    check('not required · it is not listed as missing', !row.missing.some((m) => m.startsWith(`CIQ${RUN.slice(-3)}`)), JSON.stringify(row.missing));
    await admin.ok('optional column', `/api/v1/process/stages/${configured.id}`, 'PATCH', { column_keys: [COL, FNI], optional_column_keys: [FNI] });
    const linked = (await admin.snap()).config.process_stages.find((st) => st.id === configured.id);
    check('not required · a stage stores which followed columns it can do without',
      JSON.stringify(linked.optional_column_keys) === JSON.stringify([FNI]), JSON.stringify(linked));
    await admin.ok('reset', '/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: COL, status: 'notcreated' });
    await admin.ok('fni pending', '/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: FNI, status: 'pending' });
    check('not required · an optional column moves the stage', (await stepOn()).status === 'in_progress', JSON.stringify(await stepOn()));
    await admin.ok('tick', '/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: COL, status: 'created' });
    check('not required · but the stage is done without it', (await stepOn()).status === 'done', JSON.stringify(await stepOn()));
    const stray = await admin.raw(`/api/v1/process/stages/${configured.id}`, 'PATCH', { optional_column_keys: ['oh_no'] });
    check('not required · only a followed column can be not required', stray.status === 422, `got ${stray.status}`);
    await admin.ok('back to one column', `/api/v1/process/stages/${configured.id}`, 'PATCH', { column_keys: [COL], optional_column_keys: [] });
    await admin.ok('untick', '/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: COL, status: 'notcreated' });
    await admin.ok('skip', `/api/v1/sub-modules/${smId}/process/${step.stage_id}`, 'PATCH', { status: 'skipped' });
    check('tracked · can still be skipped', (await stepOn()).status === 'skipped', JSON.stringify(await stepOn()));
    const unknown = await admin.raw(`/api/v1/process/stages/${configured.id}`, 'PATCH', { column_keys: ['no_such_column'] });
    check('tracked · an unknown column is refused', unknown.status === 422, `got ${unknown.status}`);
    const asDev = await people.dev.session.raw(`/api/v1/process/stages/${configured.id}`, 'PATCH', { column_keys: [] });
    check('tracked · only project.config links columns', asDev.status === 403, `got ${asDev.status}`);
    await admin.ok('unlink', `/api/v1/process/stages/${configured.id}`, 'PATCH', { column_keys: [] });
    check('tracked · unlinked, it is marked by hand again', (await stepOn()).tracked === false, JSON.stringify(await stepOn()));
    await admin.ok('archive tracked stage', `/api/v1/process/stages/${configured.id}`, 'PATCH', { archived: true });
  }

  // --- Renaming a sub-module: module.edit; names stay unique on a module -----------------------
  for (const [key, { session, permissions }] of Object.entries(people)) {
    const FROM = `RN-${key}-${RUN}`;
    const TO = `RENAMED-${key}-${RUN}`;
    await admin.ok('create sub-module', '/api/v1/sub-modules', 'POST', { module_name: MODULE, name: FROM });
    const id = subModuleNamed(await admin.snap(), FROM).id;
    await trial(session, key, 'rename a sub-module', permissions.includes('module.edit'),
      (p) => p.raw(`/api/v1/sub-modules/${id}`, 'PATCH', { name: TO }),
      async () => (await admin.snap()).sub_modules.find((m) => m.id === id).name === TO);
  }
  {
    const id = subModuleNamed(await admin.snap(), `RN-viewer-${RUN}`).id;
    const clash = await admin.raw(`/api/v1/sub-modules/${id}`, 'PATCH', { name: `SM-dev-${RUN}` });
    check('rename · a name already on the module is refused', clash.status === 409, `got ${clash.status}`);
    const blank = await admin.raw(`/api/v1/sub-modules/${id}`, 'PATCH', { name: '   ' });
    check('rename · a blank name is refused', blank.status === 422, `got ${blank.status}`);
  }

  // --- Sub-activity deliverables and assignments, from the sub-module screen --------------------
  {
    const SM = `SM-dev-${RUN}`;
    const smId = subModuleNamed(await admin.snap(), SM).id;
    await admin.ok('add part', `/api/v1/sub-modules/${smId}/sub-activities`, 'POST', { name: 'Creation' });
    await admin.ok('add part', `/api/v1/sub-modules/${smId}/sub-activities`, 'POST', { name: 'Deletion' });
    const parts = subModuleNamed(await admin.snap(), SM).sub_activities;
    const deletion = parts.find((a) => a.name === 'Deletion');
    {
      const dev = people.dev.session;
      const day = new Date().toISOString().slice(0, 10);
      const bare = await dev.raw('/api/v1/work-logs', 'POST', { sub_module_id: smId, work_date: day, summary: `whole ${RUN}` });
      check('work log · a sub-module with sub-activities needs one chosen', bare.status === 422, `got ${bare.status}`);
      const named = await dev.raw('/api/v1/work-logs', 'POST', {
        sub_module_id: smId, sub_activity_id: deletion.id, work_date: day, summary: `on deletion ${RUN}`,
      });
      check('work log · logged on the chosen sub-activity', named.status === 200, `got ${named.status}`);
      const entry = (await dev.snap()).work.logs.find((l) => l.summary === `on deletion ${RUN}`);
      check('work log · the entry records the sub-activity', entry?.sub_activity_id === deletion.id, JSON.stringify(entry));
      // dev is assigned on the whole of MODULE by now, so somewhere they may not log is on another module.
      const OTHER_MODULE = `${MODULE}X`;
      await admin.ok('add module', '/api/v1/config/lists', 'POST', { list: 'modules', action: 'add', value: OTHER_MODULE });
      await admin.ok('create sub-module', '/api/v1/sub-modules', 'POST', { module_name: OTHER_MODULE, name: `FAR-${RUN}` });
      const elsewhere = subModuleNamed(await admin.snap(), `FAR-${RUN}`);
      const moved = await dev.raw(`/api/v1/work-logs/${entry.id}`, 'PATCH', {
        sub_module_id: elsewhere.id, work_date: day, summary: entry.summary,
      });
      check('work log · cannot be moved to a sub-module they may not log on', moved.status === 403, `got ${moved.status}`);
    }
    for (const [key, { session, permissions }] of Object.entries(people)) {
      const status = key.length % 2 ? 'created' : 'notcreated';
      await admin.ok('reset', '/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: deletion.id, column_key: COL, status: status === 'created' ? 'notcreated' : 'created' });
      await trial(session, key, 'set a sub-activity deliverable to a chosen status', permissions.includes('deliverable.update'),
        (p) => p.raw('/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: deletion.id, column_key: COL, status }),
        async () => cell(subModuleNamed(await admin.snap(), SM).sub_activities.find((a) => a.id === deletion.id), COL) === status);
    }
    const off = await admin.raw('/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: deletion.id, column_key: COL, status: 'prod' });
    check('deliverables · a status the column does not allow is refused', off.status === 422 || off.status === 400, `got ${off.status}`);
    const rolled = subModuleNamed(await admin.snap(), SM).cells.find((c) => c.column_key === COL);
    check('deliverables · the sub-module row is a roll-up of its parts', rolled.rolled_up && rolled.sub_activity_count === 2, JSON.stringify(rolled));
    await admin.ok('assign on part', '/api/v1/owners', 'POST', {
      scope_type: 'sub_activity', scope_id: deletion.id, role_id: people.dev.roleId, user_id: people.dev.userId,
      planned_start: '2027-05-01', due_date: '2027-05-20',
    });
    const row = assignment(subModuleNamed(await admin.snap(), SM).sub_activities.find((a) => a.id === deletion.id), people.dev.roleId, people.dev.userId);
    check('deliverables · a sub-activity carries its own dates', row?.due_date === '2027-05-20' && row?.planned_start === '2027-05-01', JSON.stringify(row));
  }

  // --- The Org admin: set once, works in every project, runs its people ------------------------
  {
    const roles = (await admin.snap()).roles;
    const orgadminRole = roles.find((r) => r.key === 'orgadmin');
    check('orgadmin · the seeded Org admin role exists', Boolean(orgadminRole), roles.map((r) => r.key).join(', '));
    if (orgadminRole) {
      const email = `e2e-owner-${RUN}@example.test`;
      const invited = await admin.ok('invite Org admin', '/api/v1/invitations', 'POST', {
        email, display_name: `E2E owner ${RUN}`, role_id: orgadminRole.id, org_wide: true,
      });
      const owner = new Session('orgadmin');
      const ownerToken = new URL(invited.meta.accept_url).searchParams.get('token');
      const preview = await owner.raw('/api/v1/auth/invitation', 'POST', { token: ownerToken });
      check('invitation · the link says it is a new account, under the invited name', preview.json?.data?.kind === 'new' && preview.json?.data?.display_name === `E2E owner ${RUN}`, JSON.stringify(preview.json));
      await owner.ok('accept', '/api/v1/auth/accept-invite', 'POST', {
        token: ownerToken, password: MEMBER_PASSWORD, display_name: `E2E Owner ${RUN} Named`,
      });
      check('invitation · the name given on acceptance is kept', (await owner.snap()).me.display_name === `E2E Owner ${RUN} Named`, '');
      await owner.ok('open project', '/api/v1/projects/select', 'POST', { project_id: projectId });
      const mine = await owner.snap();
      check('orgadmin · sees the project', mine.project.id === projectId, mine.project.id);
      check('orgadmin · holds oversight', mine.me.permissions.includes('org.monitor') && mine.me.permissions.includes('org.request'), mine.me.permissions.join(', '));
      check('orgadmin · holds every permission except editing roles', mine.me.permissions.length === ALL.length - 1 && !mine.me.permissions.includes('admin.roles.manage'), mine.me.permissions.join(', '));

      const SM = `SM-owner-${RUN}`;
      await admin.ok('create sub-module', '/api/v1/sub-modules', 'POST', { module_name: MODULE, name: SM });
      const smId = subModuleNamed(await admin.snap(), SM).id;
      await trial(owner, 'orgadmin', 'tick a deliverable', true,
        (p) => p.raw('/api/v1/cells', 'PATCH', { sub_module_id: smId, sub_activity_id: null, column_key: COL }),
        async () => cell(subModuleNamed(await admin.snap(), SM), COL) !== '');

      const newcomer = `e2e-staffed-${RUN}@example.test`;
      const staffed = await owner.raw('/api/v1/invitations', 'POST', {
        email: newcomer, display_name: `E2E staffed ${RUN}`, role_id: people.release.roleId, org_wide: false, project_id: projectId,
      });
      check('orgadmin · invites somebody onto the project with a role', staffed.status === 200, `${staffed.status}: ${staffed.json?.error?.message}`);

      const devMembership = (await admin.snap()).members.find((m) => m.user_id === people.dev.userId);
      const moved = await owner.raw(`/api/v1/projects/members/${devMembership.membership_id}`, 'PATCH', { role_id: people.qa.roleId });
      check('orgadmin · changes a person\u2019s project role', moved.status === 200, `${moved.status}: ${moved.json?.error?.message}`);
      const back = await admin.raw(`/api/v1/projects/members/${devMembership.membership_id}`, 'PATCH', { role_id: people.dev.roleId });
      check('orgadmin · (admin puts the role back)', back.status === 200, `${back.status}: ${back.json?.error?.message}`);

      const appoint = await owner.raw('/api/v1/organisation/members', 'POST', { user_id: people.viewer.userId, role_id: orgadminRole.id });
      check('orgadmin · cannot make another Org admin', appoint.status === 403, `got ${appoint.status}`);

      // The Organisation screens: the same figures as the project's own screens.
      const seen = await owner.raw('/api/v1/organisation/oversight');
      check('organisation · the Org admin reads it', seen.status === 200, `got ${seen.status}`);
      const row = seen.json?.data?.projects?.find((p) => p.id === projectId);
      const theirs = await admin.snap();
      check('organisation · sub-module count matches the project', row?.sub_modules === theirs.sub_modules.length, `${row?.sub_modules} vs ${theirs.sub_modules.length}`);
      const devRow = seen.json?.data?.people?.find((p) => p.user_id === people.dev.userId);
      check('organisation · a person lists their project and role', devRow?.projects?.some((p) => p.project_id === projectId), JSON.stringify(devRow?.projects));
      const refused = await people.dev.session.raw('/api/v1/organisation/oversight');
      check('organisation · refused to a developer', refused.status === 403, `got ${refused.status}`);

      // Requests: the Org admin asks, the project's admin answers. Nothing changes by itself.
      const manager = people.subadmin.session;
      const badgeBefore = (await manager.snap()).me.open_requests ?? 0;
      const raised = await owner.raw('/api/v1/requests', 'POST', {
        project_id: projectId, kind: 'release', subject_user_id: people.dev.userId,
        note: `Release dev ${RUN}`, due_date: '2027-01-15',
      });
      check('requests · the Org admin sends one', raised.status === 200, `${raised.status}: ${raised.json?.error?.message}`);
      const requestId = raised.json?.data?.id;
      const noPerson = await owner.raw('/api/v1/requests', 'POST', { project_id: projectId, kind: 'assign', note: 'x' });
      check('requests · release and assign need a person', noPerson.status === 422, `got ${noPerson.status}`);
      const byDev = await people.dev.session.raw('/api/v1/requests', 'POST', { project_id: projectId, kind: 'note', note: 'x' });
      check('requests · a developer cannot send one', byDev.status === 403, `got ${byDev.status}`);
      const bySub = await manager.raw('/api/v1/requests', 'POST', { project_id: projectId, kind: 'note', note: 'x' });
      check('requests · a project admin cannot send one', bySub.status === 403, `got ${bySub.status}`);
      const devList = await people.dev.session.raw('/api/v1/requests');
      check('requests · a developer cannot read the project\u2019s', devList.status === 403, `got ${devList.status}`);

      const managerSnap = await manager.snap();
      check('requests · the project admin is notified', managerSnap.notifications.some((n) => n.kind === 'request' && n.body.includes(`Release dev ${RUN}`)), JSON.stringify(managerSnap.notifications.slice(0, 2)));
      check('requests · the Admin menu counts it', (managerSnap.me.open_requests ?? 0) === badgeBefore + 1, `${badgeBefore} → ${managerSnap.me.open_requests}`);
      const listed = (await manager.ok('project requests', '/api/v1/requests')).data.find((r) => r.id === requestId);
      check('requests · on the project\u2019s Requests page, with its moves', listed?.status === 'open' && JSON.stringify(listed?.next) === '["accepted","declined"]' && listed?.subject_email?.startsWith('e2e-dev-'), JSON.stringify(listed));
      check('requests · the developer is not notified', !(await people.dev.session.snap()).notifications.some((n) => n.kind === 'request' && n.body.includes(`Release dev ${RUN}`)), '');

      const skip = await manager.raw(`/api/v1/requests/${requestId}/status`, 'PATCH', { status: 'done' });
      check('requests · cannot skip accepting', skip.status === 422, `got ${skip.status}`);
      await manager.ok('accept', `/api/v1/requests/${requestId}/status`, 'PATCH', { status: 'accepted' });
      check('requests · the Org admin is told it was accepted', (await owner.snap()).notifications.some((n) => n.kind === 'request' && n.title.includes('accepted')), '');
      await manager.ok('reply', `/api/v1/requests/${requestId}/comments`, 'POST', { body: 'On it.' });
      const fromOrg = (await owner.ok('organisation requests', '/api/v1/requests?scope=organisation')).data.find((r) => r.id === requestId);
      check('requests · the Org admin sees it accepted, stamped, with the reply', fromOrg?.status === 'accepted' && Boolean(fromOrg?.status_by) && fromOrg?.comments?.[0]?.body === 'On it.', JSON.stringify(fromOrg));
      check('requests · the Org admin is told of the reply', (await owner.snap()).notifications.some((n) => n.kind === 'request' && n.title.includes('replied')), '');
      await manager.ok('done', `/api/v1/requests/${requestId}/status`, 'PATCH', { status: 'done' });
      check('requests · done leaves the count', ((await manager.snap()).me.open_requests ?? 0) === badgeBefore, '');
      const stillDev = (await admin.snap()).members.find((m) => m.user_id === people.dev.userId);
      check('requests · nothing changed by itself: the developer is still on the project', Boolean(stillDev), '');
      const devOrgList = await people.dev.session.raw('/api/v1/requests?scope=organisation');
      check('requests · the organisation\u2019s list is refused to a developer', devOrgList.status === 403, `got ${devOrgList.status}`);

      // Allocation: admins only; a project admin takes free time, and asks for the rest.
      const today = new Date().toISOString().slice(0, 10);
      const otherKey = `AL${RUN.slice(-5).toUpperCase()}`;
      await admin.ok('create second project', '/api/v1/projects', 'POST', { key: otherKey, name: 'Allocation', description: '' });
      const otherId = (await admin.snap()).projects.find((p) => p.key === otherKey)?.id;
      check('allocation · a second project to share with', Boolean(otherId), otherKey);
      const devView = await people.dev.session.raw(`/api/v1/allocations?today=${today}`);
      check('allocation · refused to a developer', devView.status === 403, `got ${devView.status}`);
      const qaView = await people.qa.session.raw(`/api/v1/allocations?today=${today}`);
      check('allocation · refused to QA', qaView.status === 403, `got ${qaView.status}`);
      const devSet = await people.dev.session.raw('/api/v1/allocations', 'POST', { user_id: people.dev.userId, project_id: projectId, percent: 50, from_date: today, today });
      check('allocation · a developer cannot set one', devSet.status === 403, `got ${devSet.status}`);
      const subView = await manager.raw(`/api/v1/allocations?today=${today}`);
      check('allocation · the project admin sees it, and may set only their project', subView.status === 200 && subView.json.data.manageable.length === 1 && subView.json.data.manageable[0] === projectId, JSON.stringify(subView.json?.data?.manageable));
      await admin.ok('allocate elsewhere', '/api/v1/allocations', 'POST', { user_id: people.dev.userId, project_id: otherId, percent: 60, from_date: today, note: 'other work', today });
      const take = await manager.raw('/api/v1/allocations', 'POST', { user_id: people.dev.userId, project_id: projectId, percent: 40, from_date: today, today });
      check('allocation · the project admin takes the free 40%', take.status === 200, `${take.status}: ${take.json?.error?.message}`);
      const tooMuch = await manager.raw('/api/v1/allocations', 'POST', { user_id: people.dev.userId, project_id: projectId, percent: 50, from_date: today, today });
      check('allocation · past 100% is refused, and says who to ask', (tooMuch.status === 422 || tooMuch.status === 400) && tooMuch.json?.error?.message?.includes(otherKey), `${tooMuch.status}: ${tooMuch.json?.error?.message}`);
      const notTheirs = await manager.raw('/api/v1/allocations', 'POST', { user_id: people.dev.userId, project_id: otherId, percent: 10, from_date: today, today });
      check('allocation · the project admin cannot set another project\u2019s', notTheirs.status === 403, `got ${notTheirs.status}`);
      const seenBySub = (await manager.ok('allocations', `/api/v1/allocations?today=${today}`)).data.people.find((p) => p.user_id === people.dev.userId);
      check('allocation · shows 100% held, nothing free', seenBySub?.allocated_today === 100 && seenBySub?.free_today === 0, JSON.stringify(seenBySub));
      check('allocation · another project\u2019s note is hidden from a project admin', seenBySub?.rows.find((r) => r.project_id === otherId)?.note == null, JSON.stringify(seenBySub?.rows));
      const ask = await manager.raw('/api/v1/requests', 'POST', {
        project_id: otherId, kind: 'share', subject_user_id: people.dev.userId, note: `Share ${RUN}`,
        share_project_id: projectId, share_percent: 20, share_from: today, today,
      });
      check('allocation · the project admin asks the other project for a share', ask.status === 200, `${ask.status}: ${ask.json?.error?.message}`);
      const shareId = ask.json?.data?.id;
      const selfAccept = await manager.raw(`/api/v1/requests/${shareId}/status`, 'PATCH', { status: 'accepted' });
      check('allocation · the asker cannot accept their own share request', selfAccept.status === 403, `got ${selfAccept.status}`);
      const sent = (await manager.ok('project requests', '/api/v1/requests')).data.find((r) => r.id === shareId);
      check('allocation · the share request is listed for the project that sent it', sent?.share_percent === 20 && sent?.share_project_id === projectId, JSON.stringify(sent));
      await admin.ok('accept share', `/api/v1/requests/${shareId}/status`, 'PATCH', { status: 'accepted' });
      const after = (await owner.ok('allocations', `/api/v1/allocations?today=${today}`)).data.people.find((p) => p.user_id === people.dev.userId);
      const heldBy = (id) => after?.rows.filter((r) => r.project_id === id && r.from_date <= today).reduce((sum, r) => sum + r.percent, 0);
      check('allocation · accepting moved 20% between the projects', heldBy(projectId) === 60 && heldBy(otherId) === 40, JSON.stringify(after?.rows));
      check('allocation · the Org admin sees every note', after?.rows.some((r) => (r.note ?? '').startsWith('Gave 20%')), JSON.stringify(after?.rows));
      const closed = (await admin.ok('organisation requests', '/api/v1/requests?scope=organisation')).data.find((r) => r.id === shareId);
      check('allocation · the share request is done once accepted', closed?.status === 'done', closed?.status);
    }
  }

  // --- The super admin opens another organisation: sees it, changes no work --------------------
  {
    const orgName = `E2E Visited ${RUN}`;
    const created = await admin.ok('create organisation', '/api/v1/platform/organisations', 'POST', {
      name: orgName, admin_email: `e2e-visited-admin-${RUN}@example.test`, admin_name: `E2E visited admin ${RUN}`,
    });
    const tenantId = created.meta.tenant_id;
    await admin.ok('create project', `/api/v1/platform/organisations/${tenantId}/projects`, 'POST', { key: `V${RUN.slice(-4).toUpperCase()}`, name: 'Visited' });
    const visitor = new Session('super');
    await visitor.ok('sign in', '/api/v1/auth/login', 'POST', { email: EMAIL, password: PASSWORD });
    const home = (await visitor.snap()).org.id;
    await visitor.ok('open organisation', `/api/v1/platform/organisations/${tenantId}/open`, 'POST');
    await visitor.ok('switch', '/api/v1/auth/switch-organisation', 'POST', { tenant_id: tenantId });
    const inside = await visitor.snap();
    check('super · inside the visited organisation', inside.org.id === tenantId, inside.org.name);
    check('super · sees with oversight, holds no work permission', inside.me.permissions.includes('org.monitor') && !inside.me.permissions.includes('module.create'), inside.me.permissions.join(', '));
    const make = await visitor.raw('/api/v1/sub-modules', 'POST', { module_name: 'X', name: `SM-visit-${RUN}` });
    check('super · cannot change the work there', make.status === 403 || make.status === 422, `got ${make.status}`);
    const overseen = await visitor.raw('/api/v1/organisation/oversight');
    check('super · reads the visited organisation at a glance', overseen.status === 200 && overseen.json?.data?.org_id === tenantId, `got ${overseen.status}`);
    const log = (await admin.ok('platform view', '/api/v1/platform/organisations')).data.audit;
    check('super · the visit is in the platform log', log.some((e) => e.action === 'organisation.opened' && e.tenant_id === tenantId), JSON.stringify(log.slice(0, 2)));
    const listed = (await admin.ok('platform view', '/api/v1/platform/organisations')).data.organisations.find((o) => o.id === tenantId);
    check('super · Org admins listed separately in the console', Array.isArray(listed?.org_admins), JSON.stringify(Object.keys(listed ?? {})));
    check('super · the console counts open requests', typeof listed?.open_requests === 'number', JSON.stringify(Object.keys(listed ?? {})));
    // Signing in lands where you were last, so go home: the next run starts there.
    await visitor.ok('switch back', '/api/v1/auth/switch-organisation', 'POST', { tenant_id: home });
  }

  const failed = results.filter((r) => !r.ok);
  for (const r of results) console.log(`${r.ok ? 'ok  ' : 'FAIL'} ${r.label}${r.ok ? '' : ` — ${r.detail}`}`);
  console.log(`\n${results.length - failed.length}/${results.length} passed`);
  process.exit(failed.length ? 1 : 0);
}

main().catch((error) => {
  console.error(error.message);
  process.exit(2);
});
