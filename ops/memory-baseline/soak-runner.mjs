import { appendFile, mkdir, readFile, writeFile } from "node:fs/promises";
import { randomUUID } from "node:crypto";
import { basename, dirname, resolve } from "node:path";
import { pathToFileURL } from "node:url";

const DEFAULT_TIMEOUT_MS = 30_000;

export function renderTemplate(value, context) {
  if (Array.isArray(value)) {
    return value.map(item => renderTemplate(item, context));
  }
  if (value && typeof value === "object") {
    return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, renderTemplate(item, context)]));
  }
  if (typeof value !== "string") {
    return value;
  }
  const exact = value.match(/^\{\{([a-zA-Z0-9_]+)}}$/);
  if (exact) {
    return context[exact[1]] ?? value;
  }
  return value.replace(/\{\{([a-zA-Z0-9_]+)}}/g, (_, key) => String(context[key] ?? `{{${key}}}`));
}

export function percentile(values, quantile) {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((left, right) => left - right);
  const index = Math.max(0, Math.ceil(quantile * sorted.length) - 1);
  return sorted[index];
}

export function validateConfig(config) {
  const errors = [];
  if (config.environment !== "staging") errors.push("environment must be 'staging'");
  if (!Number.isFinite(config.durationMinutes) || config.durationMinutes <= 0) errors.push("durationMinutes must be positive");
  if (!Number.isInteger(config.virtualUsersPerShop) || config.virtualUsersPerShop <= 0) {
    errors.push("virtualUsersPerShop must be a positive integer");
  }
  if (!config.thinkTime || !Number.isFinite(config.thinkTime.minMs) || !Number.isFinite(config.thinkTime.maxMs)
      || config.thinkTime.minMs < 0 || config.thinkTime.maxMs < config.thinkTime.minMs) {
    errors.push("thinkTime must contain valid minMs/maxMs values");
  }
  if (!Array.isArray(config.shops) || config.shops.length !== 5) errors.push("exactly five shops are required");
  for (const [index, shop] of (config.shops ?? []).entries()) {
    for (const key of ["name", "companyId", "branchId", "tokenEnv"]) {
      if (shop[key] === undefined || shop[key] === "") errors.push(`shops[${index}].${key} is required`);
    }
  }
  if (!Array.isArray(config.scenarios) || config.scenarios.filter(item => item.enabled !== false).length === 0) {
    errors.push("at least one enabled background scenario is required");
  }
  for (const [index, scenario] of [...(config.scenarios ?? []), ...(config.scheduledScenarios ?? [])].entries()) {
    if (!scenario.name) errors.push(`scenario[${index}].name is required`);
    if (!scenario.path) errors.push(`scenario[${index}].path is required`);
    if (!scenario.method) errors.push(`scenario[${index}].method is required`);
    if (!Array.isArray(scenario.expectedStatus) || scenario.expectedStatus.length === 0) {
      errors.push(`scenario[${index}].expectedStatus is required`);
    }
    if (scenario.atMinute !== undefined && (scenario.atMinute < 0 || scenario.atMinute >= config.durationMinutes)) {
      errors.push(`scenario[${index}].atMinute must be inside the soak duration`);
    }
  }
  if (errors.length > 0) throw new Error(`Invalid soak configuration:\n- ${errors.join("\n- ")}`);
  return config;
}

export function assertTargetSafety(config, baseUrl, environment = process.env) {
  const parsedUrl = new URL(baseUrl);
  if (!/^https?:$/.test(parsedUrl.protocol)) throw new Error("Soak base URL must use HTTP or HTTPS");
  const hasWrites = [...config.scenarios, ...(config.scheduledScenarios ?? [])]
    .some(item => item.enabled !== false && item.writesData === true);
  if (hasWrites && environment.VLS_SOAK_ALLOW_WRITES !== "staging-only") {
    throw new Error("VLS_SOAK_ALLOW_WRITES=staging-only is required for write scenarios");
  }
  if (hasWrites && environment.VLS_SOAK_CONFIRMED_HOST !== parsedUrl.host) {
    throw new Error(`VLS_SOAK_CONFIRMED_HOST must exactly equal the staging host: ${parsedUrl.host}`);
  }
  return parsedUrl;
}

function parseArguments(argv) {
  const args = { validateOnly: false, durationMinutes: undefined };
  for (let index = 0; index < argv.length; index++) {
    if (argv[index] === "--config") args.configPath = argv[++index];
    else if (argv[index] === "--output") args.outputDirectory = argv[++index];
    else if (argv[index] === "--duration-minutes") args.durationMinutes = Number(argv[++index]);
    else if (argv[index] === "--validate") args.validateOnly = true;
    else throw new Error(`Unknown argument: ${argv[index]}`);
  }
  if (!args.configPath) throw new Error("--config is required");
  return args;
}

function chooseWeighted(scenarios) {
  const total = scenarios.reduce((sum, scenario) => sum + scenario.weight, 0);
  let cursor = Math.random() * total;
  for (const scenario of scenarios) {
    cursor -= scenario.weight;
    if (cursor <= 0) return scenario;
  }
  return scenarios.at(-1);
}

function sleep(milliseconds, stopSignal) {
  return new Promise(resolvePromise => {
    if (stopSignal.aborted) return resolvePromise();
    const timer = setTimeout(resolvePromise, milliseconds);
    stopSignal.addEventListener("abort", () => { clearTimeout(timer); resolvePromise(); }, { once: true });
  });
}

function csvCell(value) {
  const text = String(value ?? "");
  return /[",\r\n]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
}

class StatsStore {
  constructor(outputPath) {
    this.outputPath = outputPath;
    this.interval = new Map();
    this.total = new Map();
    this.startedAt = Date.now();
  }

  record(result) {
    for (const store of [this.interval, this.total]) {
      const current = store.get(result.scenario) ?? { durations: [], count: 0, errors: 0, bytes: 0 };
      current.count++;
      current.errors += result.ok ? 0 : 1;
      current.bytes += result.bytes;
      current.durations.push(result.durationMs);
      store.set(result.scenario, current);
    }
  }

  async flushInterval() {
    const elapsedSeconds = Math.round((Date.now() - this.startedAt) / 1000);
    const lines = [];
    for (const [scenario, stats] of [...this.interval.entries()].sort()) {
      lines.push([
        new Date().toISOString(), elapsedSeconds, scenario, stats.count, stats.errors,
        (stats.errors / Math.max(1, stats.count)).toFixed(6), percentile(stats.durations, 0.50),
        percentile(stats.durations, 0.95), percentile(stats.durations, 0.99),
        Math.max(...stats.durations), stats.bytes
      ].map(csvCell).join(","));
    }
    if (lines.length > 0) await appendFile(this.outputPath, `${lines.join("\n")}\n`, "utf8");
    this.interval.clear();
  }

  summary() {
    return [...this.total.entries()].sort().map(([scenario, stats]) => ({
      scenario,
      requests: stats.count,
      errors: stats.errors,
      errorRate: stats.errors / Math.max(1, stats.count),
      p50Ms: percentile(stats.durations, 0.50),
      p95Ms: percentile(stats.durations, 0.95),
      p99Ms: percentile(stats.durations, 0.99),
      maxMs: Math.max(...stats.durations),
      responseBytes: stats.bytes
    }));
  }
}

async function consumeBody(response) {
  if (!response.body) return 0;
  let bytes = 0;
  for await (const chunk of response.body) bytes += chunk.byteLength;
  return bytes;
}

async function createRequestBody(scenario, context) {
  if (scenario.filePathEnv) {
    const filePath = process.env[scenario.filePathEnv];
    if (!filePath) throw new Error(`${scenario.filePathEnv} is required for ${scenario.name}`);
    const content = await readFile(filePath);
    const form = new FormData();
    form.append(scenario.fileField ?? "file", new Blob([content]), scenario.fileName ?? basename(filePath));
    return { body: form, contentType: undefined };
  }
  if (scenario.bodyFileEnv) {
    const environmentName = renderTemplate(scenario.bodyFileEnv, context);
    const filePath = process.env[environmentName];
    if (!filePath) throw new Error(`${environmentName} is required for ${scenario.name}`);
    const template = JSON.parse(await readFile(filePath, "utf8"));
    return { body: JSON.stringify(renderTemplate(template, context)), contentType: "application/json" };
  }
  if (scenario.body === undefined) return { body: undefined, contentType: undefined };
  return { body: JSON.stringify(renderTemplate(scenario.body, context)), contentType: "application/json" };
}

async function executeScenario({ baseUrl, scenario, shop, stats, stopSignal }) {
  const context = { ...shop, today: new Date().toISOString().slice(0, 10), requestId: randomUUID() };
  const path = renderTemplate(scenario.path, context);
  const token = process.env[shop.tokenEnv];
  if (!token) throw new Error(`Missing token environment variable ${shop.tokenEnv}`);
  const { body, contentType } = await createRequestBody(scenario, context);
  const headers = renderTemplate(
    { Authorization: `Bearer ${token}`, Accept: scenario.accept ?? "application/json", ...(scenario.headers ?? {}) },
    context
  );
  if (contentType) headers["Content-Type"] = contentType;
  const started = performance.now();
  let bytes = 0;
  let status = 0;
  let error;
  try {
    const signal = AbortSignal.any([stopSignal, AbortSignal.timeout(scenario.timeoutMs ?? DEFAULT_TIMEOUT_MS)]);
    const response = await fetch(new URL(path, baseUrl), { method: scenario.method, headers, body, signal });
    status = response.status;
    bytes = await consumeBody(response);
    if (!scenario.expectedStatus.includes(status)) error = `unexpected status ${status}`;
  } catch (caught) {
    error = caught instanceof Error ? caught.message : String(caught);
  }
  const result = { scenario: scenario.name, ok: !error, status, bytes, durationMs: Math.round(performance.now() - started), error };
  if (error && stopSignal.aborted) {
    return { ...result, canceled: true };
  }
  stats.record(result);
  if (error) process.stderr.write(`${new Date().toISOString()} ${shop.name}/${scenario.name}: ${error}\n`);
  return result;
}

async function worker({ baseUrl, scenarios, shop, thinkTime, stats, stopSignal, deadline }) {
  while (!stopSignal.aborted && Date.now() < deadline) {
    await executeScenario({ baseUrl, scenario: chooseWeighted(scenarios), shop, stats, stopSignal });
    const delay = thinkTime.minMs + Math.random() * (thinkTime.maxMs - thinkTime.minMs);
    await sleep(delay, stopSignal);
  }
}

async function scheduledWorker({ baseUrl, scheduled, shops, stats, stopSignal, startedAt }) {
  for (const scenario of scheduled.filter(item => item.enabled !== false).sort((a, b) => a.atMinute - b.atMinute)) {
    const dueAt = startedAt + scenario.atMinute * 60_000;
    if (Date.now() < dueAt) await sleep(dueAt - Date.now(), stopSignal);
    if (stopSignal.aborted) return;
    const shop = shops[scenario.shopIndex ?? 0];
    process.stdout.write(`${new Date().toISOString()} starting checkpoint ${scenario.name} on ${shop.name}\n`);
    await executeScenario({ baseUrl, scenario, shop, stats, stopSignal });
  }
}

export async function run(config, options = {}) {
  validateConfig(config);
  const durationMinutes = options.durationMinutes ?? config.durationMinutes;
  const baseUrl = process.env[config.baseUrlEnv ?? "VLS_SOAK_BASE_URL"];
  if (!baseUrl) throw new Error(`${config.baseUrlEnv ?? "VLS_SOAK_BASE_URL"} is required`);
  assertTargetSafety(config, baseUrl);

  const outputDirectory = resolve(options.outputDirectory ?? `memory-baseline-output/soak-${Date.now()}`);
  await mkdir(outputDirectory, { recursive: true });
  const intervalPath = resolve(outputDirectory, "soak-intervals.csv");
  const summaryPath = resolve(outputDirectory, "soak-summary.json");
  await writeFile(intervalPath, "captured_at_utc,elapsed_seconds,scenario,requests,errors,error_rate,p50_ms,p95_ms,p99_ms,max_ms,response_bytes\n", "utf8");
  const stats = new StatsStore(intervalPath);
  const stop = new AbortController();
  const startedAt = Date.now();
  const deadline = startedAt + durationMinutes * 60_000;
  const stopNow = () => stop.abort();
  process.once("SIGINT", stopNow);
  process.once("SIGTERM", stopNow);

  const scenarios = config.scenarios.filter(item => item.enabled !== false);
  const tasks = [];
  for (const shop of config.shops) {
    for (let index = 0; index < config.virtualUsersPerShop; index++) {
      tasks.push(worker({ baseUrl, scenarios, shop, thinkTime: config.thinkTime, stats, stopSignal: stop.signal, deadline }));
    }
  }
  tasks.push(scheduledWorker({ baseUrl, scheduled: config.scheduledScenarios ?? [], shops: config.shops, stats, stopSignal: stop.signal, startedAt }));
  const interval = setInterval(() => stats.flushInterval().catch(error => process.stderr.write(`${error.stack}\n`)), (config.intervalSeconds ?? 60) * 1000);
  const deadlineTimer = setTimeout(stopNow, Math.max(0, deadline - Date.now()));
  await Promise.all(tasks);
  clearInterval(interval);
  clearTimeout(deadlineTimer);
  await stats.flushInterval();
  const summary = { startedAt: new Date(startedAt).toISOString(), endedAt: new Date().toISOString(), durationMinutes, shops: config.shops.length, virtualUsers: config.shops.length * config.virtualUsersPerShop, scenarios: stats.summary() };
  await writeFile(summaryPath, `${JSON.stringify(summary, null, 2)}\n`, "utf8");
  return { outputDirectory, summary };
}

async function main() {
  const args = parseArguments(process.argv.slice(2));
  const config = validateConfig(JSON.parse(await readFile(resolve(args.configPath), "utf8")));
  if (args.validateOnly) {
    process.stdout.write(`Valid Phase 0 soak config: 5 shops, ${config.virtualUsersPerShop * 5} virtual users, ${config.durationMinutes} minutes\n`);
    return;
  }
  const result = await run(config, args);
  process.stdout.write(`${JSON.stringify(result.summary, null, 2)}\nEvidence: ${result.outputDirectory}\n`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  main().catch(error => { process.stderr.write(`${error.stack ?? error}\n`); process.exitCode = 1; });
}
