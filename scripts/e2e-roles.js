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
  'defect.create', 'defect.transition', 'defect.assign',
  'admin.users.manage', 'admin.roles.manage', 'admin.audit.view',
];
const ROLES = {
  subadmin: ALL.filter((k) => k !== 'project.create' && k !== 'admin.roles.manage'),
  release: [
    'project.view', 'module.create', 'module.edit', 'module.clone', 'deliverable.update',
    'assignment.manage', 'prod.confirm', 'fni.date', 'fni.signoff', 'defect.create', 'defect.transition',
    'defect.assign', 'admin.audit.view',
  ],
  devops: ['project.view', 'deliverable.update', 'prod.confirm', 'defect.create', 'defect.transition'],
  dev: ['project.view', 'deliverable.update', 'defect.create', 'defect.transition'],
  qa: ['project.view', 'deliverable.update', 'defect.create', 'defect.transition', 'defect.assign'],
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
      email, display_name: `E2E ${key}`, role_id: role.id, org_wide: false, project_id: projectId,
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

    // Defects: defect.create.
    const DESC = `E2E defect ${key} ${RUN}`;
    await trial(session, key, 'log a defect', can('defect.create'),
      (p) => p.raw('/api/v1/defects', 'POST', { sub_module_id: id, phase: 'Staging test', severity: 'Low', description: DESC }),
      async () => (await admin.snap()).defects.some((d) => d.description === DESC));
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

  const failed = results.filter((r) => !r.ok);
  for (const r of results) console.log(`${r.ok ? 'ok  ' : 'FAIL'} ${r.label}${r.ok ? '' : ` — ${r.detail}`}`);
  console.log(`\n${results.length - failed.length}/${results.length} passed`);
  process.exit(failed.length ? 1 : 0);
}

main().catch((error) => {
  console.error(error.message);
  process.exit(2);
});
