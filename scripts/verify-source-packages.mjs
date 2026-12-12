import assert from 'node:assert/strict';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, resolve, relative, sep } from 'node:path';
import { setTimeout } from 'node:timers/promises';
import { createStandaloneContext } from '@manga-happiness/source-runtime';
import { DistributionClient, InstalledSourceCatalog, SourcePackageStore } from '@manga-happiness/source-distribution';
import { createRunner } from '@manga-happiness/extractor-runner';

const [inventoryArgument, scenariosArgument] = process.argv.slice(2);

assert.ok(inventoryArgument && scenariosArgument, 'Pass package-inventory.json and controlled host scenarios JSON');
const inventoryPath = resolve(inventoryArgument);
const scenariosPath = resolve(scenariosArgument);
const inventory = JSON.parse(await readFile(inventoryPath, 'utf8'));
const scenarios = JSON.parse(await readFile(scenariosPath, 'utf8'));
const directory = await mkdtemp(resolve(tmpdir(), 'manga-package-host-'));
const server = createServer(async (request, response) => {
  try {
    const entry = inventory[Number(request.url?.slice(1))];

    assert.ok(entry);
    response.end(await readFile(resolve(dirname(inventoryPath), entry.path)));
  } catch {
    response.writeHead(404).end();
  }
});
let runner;
const packages = new SourcePackageStore(directory, new DistributionClient({ allowLocalHttp: true }));

try {
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;

  runner = await createRunner({
    runtimeDirectory: directory,
    catalog: new InstalledSourceCatalog(packages),
    async openContext(sourceId) {
      const scenario = scenarios.find((scenario) => scenario.sourceId === sourceId);

      assert.ok(scenario);
      let now = 0;
      const context = await createStandaloneContext({
        sourceId,
        clock: {
          now: () => now,
          async sleep(ms) {
            now += ms;
          },
        },
      });

      context.http = {
        async request(request) {
          const responseFile = scenario.responses[new URL(request.url).pathname];

          assert.ok(responseFile, 'Unexpected source request in controlled host scenario');

          return Response.json(JSON.parse(await readFile(resolve(dirname(scenariosPath), responseFile), 'utf8')));
        },
      };

      return context;
    },
  });
  assert.equal(runner.health().sources.length, 0);

  for (const [index, artifact] of inventory.entries()) {
    const scenario = scenarios.find((scenario) => scenario.sourceId === artifact.manifest.id);

    assert.ok(scenario);
    const archive = await new DistributionClient({ allowLocalHttp: true }).package(`${base}/${index}`, artifact.package.bytes);
    const prepared = await packages.prepareBytes(artifact, archive);

    await runner.activateSource(prepared, `host-${index}`, null);
    const operationId = `search-${index}`;

    await runner.submit({
      operationId,
      sourceId: artifact.manifest.id,
      sourceRevision: 'host-' + index,
      method: 'getSearchManga',
      wait: 'interactive',
      input: { page: 1, query: scenario.query },
    });
    const deadline = Date.now() + 10_000;

    while (runner.get(operationId).state === 'RUNNING' && Date.now() < deadline) {
      await setTimeout(10);
    }

    const operation = runner.get(operationId);

    assert.equal(operation.state, 'SUCCEEDED', JSON.stringify(operation.error));
    assert.equal(operation.result.items[0].id, scenario.expectedId);
    assert.equal(operation.result.items.length, scenario.expectedCount);
  }

  console.log(`Application host loaded and executed ${inventory.length} independently packaged source factories without rebuilding.`);
} finally {
  await runner?.close();
  server.closeAllConnections();
  await new Promise((resolve) => server.close(resolve));
  const owned = relative(resolve(tmpdir()), directory);

  assert.ok(owned.startsWith('manga-package-host-') && !owned.includes(sep));
  await rm(directory, { recursive: true, force: true });
}
