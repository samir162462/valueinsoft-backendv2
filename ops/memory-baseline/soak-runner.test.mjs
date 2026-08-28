import assert from "node:assert/strict";
import { createServer } from "node:http";
import { mkdtemp } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";

import { assertTargetSafety, percentile, renderTemplate, run, validateConfig } from "./soak-runner.mjs";

test("renderTemplate preserves numeric placeholder types and replaces embedded values", () => {
  const result = renderTemplate(
    { branchId: "{{branchId}}", path: "/company/{{companyId}}/{{today}}" },
    { branchId: 7, companyId: 9, today: "2026-08-18" }
  );
  assert.deepEqual(result, { branchId: 7, path: "/company/9/2026-08-18" });
});

test("percentile reports the nearest-rank observed value", () => {
  assert.equal(percentile([10, 20, 30, 40, 50], 0.95), 50);
  assert.equal(percentile([], 0.95), 0);
});

test("validateConfig enforces the five-shop Phase 0 model", () => {
  const config = {
    environment: "staging",
    durationMinutes: 360,
    virtualUsersPerShop: 10,
    thinkTime: { minMs: 1000, maxMs: 2000 },
    shops: Array.from({ length: 5 }, (_, index) => ({
      name: `shop-${index + 1}`, companyId: index + 1, branchId: index + 1, tokenEnv: `TOKEN_${index + 1}`
    })),
    scenarios: [{ name: "read", method: "GET", path: "/health", expectedStatus: [200], weight: 1 }]
  };
  assert.equal(validateConfig(config), config);
  assert.throws(() => validateConfig({ ...config, shops: config.shops.slice(0, 4) }), /exactly five shops/);
});

test("write scenarios require staging-only intent and exact host confirmation", () => {
  const config = {
    scenarios: [{ enabled: true, writesData: true }],
    scheduledScenarios: []
  };
  assert.throws(() => assertTargetSafety(config, "https://staging.example.com", {}), /ALLOW_WRITES/);
  assert.throws(
    () => assertTargetSafety(config, "https://staging.example.com", {
      VLS_SOAK_ALLOW_WRITES: "staging-only",
      VLS_SOAK_CONFIRMED_HOST: "production.example.com"
    }),
    /exactly equal/
  );
  assert.equal(
    assertTargetSafety(config, "https://staging.example.com", {
      VLS_SOAK_ALLOW_WRITES: "staging-only",
      VLS_SOAK_CONFIRMED_HOST: "staging.example.com"
    }).host,
    "staging.example.com"
  );
});

test("runner executes five shops, streams responses, and writes a summary", async () => {
  const server = createServer((request, response) => {
    response.writeHead(200, { "Content-Type": "application/json" });
    response.write('{"ok":');
    response.end("true}");
  });
  await new Promise(resolvePromise => server.listen(0, "127.0.0.1", resolvePromise));
  const address = server.address();
  const tokenNames = Array.from({ length: 5 }, (_, index) => `VLS_TEST_SOAK_TOKEN_${index + 1}`);
  for (const name of tokenNames) process.env[name] = "test-token";
  process.env.VLS_TEST_SOAK_URL = `http://127.0.0.1:${address.port}`;
  const outputDirectory = await mkdtemp(join(tmpdir(), "vls-soak-test-"));
  const config = {
    environment: "staging",
    baseUrlEnv: "VLS_TEST_SOAK_URL",
    durationMinutes: 1,
    intervalSeconds: 1,
    virtualUsersPerShop: 1,
    thinkTime: { minMs: 5, maxMs: 10 },
    shops: tokenNames.map((tokenEnv, index) => ({
      name: `shop-${index + 1}`, companyId: index + 1, branchId: index + 1, tokenEnv
    })),
    scenarios: [{
      name: "streamed-read", enabled: true, method: "GET", path: "/shop/{{branchId}}",
      weight: 1, expectedStatus: [200], writesData: false
    }],
    scheduledScenarios: []
  };

  try {
    const result = await run(config, { durationMinutes: 0.002, outputDirectory });
    assert.equal(result.summary.shops, 5);
    assert.equal(result.summary.virtualUsers, 5);
    assert.ok(result.summary.scenarios[0].requests >= 5);
    assert.ok(result.summary.scenarios[0].responseBytes > 0);
  } finally {
    await new Promise(resolvePromise => server.close(resolvePromise));
  }
});
