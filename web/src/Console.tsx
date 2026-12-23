import { useCallback, useEffect, useState } from "react";
import { api, session, bytes } from "./client";
import "./style.css";

type Row = Record<string, any>;
const sections = [
  "Panou general",
  "Planuri",
  "Activitate",
  "Snapshoturi",
  "Restaurare",
  "Întreținere",
  "Setări",
];
const glyphs = ["▦", "▤", "≋", "◫", "↶", "◇", "⚙"];
const time = (s: string) => (s ? new Date(s).toLocaleString("ro-RO") : "—");
const short = (s: string) => s?.slice(0, 8) || "—";
function Field({
  label,
  children,
}: {
  label: string;
  children: React.ReactNode;
}) {
  return (
    <label>
      <span>{label}</span>
      {children}
    </label>
  );
}
function Empty({ children }: { children: React.ReactNode }) {
  return <div className="empty">{children}</div>;
}
function Status({ value }: { value: string }) {
  return (
    <span
      className={
        "status " +
        (["FAILED", "DAMAGED", "UNREADABLE"].includes(value) ? "bad" : "")
      }
    >
      {value}
    </span>
  );
}
function Stats({ items }: { items: [string, string][] }) {
  return (
    <div className="stats">
      {items.map(([k, v]) => (
        <div key={k}>
          <span>{k}</span>
          <strong>{v}</strong>
        </div>
      ))}
    </div>
  );
}
function Brand() {
  return (
    <div className="brand">
      <i aria-hidden="true">
        <b />
        <b />
        <b />
      </i>
      <strong>Local Vault</strong>
    </div>
  );
}
const fresh = {
  label: "",
  root: "",
  exclusions: "",
  intervalMinutes: 60,
  enabled: false,
  keepLast: 10,
  calendarKeep: false,
};
export default function Console() {
  const [auth, setAuth] = useState<boolean | null>(null),
    [vault, setVault] = useState<Row>({}),
    [screen, setScreen] = useState(0),
    [mode, setMode] = useState("init");
  const [error, setError] = useState(""),
    [notice, setNotice] = useState(""),
    [wait, setWait] = useState(false),
    [code, setCode] = useState(""),
    [path, setPath] = useState(""),
    [password, setPassword] = useState("");
  const [plans, setPlans] = useState<Row[]>([]),
    [snaps, setSnaps] = useState<Row[]>([]),
    [hist, setHistory] = useState<Row[]>([]),
    [stats, setStats] = useState<Row>({});
  const [form, setForm] = useState<Row>({ ...fresh }),
    [planId, setPlanId] = useState(""),
    [sid, setSnapshotId] = useState(""),
    [second, setSecond] = useState("");
  const [entries, setEntries] = useState<Row[]>([]),
    [changes, setChanges] = useState<Row[]>([]),
    [issues, setIssues] = useState<Row[]>([]);
  const [cursor, setCursor] = useState(""),
    [diffCursor, setDiffCursor] = useState(""),
    [prefix, setPrefix] = useState(""),
    [selection, setSelection] = useState<string[]>([]),
    [dest, setDest] = useState(""),
    [preview, setPreview] = useState<Row | null>(null);
  const [maintenance, setMaintenance] = useState<Row | null>(null),
    [trash, setTrash] = useState<string[]>([]),
    [audit, setAudit] = useState<Row[]>([]),
    [workers, setWorkers] = useState(2);
  const [live, setLive] = useState<Row | null>(null),
    [watch, setWatch] = useState(""),
    [snapCursor, setSnapCursor] = useState("");
  async function act(fn: () => Promise<void>) {
    setWait(true);
    setError("");
    setNotice("");
    try {
      await fn();
    } catch (e) {
      setError(e instanceof Error ? e.message : "Operația a eșuat");
    } finally {
      setWait(false);
    }
  }
  const refresh = useCallback(async () => {
    const v = await api("vault");
    setVault(v);
    setWorkers(v.workers);
    if (v.path) setPath(v.path);
    if (!v.open) {
      setMode(v.path ? "unlock" : "init");
      setWatch("");
      setLive(null);
      setSnaps([]);
      setPlans([]);
      setHistory([]);
      setAudit([]);
      setIssues([]);
      setEntries([]);
      setChanges([]);
      setTrash([]);
      setMaintenance(null);
      setScreen(0);
      return;
    }
    const [pl, sn, h] = await Promise.all([
      api("plans"),
      api("snapshots"),
      api("jobs"),
    ]);
    setPlans(pl);
    setSnaps(sn.items);
    setSnapCursor(sn.next || "");
    setHistory(h);
    setPlanId((x) => (pl.some((p: Row) => p.id === x) ? x : pl[0]?.id || ""));
    setSnapshotId((x) =>
      sn.items.some((p: Row) => p.id === x) ? x : sn.items[0]?.id || "",
    );
    if (v.active) setWatch(v.active);
    try {
      setStats(await api("metrics"));
    } catch {
      setStats({});
      setError("Depozitul conține obiecte indisponibile. Rulează verificarea.");
    }
    setAudit(await api("audit"));
    setTrash(await api("trash"));
  }, []);
  useEffect(() => {
    session()
      .then(async (ok) => {
        setAuth(ok);
        if (ok) await refresh();
      })
      .catch((e) => {
        setAuth(false);
        setError(e.message);
      });
  }, [refresh]);
  useEffect(() => {
    if (!watch || !vault.open) return;
    const es = new EventSource("/api/v1/jobs/" + watch + "/events");
    let ended = false,
      lastEvent = Date.now();
    const update = (row: Row) => {
      if (ended) return;
      lastEvent = Date.now();
      setLive(row);
      if (!["RUNNING", "QUEUED", "COMMITTING"].includes(row.state)) {
        ended = true;
        es.close();
        setWatch("");
        void refresh().catch((e) => setError(e.message));
      }
    };
    const sync = () => {
      if (!ended)
        void api("jobs/" + watch)
          .then(update)
          .catch((e) => {
            if (!ended) setError(e.message);
          });
    };
    es.addEventListener("progress", (e) =>
      update(JSON.parse((e as MessageEvent).data)),
    );
    es.onerror = sync;
    const fallback = setInterval(() => {
      if (Date.now() - lastEvent >= 5000) sync();
    }, 5500);
    return () => {
      ended = true;
      clearInterval(fallback);
      es.close();
    };
  }, [watch, vault.open, refresh]);
  useEffect(() => {
    setEntries([]);
    setChanges([]);
    setIssues([]);
    setCursor("");
    setDiffCursor("");
    setSelection([]);
    setPreview(null);
  }, [sid]);
  useEffect(() => {
    setPreview(null);
  }, [dest, selection]);
  useEffect(() => {
    setMaintenance(null);
  }, [planId]);
  async function browse(next = "") {
    const r = await api(
      "snapshots/" +
        sid +
        "/entries?limit=50&cursor=" +
        encodeURIComponent(next) +
        "&prefix=" +
        encodeURIComponent(prefix),
    );
    setEntries((old) => (next ? [...old, ...r.items] : r.items));
    setCursor(r.next || "");
    setIssues(await api("snapshots/" + sid + "/errors"));
  }
  async function compare(next = "") {
    const r = await api(
      "snapshots/diff?from=" +
        sid +
        "&to=" +
        second +
        "&cursor=" +
        encodeURIComponent(next),
    );
    setChanges((old) => (next ? [...old, ...r.items] : r.items));
    setDiffCursor(r.next || "");
  }
  async function launched(p: Promise<Row>) {
    const r = await p;
    setLive(await api("jobs/" + r.jobId));
    setWatch(r.jobId);
    setScreen(2);
  }
  function selectSnap() {
    return (
      <Field label="Snapshot">
        <select value={sid} onChange={(e) => setSnapshotId(e.target.value)}>
          <option value="">Alege versiunea</option>
          {snaps.map((s) => (
            <option key={s.id} value={s.id}>
              {s.label} · {time(s.created_at)} · {short(s.id)}
            </option>
          ))}
        </select>
      </Field>
    );
  }
  function history(rows: Row[]) {
    return rows.length ? (
      <div className="table">
        <table>
          <thead>
            <tr>
              <th>Operație</th>
              <th>Data pornirii</th>
              <th>Stare</th>
              <th>Date citite</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((j) => (
              <tr key={j.id}>
                <td>
                  <button
                    className="link"
                    onClick={() =>
                      act(async () => {
                        setLive(await api("jobs/" + j.id));
                        setScreen(2);
                      })
                    }
                  >
                    {j.kind} · {short(j.id)}
                  </button>
                </td>
                <td>{time(j.created_at)}</td>
                <td>
                  <Status value={j.state} />
                </td>
                <td>{j.counters ? bytes(JSON.parse(j.counters).read) : "—"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    ) : (
      <Empty>Nicio operație înregistrată.</Empty>
    );
  }
  const alerts = (
    <>
      {error && (
        <div role="alert" className="alert">
          {error}
        </div>
      )}
      {notice && (
        <div role="status" className="note">
          {notice}
        </div>
      )}
    </>
  );
  if (auth === null)
    return (
      <main className="gate">
        <Brand />
        <p>Se încarcă sesiunea…</p>
      </main>
    );
  if (!auth || !vault.open)
    return (
      <main className="gate">
        <article>
          <Brand />
          <div className="separator" />
          <h1>
            {!auth
              ? "Autentificare locală"
              : mode === "init"
                ? "Creează un depozit"
                : "Deschide depozitul"}
          </h1>
          <p>
            {!auth
              ? "Introdu codul afișat în consola aplicației."
              : mode === "init"
                ? "Alege un director gol și păstrează parola pentru restaurare."
                : "Deblochează snapshoturile cu parola depozitului."}
          </p>
          {alerts}
          {!auth ? (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                act(async () => {
                  await api("login", "POST", { code });
                  setCode("");
                  setAuth(await session());
                  await refresh();
                });
              }}
            >
              <Field label="Cod de acces">
                <input
                  required
                  type="password"
                  autoComplete="one-time-code"
                  value={code}
                  onChange={(e) => setCode(e.target.value)}
                />
              </Field>
              <button disabled={wait}>Autentificare</button>
            </form>
          ) : (
            <>
              <div className="tabs">
                {(vault.path
                  ? [["unlock", "Depozit existent"]]
                  : [
                      ["init", "Depozit nou"],
                      ["open", "Depozit existent"],
                    ]
                ).map(([m, t]) => (
                  <button
                    key={m}
                    className={m === mode ? "selected" : ""}
                    onClick={() => setMode(m)}
                  >
                    {t}
                  </button>
                ))}
              </div>
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  act(async () => {
                    try {
                      await api(
                        "vault/" +
                          (mode === "unlock" && path !== vault.path
                            ? "open"
                            : mode),
                        "POST",
                        { path, password },
                      );
                      await refresh();
                    } finally {
                      setPassword("");
                    }
                  });
                }}
              >
                {vault.missed > 0 && (
                  <p className="note">
                    Depozit blocat · {vault.missed} planuri scadente. Fiecare va
                    rula o dată după deblocare.
                  </p>
                )}
                <Field label="Directorul depozitului">
                  <input
                    required
                    value={path}
                    onChange={(e) => setPath(e.target.value)}
                    placeholder="D:\Backup\Vault"
                  />
                </Field>
                <Field label="Parolă">
                  <input
                    required
                    minLength={mode === "init" ? 8 : 1}
                    type="password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                  />
                </Field>
                <button disabled={wait}>
                  {mode === "init" ? "Creează depozitul" : "Deblochează"}
                </button>
              </form>
            </>
          )}
        </article>
      </main>
    );
  return (
    <div className="shell">
      <aside>
        <Brand />
        <nav>
          {sections.map((s, i) => (
            <button
              key={s}
              className={screen === i ? "current" : ""}
              onClick={() => {
                setScreen(i);
                setError("");
                setNotice("");
              }}
            >
              <i aria-hidden="true">{glyphs[i]}</i>
              {s}
            </button>
          ))}
        </nav>
        <div className="vaultStatus">
          <span className="dot" />
          Depozit deschis<small title={vault.path}>{vault.path}</small>
          <button
            onClick={() =>
              act(async () => {
                await api("vault/lock", "POST");
                await refresh();
              })
            }
          >
            Blochează depozitul
          </button>
        </div>
      </aside>
      <main className="workspace">
        <header>
          <span>
            Consolă locală <em>/</em> {sections[screen]}
          </span>
          <button
            className="secondary"
            disabled={wait}
            onClick={() => act(refresh)}
          >
            ↻ Actualizează
          </button>
        </header>
        <h1>{sections[screen]}</h1>
        {alerts}
        {wait && (
          <div className="busy" role="status">
            Operație în curs…
          </div>
        )}
        {screen === 0 && (
          <>
            <Stats
              items={[
                ["Snapshoturi active", String(stats.snapshots ?? snaps.length)],
                [
                  "Date logice",
                  stats.logical == null ? "—" : bytes(stats.logical),
                ],
                [
                  "Stocare fizică",
                  stats.physical == null ? "—" : bytes(stats.physical),
                ],
                [
                  "Economie",
                  stats.saving == null
                    ? "—"
                    : (stats.saving * 100).toFixed(1) + "%",
                ],
              ]}
            />
            {snaps.length > 0 && (
              <section>
                <div className="heading">
                  <h2>Starea depozitului</h2>
                  <button className="secondary" onClick={() => setScreen(5)}>
                    Întreținere
                  </button>
                </div>
                <p>
                  Ultima versiune · {time(snaps[0].created_at)} ·{" "}
                  <Status value={snaps[0].completeness || snaps[0].health} />
                </p>
                <p>
                  {stats.verified ?? 0} versiuni verificate ·{" "}
                  {stats.damaged ??
                    snaps.filter((s) =>
                      ["DAMAGED", "UNREADABLE"].includes(s.health),
                    ).length}{" "}
                  cu probleme
                </p>
                {stats.storage && (
                  <small>
                    Pe disc {bytes(stats.storage.total || 0)} · Coș{" "}
                    {bytes(stats.storage.trash || 0)} · Blocuri orfane{" "}
                    {bytes(stats.storage.orphan || 0)} · Temporare{" "}
                    {bytes(stats.storage.staging || 0)}
                  </small>
                )}
              </section>
            )}
            <section>
              <div className="heading">
                <h2>Planuri de backup</h2>
                <button onClick={() => setScreen(1)}>
                  ＋ Configurează un plan
                </button>
              </div>
              {plans.length ? (
                plans.map((p) => (
                  <div className="row" key={p.id}>
                    <div>
                      <strong>{p.label}</strong>
                      <small>{p.root}</small>
                    </div>
                    <button
                      className="secondary"
                      disabled={wait}
                      onClick={() =>
                        act(() =>
                          launched(
                            api(
                              "plans/" + p.id + "/backups",
                              "POST",
                              {},
                              { "Idempotency-Key": crypto.randomUUID() },
                            ),
                          ),
                        )
                      }
                    >
                      Pornește backup
                    </button>
                  </div>
                ))
              ) : (
                <Empty>
                  Adaugă primul director sursă pentru a crea un snapshot.
                </Empty>
              )}
            </section>
            <section>
              <h2>Activitate recentă</h2>
              {history(hist.slice(0, 5))}
            </section>
          </>
        )}
        {screen === 1 && (
          <>
            <section>
              <h2>Planuri configurate</h2>
              {plans.length ? (
                plans.map((p) => (
                  <div className="row" key={p.id}>
                    <div>
                      <strong>{p.label}</strong>
                      <small>
                        {p.root} ·{" "}
                        {p.enabled
                          ? "La " +
                            p.interval_minutes +
                            " min · " +
                            p.schedule_state +
                            " · " +
                            time(p.due_at)
                          : "Manual"}
                      </small>
                    </div>
                    <div className="actions">
                      <button
                        className="secondary"
                        onClick={() =>
                          setForm({
                            id: p.id,
                            version: p.version,
                            label: p.label,
                            root: p.root,
                            exclusions: JSON.parse(p.rules_json).join("\n"),
                            intervalMinutes: p.interval_minutes,
                            keepLast: p.keep_last,
                            enabled: p.enabled,
                            calendarKeep: p.calendar_keep,
                          })
                        }
                      >
                        Editează
                      </button>
                      <button
                        disabled={wait}
                        onClick={() =>
                          act(() =>
                            launched(
                              api(
                                "plans/" + p.id + "/backups",
                                "POST",
                                {},
                                { "Idempotency-Key": crypto.randomUUID() },
                              ),
                            ),
                          )
                        }
                      >
                        Pornește backup
                      </button>
                    </div>
                  </div>
                ))
              ) : (
                <Empty>Niciun plan configurat.</Empty>
              )}
            </section>
            <section>
              <h2>{form.id ? "Editează planul" : "Plan nou"}</h2>
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  act(async () => {
                    await api(
                      "plans" + (form.id ? "/" + form.id : ""),
                      form.id ? "PATCH" : "POST",
                      {
                        ...form,
                        exclusions: form.exclusions.split("\n").filter(Boolean),
                      },
                    );
                    setForm({ ...fresh });
                    await refresh();
                    setNotice("Plan salvat.");
                  });
                }}
              >
                {(
                  [
                    ["label", "Numele planului"],
                    ["root", "Director sursă"],
                  ] as const
                ).map(([k, t]) => (
                  <Field key={k} label={t}>
                    <input
                      required
                      value={form[k]}
                      onChange={(e) =>
                        setForm({ ...form, [k]: e.target.value })
                      }
                    />
                  </Field>
                ))}
                <Field label="Excluderi glob · o regulă pe linie">
                  <textarea
                    value={form.exclusions}
                    onChange={(e) =>
                      setForm({ ...form, exclusions: e.target.value })
                    }
                  />
                </Field>
                <div className="cols">
                  <Field label="Interval în minute">
                    <input
                      type="number"
                      min="1"
                      value={form.intervalMinutes}
                      onChange={(e) =>
                        setForm({ ...form, intervalMinutes: +e.target.value })
                      }
                    />
                  </Field>
                  <Field label="Ultimele versiuni păstrate">
                    <input
                      type="number"
                      min="1"
                      value={form.keepLast}
                      onChange={(e) =>
                        setForm({ ...form, keepLast: +e.target.value })
                      }
                    />
                  </Field>
                </div>
                <label className="check">
                  <input
                    type="checkbox"
                    checked={form.enabled}
                    onChange={(e) =>
                      setForm({ ...form, enabled: e.target.checked })
                    }
                  />
                  Backup periodic
                </label>
                <label className="check">
                  <input
                    type="checkbox"
                    checked={form.calendarKeep}
                    onChange={(e) =>
                      setForm({ ...form, calendarKeep: e.target.checked })
                    }
                  />
                  Păstrează și versiunile zilnice și săptămânale
                </label>
                <div className="actions">
                  <button disabled={wait}>Salvează planul</button>
                  {form.id && (
                    <>
                      <button
                        type="button"
                        className="secondary"
                        onClick={() => setForm({ ...fresh })}
                      >
                        Renunță
                      </button>
                      <button
                        type="button"
                        className="secondary"
                        onClick={() => {
                          if (
                            window.confirm(
                              "Elimini configurarea planului? Snapshoturile se păstrează.",
                            )
                          )
                            void act(async () => {
                              await api("plans/" + form.id, "DELETE");
                              setForm({ ...fresh });
                              await refresh();
                            });
                        }}
                      >
                        Șterge planul
                      </button>
                    </>
                  )}
                </div>
              </form>
            </section>
          </>
        )}
        {screen === 2 && (
          <>
            {live && (
              <section>
                <div className="heading">
                  <h2>
                    {live.kind} · {short(live.id)}
                  </h2>
                  <Status value={live.state} />
                </div>
                <p>
                  {live.phase} {live.error_code || ""}
                </p>
                <Stats
                  items={Object.entries(
                    live.live ||
                      (live.counters ? JSON.parse(live.counters) : {}),
                  ).map(([k, v]) => [
                    (
                      {
                        read: "Octeți citiți",
                        newBlocks: "Blocuri noi",
                        reused: "Octeți reutilizați",
                        files: "Fișiere",
                        excluded: "Excluse",
                      } as Record<string, string>
                    )[k] || k,
                    String(v),
                  ])}
                />
                {watch === live.id && (
                  <button
                    className="secondary"
                    onClick={() =>
                      act(async () => {
                        await api("jobs/" + watch + "/cancel", "POST");
                      })
                    }
                  >
                    Anulează operația
                  </button>
                )}
              </section>
            )}
            <section>
              <h2>Istoric operații</h2>
              {history(hist)}
            </section>
          </>
        )}
        {screen === 3 && (
          <>
            <section>
              <h2>Explorează versiunile</h2>
              {selectSnap()}
              {snapCursor && (
                <button
                  className="secondary"
                  onClick={() =>
                    act(async () => {
                      const r = await api(
                        "snapshots?cursor=" + encodeURIComponent(snapCursor),
                      );
                      setSnaps([...snaps, ...r.items]);
                      setSnapCursor(r.next || "");
                    })
                  }
                >
                  Mai multe versiuni
                </button>
              )}
              {sid && (
                <>
                  <p>
                    {snaps.find((s) => s.id === sid)?.completeness} ·{" "}
                    {snaps.find((s) => s.id === sid)?.health}
                  </p>
                  <Field label="Prefix cale">
                    <input
                      value={prefix}
                      onChange={(e) => setPrefix(e.target.value)}
                    />
                  </Field>
                  <div className="actions">
                    <button onClick={() => act(() => browse())}>
                      Arată fișierele
                    </button>
                    <button
                      className="secondary"
                      onClick={() =>
                        act(async () => {
                          await api("snapshots/" + sid, "PATCH", {
                            pinned: !snaps.find((s) => s.id === sid)?.pinned,
                          });
                          await refresh();
                        })
                      }
                    >
                      {snaps.find((s) => s.id === sid)?.pinned
                        ? "Elimină protecția"
                        : "Protejează versiunea"}
                    </button>
                    {snaps.some(
                      (s) =>
                        s.id === sid &&
                        s.completeness === "PARTIAL" &&
                        !s.pinned,
                    ) && (
                      <button
                        className="secondary"
                        onClick={() =>
                          act(async () => {
                            const approval = await api(
                              "retention/preview",
                              "POST",
                              { snapshotId: sid },
                            );
                            setMaintenance({
                              ...approval,
                              endpoint: "retention",
                            });
                            setScreen(5);
                          })
                        }
                      >
                        Previzualizează mutarea în coș
                      </button>
                    )}
                  </div>
                </>
              )}
              {issues.map((e, i) => (
                <p key={i} className="alert">
                  {e.relativePath} · {e.reasonCode}
                </p>
              ))}
              {entries.map((e) => (
                <label
                  className="file"
                  style={{
                    paddingLeft:
                      Math.min(8, e.relativePath.split("/").length - 1) * 16,
                  }}
                  key={e.relativePath}
                >
                  <input
                    type="checkbox"
                    checked={selection.includes(e.relativePath)}
                    onChange={(ev) =>
                      setSelection(
                        ev.target.checked
                          ? [...selection, e.relativePath]
                          : selection.filter((x) => x !== e.relativePath),
                      )
                    }
                  />
                  <span>
                    {e.kind === "DIR" ? "▸ " : ""}
                    {e.relativePath}
                  </span>
                  <small>
                    {e.kind === "DIR" ? "Director" : bytes(e.sizeBytes)}
                  </small>
                </label>
              ))}
              {cursor && (
                <button
                  className="secondary"
                  onClick={() => act(() => browse(cursor))}
                >
                  Mai multe fișiere
                </button>
              )}
              {sid && (
                <button className="secondary" onClick={() => setScreen(4)}>
                  Restaurează {selection.length ? "selecția" : "versiunea"}
                </button>
              )}
            </section>
            <section>
              <h2>Compară două snapshoturi</h2>
              <Field label="A doua versiune">
                <select
                  value={second}
                  onChange={(e) => {
                    setSecond(e.target.value);
                    setChanges([]);
                    setDiffCursor("");
                  }}
                >
                  <option value="">Selectează</option>
                  {snaps
                    .filter((s) => s.id !== sid)
                    .map((s) => (
                      <option key={s.id} value={s.id}>
                        {s.label} · {time(s.created_at)} · {short(s.id)}
                      </option>
                    ))}
                </select>
              </Field>
              <button
                disabled={!second || !sid}
                onClick={() => act(() => compare())}
              >
                Compară
              </button>
              {changes.map((c) => (
                <div className="row" key={c.path}>
                  <span>{c.path}</span>
                  <Status value={c.change} />
                </div>
              ))}
              {diffCursor && (
                <button onClick={() => act(() => compare(diffCursor))}>
                  Continuă comparația
                </button>
              )}
            </section>
          </>
        )}
        {screen === 4 && (
          <section>
            <h2>Restaurare verificată</h2>
            {selectSnap()}
            <p>
              {selection.length
                ? selection.join(", ")
                : "Toate fișierele și directoarele din snapshot."}
            </p>
            <Field label="Director destinație nou">
              <input value={dest} onChange={(e) => setDest(e.target.value)} />
            </Field>
            <button
              disabled={!sid || !dest || wait}
              onClick={() =>
                act(async () =>
                  setPreview(
                    await api("restores/preview", "POST", {
                      snapshotId: sid,
                      destination: dest,
                      paths: selection,
                    }),
                  ),
                )
              }
            >
              Previzualizează restaurarea
            </button>
            {preview && (
              <div className="confirm">
                <p>
                  {preview.fileCount} fișiere · {preview.directoryCount}{" "}
                  directoare · {bytes(preview.logicalBytes)}
                </p>
                <button
                  disabled={wait}
                  onClick={() =>
                    act(() =>
                      launched(
                        api("restores", "POST", {
                          snapshotId: sid,
                          destination: dest,
                          paths: selection,
                        }),
                      ),
                    )
                  }
                >
                  Confirmă restaurarea
                </button>
              </div>
            )}
          </section>
        )}
        {screen === 5 && (
          <>
            <section>
              <h2>Integritatea depozitului</h2>
              <p>
                Autentifică blocurile și recalculează hashurile fișierelor din
                toate versiunile active.
              </p>
              <button
                disabled={wait}
                onClick={() =>
                  act(() => launched(api("verifications", "POST", {})))
                }
              >
                Verifică depozitul
              </button>
            </section>
            <section>
              <h2>Retenție și curățare</h2>
              <Field label="Plan de retenție">
                <select
                  value={planId}
                  onChange={(e) => setPlanId(e.target.value)}
                >
                  {plans.map((p) => (
                    <option key={p.id} value={p.id}>
                      {p.label}
                    </option>
                  ))}
                </select>
              </Field>
              <div className="actions">
                {[
                  ["retention", "Previzualizează expirarea"],
                  ["gc", "Previzualizează curățarea"],
                ].map(([k, t]) => (
                  <button
                    className="secondary"
                    key={k}
                    disabled={wait || (k === "retention" && !planId)}
                    onClick={() =>
                      act(async () =>
                        setMaintenance({
                          ...(await api(k + "/preview", "POST", { planId })),
                          endpoint: k,
                        }),
                      )
                    }
                  >
                    {t}
                  </button>
                ))}
              </div>
              {maintenance && (
                <div className="confirm">
                  <strong>
                    {maintenance.preview.candidates.length} obiecte ·{" "}
                    {bytes(maintenance.preview.bytes)}
                  </strong>
                  <p>
                    {maintenance.endpoint === "gc"
                      ? "Blocuri fără referințe în versiunile active."
                      : maintenance.preview.kind === "FORGET_PARTIAL"
                        ? "Versiunea parțială selectată va fi mutată în coș."
                        : "Versiuni complete neprotejate, în afara perioadei de retenție."}
                  </p>
                  <pre>{maintenance.preview.candidates.join("\n")}</pre>
                  {maintenance.preview.trashAffected.length > 0 && (
                    <p>
                      Versiuni din coș care vor deveni nerecuperabile:{" "}
                      {maintenance.preview.trashAffected.join(", ")}
                    </p>
                  )}
                  <button
                    disabled={wait || !maintenance.preview.candidates.length}
                    onClick={() =>
                      act(async () => {
                        await api(maintenance.endpoint + "/apply", "POST", {
                          token: maintenance.token,
                        });
                        setMaintenance(null);
                        await refresh();
                        setNotice("Operație finalizată.");
                      })
                    }
                  >
                    Confirmă operația
                  </button>
                </div>
              )}
            </section>
            <section>
              <h2>Versiuni în coș</h2>
              {trash.length ? (
                trash.map((n) => (
                  <div key={n} className="row">
                    {short(n)}
                    <button
                      className="secondary"
                      onClick={() =>
                        act(async () => {
                          await api(
                            "trash/" + n.slice(0, 36) + "/recover",
                            "POST",
                          );
                          await refresh();
                        })
                      }
                    >
                      Recuperează versiunea
                    </button>
                  </div>
                ))
              ) : (
                <Empty>Coșul este gol.</Empty>
              )}
            </section>
          </>
        )}
        {screen === 6 && (
          <>
            <section>
              <div className="heading">
                <h2>Resurse</h2>
                <button
                  className="secondary"
                  onClick={() =>
                    act(async () => {
                      await api("vault/lock", "POST");
                      await api("logout", "POST");
                      window.location.reload();
                    })
                  }
                >
                  Închide sesiunea
                </button>
              </div>
              <Field label="Fișiere procesate în paralel">
                <select
                  value={workers}
                  onChange={(e) => setWorkers(+e.target.value)}
                >
                  {[1, 2, 3, 4].map((n) => (
                    <option key={n}>{n}</option>
                  ))}
                </select>
              </Field>
              <button
                onClick={() =>
                  act(async () => {
                    await api("settings", "POST", { workers });
                    setNotice("Setări salvate.");
                  })
                }
              >
                Salvează limitele
              </button>
            </section>
            <section>
              <div className="heading">
                <h2>Jurnal de audit</h2>
                <button
                  className="secondary"
                  onClick={() => {
                    const u = URL.createObjectURL(
                      new Blob([JSON.stringify(audit, null, 2)], {
                        type: "application/json",
                      }),
                    );
                    const a = document.createElement("a");
                    a.href = u;
                    a.download = "audit.json";
                    a.click();
                    setTimeout(() => URL.revokeObjectURL(u), 1000);
                  }}
                >
                  Exportă JSON
                </button>
              </div>
              {audit.map((a) => (
                <div className="row" key={a.id}>
                  <strong>{a.action}</strong>
                  <small>{time(a.created_at)}</small>
                </div>
              ))}
            </section>
          </>
        )}
      </main>
    </div>
  );
}
