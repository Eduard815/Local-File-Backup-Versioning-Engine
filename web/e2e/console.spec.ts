import { test, expect } from "@playwright/test";
import { spawn, type ChildProcess } from "node:child_process";
import {
  mkdtemp,
  mkdir,
  writeFile,
  readFile,
  readdir,
  rm,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { createHash } from "node:crypto";
import { once } from "node:events";

test("back up, compare, restore, verify and import into a fresh H2 catalog", async ({
  page,
  request,
}) => {
  const dir = await mkdtemp(path.join(tmpdir(), "local-vault-e2e-"));
  const vault = path.join(dir, "vault"),
    src = path.join(dir, "source"),
    dest = path.join(dir, "restored");
  await Promise.all([mkdir(vault), mkdir(src)]);
  const original = Buffer.from("First revision. ".repeat(4096));
  await writeFile(path.join(src, "report.txt"), original);
  await writeFile(
    path.join(src, "notes-Δ.txt"),
    "Additional notes. ".repeat(2048),
  );
  let child: ChildProcess | undefined;
  page.on("pageerror", (e) => console.log("Page error", e.message));
  const succeeded = new Set<string>();
  function record(method: string, url: string) {
    const route = new URL(url).pathname.replace(
      /[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}/gi,
      "{id}",
    );
    succeeded.add(method.toUpperCase() + " " + route);
  }

  // Cut the first stream before delivering progress. Hold the REST response
  // until EventSource retries so even a fast backup exercises both paths.
  let dropped = "";
  let resumed = false;
  let synchronizedJob = false;
  await page.route(/\/api\/v1\/jobs\/[0-9a-f-]+\/events$/, async (route) => {
    const url = route.request().url();
    if (dropped) {
      await route.continue();
      return;
    }
    const server = await route.fetch();
    expect(server.status()).toBe(200);
    expect(await server.text()).toContain("event: progress");
    dropped = url;
    await route.fulfill({
      contentType: "text/event-stream",
      body: "retry: 25\n: stream interrupted\n\n",
    });
  });
  await page.route(/\/api\/v1\/jobs\/[0-9a-f-]+$/, async (route) => {
    if (route.request().url() + "/events" !== dropped || synchronizedJob) {
      await route.continue();
      return;
    }
    const response = await route.fetch();
    expect(response.status()).toBe(200);
    expect((await response.json()).state).toBe("SUCCEEDED");
    await expect.poll(() => resumed).toBe(true);
    await route.fulfill({ response });
    synchronizedJob = true;
  });
  page.on("response", (r) => {
    if (r.ok()) {
      if (r.url() === dropped && r.headers()["cache-control"]?.includes("no-store"))
        resumed = true;
      if (!r.url().endsWith("/events") || r.headers()["cache-control"]?.includes("no-store"))
        record(r.request().method(), r.url());
    }
    if (r.status() >= 400 || r.url().endsWith("/events"))
      console.log("HTTP", r.status(), new URL(r.url()).pathname);
  });
  async function stop() {
    if (child && child.exitCode === null && !child.killed) {
      const done = once(child, "exit");
      child.kill();
      await done;
    }
  }
  async function start(db: string) {
    child = spawn(
      process.env.JAVA_EXE || "java",
      ["-Xmx512m", "-jar", path.resolve("../backup-app/target/local-backup.jar")],
      {
        env: {
          ...process.env,
          VAULT_PORT: "0",
          VAULT_DATA: path.join(dir, db),
        },
        stdio: ["ignore", "pipe", "pipe"],
      },
    );
    child.stdout!.on("data", (d) => {
      for (const l of d.toString().split("\n"))
        if (/ERROR|Caused by:|Exception/.test(l)) console.log(l.slice(0, 250));
    });
    child.stderr!.on("data", (d) => {
      if (d.toString().includes("Exception"))
        console.log(d.toString().slice(0, 500));
    });
    return await new Promise<{ url: string; code: string }>(
      (resolve, reject) => {
        let output = "";
        const timer = setTimeout(
          () => reject(new Error("Spring Boot startup timed out")),
          65000,
        );
        child!.once("error", reject);
        child!.once("exit", () => {
          clearTimeout(timer);
          reject(
            new Error(
              output.replace(/bootstrap code:.*/g, "[redacted]").slice(-4000),
            ),
          );
        });
        child!.stdout!.on("data", (data) => {
          output += data.toString();
          const code = output.match(/bootstrap code: (\S+)/)?.[1],
            port = output.match(/Tomcat started on port (\d+)/)?.[1];
          if (code && port) {
            clearTimeout(timer);
            resolve({ url: "http://127.0.0.1:" + port, code });
          }
        });
      },
    );
  }
  async function signin(db: string) {
    const s = await start(db);
    await page.goto(s.url);
    await page.getByLabel("Access code").waitFor();
    await page.getByLabel("Access code").fill(s.code);
    await page
      .getByRole("button", { name: "Sign in", exact: true })
      .click();
    return s.url;
  }
  const nav = (name: string) =>
    page
      .getByRole("navigation")
      .getByRole("button", { name, exact: true })
      .click();
  async function job() {
    const status = page.locator(".heading .status").first();
    await expect(status).toBeVisible();
    try {
      await expect(status).toHaveText("SUCCEEDED", { timeout: 20000 });
    } catch (e) {
      const response = await page.request.get(
        new URL("/api/v1/jobs", page.url()).href,
        { timeout: 4000 },
      );
      console.log(
        "Job states",
        (await response.json()).map((x: any) => [
          x.kind,
          x.state,
          x.error_code,
        ]),
      );
      throw e;
    }
  }
  try {
    const url = await signin("catalog-a");
    await expect(page.getByLabel("Vault directory")).toBeVisible();
    expect((await request.get(url + "/api/v1/snapshots")).status()).toBe(401);
    const schema = await page.request.get(url + "/api/v1/openapi");
    expect(schema.status()).toBe(200);
    const { paths } = await schema.json();
    expect(paths["/api/v1/restores/preview"].post).toBeTruthy();
    const operations = Object.entries(paths).flatMap(([route, verbs]) =>
      Object.keys(verbs as object)
        .filter((key) => ["get", "post", "patch", "delete"].includes(key))
        .map((key) => key.toUpperCase() + " " + route),
    );
    expect(operations).toHaveLength(34);
    expect(
      (
        await request.get(url + "/api/v1/session", {
          headers: { Host: "example.invalid" },
        })
      ).status(),
    ).toBe(403);
    expect(
      (
        await request.post(url + "/api/v1/vault/lock", {
          headers: { Origin: "http://other.invalid" },
        })
      ).status(),
    ).toBe(403);
    expect((await page.request.post(url + "/api/v1/vault/lock")).status()).toBe(
      403,
    );
    await page.getByLabel("Vault directory").fill(vault);
    await page.getByLabel("Password", { exact: true }).fill("fixture-password");
    await page
      .getByRole("button", { name: "Create vault", exact: true })
      .click();
    await page.getByRole("navigation").waitFor();
    await nav("Plans");
    await page.getByLabel("Plan name").fill("Demo project");
    await page.getByLabel("Source directory").fill(src);
    await page
      .getByLabel("Recent snapshots to keep")
      .scrollIntoViewIfNeeded();
    await page.getByRole("button", { name: "Save plan" }).click();
    await page.getByRole("button", { name: "Start backup" }).waitFor();
    await page.getByRole("button", { name: "Start backup" }).click();
    await job();
    await expect.poll(() => synchronizedJob, { timeout: 15000 }).toBe(true);
    expect(resumed).toBe(true);
    console.log("SSE reconnected and REST returned the final job state");
    await writeFile(path.join(src, "report.txt"), "Updated version");
    await nav("Plans");
    await page.getByRole("button", { name: "Start backup" }).click();
    await job();
    await nav("Dashboard");
    await expect(
      page.getByText("Latest snapshot", { exact: false }),
    ).toBeVisible();
    await nav("Snapshots");
    const opts = page.getByRole("combobox", { name: "Snapshot", exact: true });
    await expect(opts.locator("option")).toHaveCount(3);
    await opts.selectOption({ index: 2 });
    await page.getByRole("button", { name: "Show files" }).click();
    await expect(page.getByText("report.txt", { exact: true })).toBeVisible();
    await page.getByLabel("Second snapshot").selectOption({ index: 1 });
    await page.getByRole("button", { name: "Compare", exact: true }).click();
    await expect(page.getByText("MODIFIED_CONTENT")).toBeVisible();
    await page.getByRole("checkbox", { name: /report\.txt/ }).check();
    await nav("Restore");
    await page.getByLabel("New destination directory").fill(dest);
    await page
      .getByRole("button", { name: "Preview restore" })
      .click();
    await page.getByRole("button", { name: "Confirm restore" }).waitFor();
    await page.getByRole("button", { name: "Confirm restore" }).click();
    await job();
    expect(
      createHash("sha256")
        .update(await readFile(path.join(dest, "report.txt")))
        .digest("hex"),
    ).toBe(createHash("sha256").update(original).digest("hex"));
    expect(await readdir(dest)).toEqual(["report.txt"]);
    await nav("Maintenance");
    await page.getByRole("button", { name: "Verify vault" }).click();
    await job();

    // Exercise the remaining operations with the browser's authenticated session.
    const session = await page.request.get(url + "/api/v1/session");
    const { csrf, authenticated } = await session.json();
    expect(authenticated).toBe(true);
    async function call(
      method: string, endpoint: string, data?: object, headers?: Record<string, string>,
    ) {
      const target = url + "/api/v1/" + endpoint;
      const response = await page.request.fetch(target, {
        method, data, headers: { "X-CSRF-TOKEN": csrf, Origin: url, ...headers },
      });
      expect(response.ok(), method + " " + endpoint + " " + response.status()).toBe(true);
      record(method, target);
      const body = await response.text();
      return body ? JSON.parse(body) : undefined;
    }
    const [plan] = await call("GET", "plans");
    const { items } = await call("GET", "snapshots");
    expect(items).toHaveLength(2);
    const old = items[1].id;
    await call("POST", "settings", { workers: 1 });
    expect((await call("GET", "vault")).workers).toBe(1);
    await call("PATCH", "plans/" + plan.id, {
      label: plan.label, root: src, version: plan.version, exclusions: [],
      intervalMinutes: 0, keepLast: 1, calendarKeep: false, enabled: false,
    });
    await call("PATCH", "snapshots/" + old, { pinned: true });
    const protect = await call("POST", "retention/preview", { planId: plan.id });
    expect(protect.preview.candidates).toEqual([]);
    await call("PATCH", "snapshots/" + old, { pinned: false });
    const expire = await call("POST", "retention/preview", { planId: plan.id });
    expect(expire.preview.candidates).toEqual([old]);
    await call("POST", "retention/apply", { token: expire.token });
    expect(await call("GET", "trash")).toEqual([old + ".manifest"]);
    await call("POST", "trash/" + old + "/recover");
    expect(await call("GET", "trash")).toEqual([]);
    const gc = await call("POST", "gc/preview");
    expect(gc.preview.candidates).toEqual([]);
    await call("POST", "gc/apply", { token: gc.token });
    expect((await call("GET", "audit")).length).toBeGreaterThan(0);
    await call("GET", "metrics");
    await writeFile(path.join(src, "cancel.bin"), Buffer.alloc(32 << 20, 7));
    const { jobId } = await call("POST", "plans/" + plan.id + "/backups", undefined,
      { "Idempotency-Key": "cancel-fixture-001" });
    await call("POST", "jobs/" + jobId + "/cancel");
    await expect.poll(async () => (await call("GET", "jobs/" + jobId)).state,
      { timeout: 15000 }).toBe("CANCELLED");
    expect((await call("GET", "snapshots")).items).toHaveLength(2);
    await call("DELETE", "plans/" + plan.id);
    expect(await call("GET", "plans")).toEqual([]);
    await call("POST", "vault/lock");
    expect((await call("GET", "vault")).open).toBe(false);
    const opened = await call("POST", "vault/unlock", { password: "fixture-password" });
    expect(opened.open).toBe(true);
    await call("POST", "logout");
    expect((await page.request.get(url + "/api/v1/snapshots")).status()).toBe(401);
    await stop();
    await page.context().clearCookies();
    await signin("catalog-b");
    await page.getByRole("button", { name: "Existing vault" }).click();
    await page.getByLabel("Vault directory").fill(vault);
    await page.getByLabel("Password", { exact: true }).fill("fixture-password");
    await page
      .getByRole("button", { name: "Unlock", exact: true })
      .click();
    await nav("Snapshots");
    await expect(
      page
        .getByRole("combobox", { name: "Snapshot", exact: true })
        .locator("option"),
    ).toHaveCount(3);
    await expect(
      page.getByRole("button", { name: "Unpin snapshot" }),
    ).toBeVisible();
    const objects = await readdir(path.join(vault, "blobs"), {
      recursive: true,
    });
    const damaged = path.join(
      vault,
      "blobs",
      objects.find((n) => n.endsWith(".blob"))!,
    );
    const cipher = await readFile(damaged);
    cipher[cipher.length - 1] ^= 1;
    await writeFile(damaged, cipher);
    await nav("Maintenance");
    await page.getByRole("button", { name: "Verify vault" }).click();
    await expect(page.locator(".heading .status").first()).toHaveText(
      "FAILED",
      { timeout: 20000 },
    );
    await nav("Maintenance");
    const refusal = page.waitForResponse((response) => response.url().endsWith("/gc/preview"));
    await page
      .getByRole("button", { name: "Preview cleanup" })
      .click();
    await expect(page.getByRole("alert")).toBeVisible();
    expect((await refusal).status()).toBe(422);
    expect(await readFile(damaged)).toEqual(cipher);
    expect(operations.filter((operation) => !succeeded.has(operation))).toEqual([]);
    console.log("OpenAPI operations with successful responses", operations.length);
  } finally {
    await stop();
    await rm(dir, {
      recursive: true,
      force: true,
      maxRetries: 5,
      retryDelay: 200,
    });
  }
});
