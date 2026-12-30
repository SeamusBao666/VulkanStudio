import {mkdir, writeFile} from "node:fs/promises";
import {pathToFileURL} from "node:url";
import {ORIGIN} from "./src/worker.js";
import {readBody} from "./src/schema.js";
import {sha256} from "./src/private.js";

const idPattern = /^VF-[0-9a-f]{24}$/;
export async function admin(args, bearer, request, save) {
  const [action, id, confirm] = args;
  const valid = (action === "list" && args.length === 1) ||
    (idPattern.test(id) && ((action === "get" && args.length === 2) ||
      (action === "delete" && args.length === 3 && confirm === id)));
  if (!valid || !/^[a-f0-9]{64}$/.test(bearer ?? "")) throw new Error();
  const res = await request(ORIGIN + "/v1/reports" + (id ? "/" + id : ""), {
    method: action === "delete" ? "DELETE" : "GET",
    headers: {Authorization: "Bearer " + bearer},
    redirect: "error", signal: AbortSignal.timeout(15000),
  });
  if (action === "delete" && res.status === 204) return "Deleted " + id;
  if (res.status !== 200 || !/^application\/json(?:;|$)/i.test(res.headers.get("content-type"))) throw new Error();
  const bytes = await readBody(res.body);
  if (action === "list") {
    const rows = JSON.parse(new TextDecoder().decode(bytes));
    return rows.map(row => {
      if (!idPattern.test(row.id) || ![0, 1].includes(row.sent) || !Number.isSafeInteger(row.expires)) throw new Error();
      return [row.id, row.sent ? "sent" : "pending", new Date(row.expires).toISOString()].join(" ");
    }).join("\n");
  }
  if (action !== "get" || !bytes.length || await sha256(bytes) !== res.headers.get("x-report-sha256")) throw new Error();
  await save(id + ".json", bytes);
  return "Saved " + id;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const bearer = process.env.FEEDBACK_ADMIN_BEARER;
    delete process.env.FEEDBACK_ADMIN_BEARER;
    const directory = new URL("./reports/", import.meta.url);
    console.log(await admin(process.argv.slice(2), bearer, fetch, async (name, bytes) => {
      await mkdir(directory, {mode: 0o700, recursive: true});
      await writeFile(new URL(name, directory), bytes, {mode: 0o600, flag: "wx"});
    }));
  } catch {
    console.error("Operation failed. Check access, ticket, status and existing output. Usage: list | get ID | delete ID ID");
    process.exitCode = 1;
  }
}
