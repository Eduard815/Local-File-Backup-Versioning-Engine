import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
test("entrypoint is local and mounts the React console", async () => {
  const html = await readFile(
    new URL("../index.html", import.meta.url),
    "utf8",
  );
  assert.match(html, /<html lang="en">/);
  assert.match(html, /id="root"/);
  assert.match(html, /src="\/src\/main.tsx"/);
  assert.doesNotMatch(html, /https?:\/\//);
});
