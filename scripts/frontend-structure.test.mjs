import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { ESLint } from 'eslint';
import { checkFrontendStructure, checkStaticDelivery, repository } from './frontend-structure.mjs';

// Synthetic fixtures are written to a disposable directory, never to the application sources.
async function fixture(files) {
  const directory = await mkdtemp(join(tmpdir(), 'frontend-structure-'));

  for (const [path, content] of Object.entries(files)) {
    await mkdir(dirname(join(directory, path)), { recursive: true });
    await writeFile(join(directory, path), content);
  }

  return directory;
}

async function digest(directory) {
  const hash = createHash('sha256');

  for (const entry of (await readdir(directory, { recursive: true, withFileTypes: true }))
    .filter((item) => item.isFile())
    .map((item) => join(item.parentPath, item.name))
    .sort()) {
    hash.update(entry).update(await readFile(entry));
  }

  return hash.digest('hex');
}

const component = (name, metadata, imports = "import { Component } from '@angular/core';") =>
  `${imports}\n@Component({ selector: 'app-${name}', ${metadata} })\nexport class Probe {}\n`;
const external = (name) => `templateUrl: './${name}.html', styleUrl: './${name}.scss'`;

async function check(files) {
  const directory = await fixture(files);

  try {
    const before = await digest(directory);
    const result = checkFrontendStructure(directory);

    assert.equal(await digest(directory), before, 'the structural check must not rewrite files');

    return result;
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
}

test('accepts aliased and namespace Component imports with an empty SCSS file', async () => {
  const result = await check({
    'probe/probe.ts': component('probe', external('probe'), "import { Component as NgComponent } from '@angular/core';").replace(
      '@Component',
      '@NgComponent',
    ),
    'probe/probe.html': '<p>{{ value }}</p>\n',
    'probe/probe.scss': '',
    'other/other.ts': component('other', external('other'), "import * as core from '@angular/core';").replace(
      '@Component',
      '@core.Component',
    ),
    'other/other.html': '',
    'other/other.scss': '',
    'model/model.ts': 'export class Component {}\n@Component() class NotAngular {}\n',
  });

  assert.deepEqual(result, { components: 2, problems: [] });
});

test('rejects inline resources, aliased inline templates and encapsulation overrides', async () => {
  const { problems } = await check({
    'probe/probe.ts': component(
      'probe',
      "template: '<p>x</p>', styles: 'p {}', encapsulation: 2",
      "import { Component as Ng } from '@angular/core';",
    ).replace('@Component', '@Ng'),
    'probe/probe.html': '',
    'probe/probe.scss': '',
  });

  for (const expected of [
    /probe\/probe\.ts:2 Probe: inline template is forbidden/,
    /inline styles are forbidden/,
    /keep the default emulated view encapsulation/,
    /templateUrl must be the string '\.\/probe\.html'/,
  ]) {
    assert.ok(
      problems.some((problem) => expected.test(problem)),
      `${expected}\n${problems.join('\n')}`,
    );
  }
});

test('rejects missing, misplaced or shared resources and multiple components per folder', async () => {
  const { problems } = await check({
    'flat-probe.ts': component('flat', external('flat-probe')),
    'flat-probe.html': '',
    'flat-probe.scss': '',
    'missing/missing.ts': component('missing', external('missing')),
    'missing/missing.html': '',
    'moved/moved.ts': component('moved', "templateUrl: '../shared/moved.html', styleUrls: ['./moved.scss']"),
    'moved/moved.html': '',
    'moved/moved.scss': '.x { ::ng-deep p { color: red; } }',
    'pair/pair.ts': component('pair', external('pair')) + component('second', external('pair')),
    'pair/pair.html': '',
    'pair/pair.scss': '',
  });

  for (const expected of [
    /flat-probe\.ts:2 Probe: component file must be flat-probe\/flat-probe\.ts/,
    /missing\.ts:2 Probe: missing required file .*missing\/missing\.scss/,
    /moved\.ts:2 Probe: templateUrl '\.\.\/shared\/moved\.html' must reference '\.\/moved\.html'/,
    /moved\.ts:2 Probe: use a single styleUrl/,
    /moved\.ts:2 Probe: styleUrl must be the string '\.\/moved\.scss'/,
    /moved\/moved\.scss must not use ::ng-deep/,
    /pair: one component per folder is allowed/,
  ]) {
    assert.ok(
      problems.some((problem) => expected.test(problem)),
      `${expected}\n${problems.join('\n')}`,
    );
  }
});

test('accepts standalone Lucide icons, local loading templates and typographic characters', async () => {
  const { problems } = await check({
    'valid.html': `
      <p-button [loading]="pending()">
        <ng-template #loadingicon><svg lucideLoaderCircle></svg></ng-template>
      </p-button>
      <svg lucideArrowLeft></svg><span>· — …</span>
    `,
    'i18n/pt-br.json': '{"label": "· — …"}',
  });

  assert.deepEqual(problems, []);
});

test('reports manual SVGs, glyphs and loading buttons without their own Lucide icon', async () => {
  const { problems } = await check({
    'icons.html': [
      '<svg class="lucideArrowLeft"><path /></svg>',
      '<span>↗</span>',
      '<p-button [loading]="count > 0" />',
      '<p-button loading><ng-template #loadingicon><svg /></ng-template></p-button>',
      '<p-button><ng-template #loadingicon><svg lucideLoaderCircle /></ng-template></p-button>',
    ].join('\n'),
    'i18n/en-us.json': '{\n  "label": "Open \\u2192"\n}',
  });

  assert.equal(problems.length, 6);
  assert.ok(problems.some((problem) => /icons\.html:1 <svg>/.test(problem)));
  assert.ok(problems.some((problem) => /icons\.html:2 .*↗/.test(problem)));
  assert.ok(problems.some((problem) => /icons\.html:3 .*#loadingicon/.test(problem)));
  assert.ok(problems.some((problem) => /icons\.html:4 .*#loadingicon/.test(problem)));
  assert.ok(problems.some((problem) => /icons\.html:4 <svg>/.test(problem)));
  assert.ok(problems.some((problem) => /en-us\.json:2 .*→/.test(problem)));
});

test('rejects absolute API literals in the application and an index without one root base', async () => {
  const { problems } = await check({
    'index.html': '<!doctype html><html><head><base href="/exemplo/" /></head></html>\n',
    'app/client.ts': "const a = 'api/ok';\nconst b = '/api/downloads';\nconst c = `/api/x/${a}`;\nexport { a, b, c };\n",
    'app/client.test.ts': "export const fixture = '/api/downloads';\n",
    'app/view/view.html': '<a href="/api/reading/v1/docs">docs</a>\n<a href="api/ok">ok</a>\n',
    'other/outside.ts': "export const outside = '/api/elsewhere';\n",
  });

  assert.deepEqual(
    problems.map((problem) => problem.replace(/^.*?(app\/|frontend\/src\/index)/, '$1')),
    [
      "app/client.ts:2 address the server relative to <base href> ('api/...'), never '/api/...'",
      "app/client.ts:3 address the server relative to <base href> ('api/...'), never '/api/...'",
      "app/view/view.html:1 address the server relative to <base href> ('api/...'), never '/api/...'",
      'frontend/src/index.html: keep exactly one <base href="/"> (the server rewrites it to the prefix)',
    ],
  );

  const accepted = await check({ 'index.html': '<head><base href="/" /></head>\n', 'app/client.ts': "export const a = 'api/ok';\n" });

  assert.deepEqual(accepted.problems, []);
});

test('the delivered frontend satisfies the structural check', () => {
  const { components, problems } = checkFrontendStructure();

  assert.deepEqual(problems, []);
  assert.ok(components > 0);
});

test('the production cache contract requires hashing and reserves the root and media outputs', async () => {
  const directory = resolve(repository, 'frontend');
  const workspace = JSON.parse(await readFile(join(directory, 'angular.json'), 'utf8'));
  const build = workspace.projects.management.architect.build;
  const production = build.configurations.production;

  assert.deepEqual(checkStaticDelivery(workspace, directory), []);

  for (const hashing of [undefined, 'none', 'bundles', 'media']) {
    production.outputHashing = hashing;
    assert.match(checkStaticDelivery(workspace, directory).join('\n'), /outputHashing/);
  }

  production.outputHashing = 'all';

  for (const output of ['', '/', '.', 'media', '/media/nested/', 'other/../media']) {
    build.options.assets = [{ input: 'src', glob: '*.js', output }];
    assert.match(checkStaticDelivery(workspace, directory).join('\n'), /reserved output/);
  }

  production.assets = ['src/index.html'];
  assert.match(checkStaticDelivery(workspace, directory).join('\n'), /reserved output/);
});

test('the production build never inlines critical CSS, whose inline loader the content security policy blocks', async () => {
  const directory = resolve(repository, 'frontend');
  const workspace = JSON.parse(await readFile(join(directory, 'angular.json'), 'utf8'));
  const build = workspace.projects.management.architect.build;
  const production = build.configurations.production;

  assert.deepEqual(checkStaticDelivery(workspace, directory), []);

  for (const optimization of [
    undefined,
    true,
    {},
    { scripts: true },
    { styles: true },
    { styles: {} },
    { styles: { minify: true } },
    { styles: { inlineCritical: true } },
  ]) {
    production.optimization = optimization;
    assert.match(checkStaticDelivery(workspace, directory).join('\n'), /inlineCritical/, JSON.stringify(optimization));
  }

  for (const optimization of [false, { styles: false }, { styles: { inlineCritical: false } }]) {
    production.optimization = optimization;
    assert.deepEqual(checkStaticDelivery(workspace, directory), [], JSON.stringify(optimization));
  }

  // Without a production value, the build options decide.
  delete production.optimization;
  build.options.optimization = { styles: { inlineCritical: false } };
  assert.deepEqual(checkStaticDelivery(workspace, directory), []);
});

test('ESLint rejects inline component resources and untranslated external templates', async () => {
  const eslint = new ESLint({ cwd: repository });
  const lint = async (path, text) =>
    (await eslint.lintText(text, { filePath: resolve(repository, path) }))[0].messages.map((message) => message.ruleId);
  // angular-eslint matches the decorator name; aliased imports are covered by the AST check above.
  const inline = await lint(
    'frontend/src/app/probe/probe.ts',
    "import { Component } from '@angular/core';\n@Component({ selector: 'app-probe', template: '<p></p>', styles: '' })\nexport class Probe {}\n",
  );

  assert.ok(inline.includes('@angular-eslint/component-max-inline-declarations'), String(inline));
  const template = await lint('frontend/src/app/probe/probe.html', '<p>Hard coded</p>\n<img src="cover.png" />\n');

  assert.ok(template.includes('localization/translated-text'), String(template));
  assert.ok(template.includes('@angular-eslint/template/alt-text'), String(template));
});
