#!/usr/bin/env node
/**
 * PocketMini CLI —— 从电脑向手机推送 / 启动小程序。
 *
 *   node tools/miniapp-cli.mjs list   --host 192.168.1.5
 *   node tools/miniapp-cli.mjs deploy ./examples/hello --host 192.168.1.5
 *   node tools/miniapp-cli.mjs launch hello --host 192.168.1.5
 *   node tools/miniapp-cli.mjs logs   --host 192.168.1.5 --limit 30
 *   node tools/miniapp-cli.mjs shot   --host 192.168.1.5 -o screen.png
 */
import { readdir, readFile, stat, writeFile } from "node:fs/promises";
import path from "node:path";

const argv = process.argv.slice(2);
const cmd = (argv[0] || "help").toLowerCase();
const flag = (name, def) => {
  const i = argv.indexOf("--" + name);
  return i >= 0 && argv[i + 1] && !argv[i + 1].startsWith("--") ? argv[i + 1] : def;
};

const host = flag("host", process.env.POCKETMINI_HOST || "127.0.0.1");
const port = flag("port", process.env.POCKETMINI_PORT || "8790");
const base = `http://${host}:${port}`;
const SKIP = new Set(["node_modules", ".git", ".DS_Store", "build", "__pycache__"]);

async function collect(dir, rel = "") {
  const out = {};
  for (const name of await readdir(path.join(dir, rel))) {
    if (SKIP.has(name)) continue;
    const relPath = rel ? `${rel}/${name}` : name;
    const full = path.join(dir, relPath);
    const st = await stat(full);
    if (st.isDirectory()) Object.assign(out, await collect(dir, relPath));
    else out[relPath] = (await readFile(full)).toString("base64");
  }
  return out;
}

async function request(pathname, init) {
  let res;
  try {
    res = await fetch(base + pathname, init);
  } catch (e) {
    throw new Error(
      `连不上 ${base}\n  · 手机和电脑要在同一个 WiFi\n  · 地址看 App 右上角的胶囊（可点一下复制）\n  · 也可以 --host 手动指定\n  (${e.message})`
    );
  }
  const text = await res.text();
  let data;
  try {
    data = JSON.parse(text);
  } catch {
    data = text;
  }
  if (!res.ok) throw new Error((data && data.error) || `HTTP ${res.status}`);
  return data;
}

const post = (p, body) =>
  request(p, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(body || {}),
  });

async function status() {
  const s = await request("/api/status");
  console.log(`PocketMini ${s.version}  ·  http://${s.ip}:${s.port}`);
  console.log(`小程序 ${s.apps} 个  ·  当前运行：${s.running || "无"}`);
  console.log(`MCP：http://${s.ip}:${s.port}/mcp`);
}

async function list() {
  const { apps } = await request("/api/apps");
  if (!apps || !apps.length) {
    console.log("手机上还没有小程序。");
    return;
  }
  for (const a of apps) {
    console.log(`  ${String(a.id).padEnd(18)} v${String(a.version).padEnd(9)} ${a.name}`);
  }
}

async function deploy(dir) {
  const abs = path.resolve(dir || ".");
  let manifestRaw = null;
  try {
    manifestRaw = await readFile(path.join(abs, "mini.json"), "utf8");
  } catch {
    throw new Error(`${abs} 里没有 mini.json`);
  }
  const manifest = JSON.parse(manifestRaw);
  const files = await collect(abs);
  const id = manifest.id || path.basename(abs);
  const t0 = Date.now();
  const res = await post("/api/apps", { id, manifest, files, encoding: "base64" });
  const ms = Date.now() - t0;
  console.log(`✓ 已推送「${res.name}」(${res.id}) v${res.version}`);
  console.log(`  ${res.files} 个文件 / ${(res.bytes / 1024).toFixed(1)} KB / ${ms} ms`);
  console.log(`  启动：node tools/miniapp-cli.mjs launch ${res.id} --host ${host}`);
}

async function exportApp(id) {
  if (!id) throw new Error("用法：export <id> [-o out.pmpkg]");
  const res = await fetch(`${base}/api/apps/${encodeURIComponent(id)}/export`);
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const buf = Buffer.from(await res.arrayBuffer());
  const out = flag("out", flag("o", `${id}.pmpkg`));
  await writeFile(out, buf);
  console.log(`✓ 已导出 ${out}（${(buf.length / 1024).toFixed(1)} KB）`);
}

async function importApp(file) {
  if (!file) throw new Error("用法：import <file.pmpkg>");
  const buf = await readFile(path.resolve(file));
  const res = await fetch(`${base}/api/apps/import`, {
    method: "POST",
    headers: { "content-type": "application/zip" },
    body: buf,
  });
  const text = await res.text();
  let data;
  try { data = JSON.parse(text); } catch { data = { error: text }; }
  if (!res.ok) throw new Error(data.error || `HTTP ${res.status}`);
  console.log(`✓ 已导入「${data.name}」(${data.id}) v${data.version}`);
}

async function launch(id) {
  if (!id) throw new Error("用法：launch <小程序 id>");
  const r = await post(`/api/apps/${encodeURIComponent(id)}/launch`);
  console.log(`✓ ${r.msg || "已发送启动指令"}：${id}`);
}

async function remove(id) {
  if (!id) throw new Error("用法：rm <小程序 id>");
  await request(`/api/apps/${encodeURIComponent(id)}`, { method: "DELETE" });
  console.log(`✓ 已删除 ${id}`);
}

async function logs() {
  const limit = flag("limit", "40");
  const { logs: items } = await request(`/api/logs?limit=${encodeURIComponent(limit)}`);
  if (!items || !items.length) {
    console.log("（暂无日志）");
    return;
  }
  for (const l of items) {
    console.log(`${l.time} [${l.app || "host"}] ${String(l.level).padEnd(5)} ${l.msg}`);
  }
}

async function shot() {
  const { png } = await request("/api/screenshot");
  const out = flag("out", flag("o", `shot-${Date.now()}.png`));
  await writeFile(out, Buffer.from(png, "base64"));
  console.log(`✓ 截图已保存：${path.resolve(out)}`);
}

function help() {
  console.log(`PocketMini CLI

  status                             查看宿主地址 / 运行状态
  list                               列出手机上的小程序
  deploy <目录>                       推送一个包含 mini.json 的小程序目录
  launch <id>                        在手机上打开小程序
  export <id> [-o out.pmpkg]         导出小程序包
  import <file.pmpkg>                导入小程序包（覆盖同 id）
  rm <id>                            删除小程序
  logs [--limit 40]                  读取手机端日志
  shot [-o out.png]                  截屏

  通用参数：--host <手机IP>  --port 8790（默认 127.0.0.1:8790）`);
}

try {
  switch (cmd) {
    case "status":
    case "info":
      await status();
      break;
    case "list":
    case "ls":
      await list();
      break;
    case "deploy":
    case "push":
      await deploy(argv[1] || ".");
      break;
    case "launch":
    case "open":
      await launch(argv[1]);
      break;
    case "export":
      await exportApp(argv[1]);
      break;
    case "import":
      await importApp(argv[1]);
      break;
    case "rm":
    case "remove":
      await remove(argv[1]);
      break;
    case "logs":
    case "log":
      await logs();
      break;
    case "shot":
    case "screenshot":
      await shot();
      break;
    default:
      help();
  }
} catch (e) {
  console.error("✗ " + (e && e.message ? e.message : e));
  process.exit(1);
}
