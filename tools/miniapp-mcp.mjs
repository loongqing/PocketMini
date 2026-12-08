#!/usr/bin/env node
/**
 * 把手机宿主上的 MCP 服务桥接成 stdio MCP 服务器，
 * 这样 Claude Desktop / Codex / 其它 agent 可以直接把手机当工具用。
 *
 *   node tools/miniapp-mcp.mjs --host 192.168.1.5
 *
 * Claude Desktop 配置示例：
 *   "pocketmini": {
 *     "command": "node",
 *     "args": ["/绝对路径/tools/miniapp-mcp.mjs", "--host", "192.168.1.5"]
 *   }
 */
import readline from "node:readline";

const argv = process.argv.slice(2);
const flag = (name, def) => {
  const i = argv.indexOf("--" + name);
  return i >= 0 && argv[i + 1] ? argv[i + 1] : def;
};
const host = flag("host", process.env.POCKETMINI_HOST || "127.0.0.1");
const port = flag("port", process.env.POCKETMINI_PORT || "8790");
const url = `http://${host}:${port}/mcp`;

function send(obj) {
  process.stdout.write(JSON.stringify(obj) + "\n");
}

async function forward(msg) {
  const res = await fetch(url, {
    method: "POST",
    headers: { "content-type": "application/json", accept: "application/json" },
    body: JSON.stringify(msg),
    signal: AbortSignal.timeout(120000),
  });
  if (res.status === 202) return null;
  const text = await res.text();
  if (!text.trim()) return null;
  return JSON.parse(text);
}

const rl = readline.createInterface({ input: process.stdin, terminal: false });
rl.on("line", async (line) => {
  const raw = line.trim();
  if (!raw) return;
  let msg;
  try {
    msg = JSON.parse(raw);
  } catch {
    send({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "parse error" } });
    return;
  }
  try {
    const out = await forward(msg);
    if (out) send(out);
  } catch (e) {
    if (msg && msg.id !== undefined && msg.id !== null) {
      send({
        jsonrpc: "2.0",
        id: msg.id,
        error: { code: -32603, message: `连不上手机 ${url}：${e.message}` },
      });
    }
  }
});

rl.on("close", () => process.exit(0));
