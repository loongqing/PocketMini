#!/usr/bin/env node
/**
 * 启动台的回归测试：在 jsdom 里跑 launcher.js，验证
 *   长按（定时器 / contextmenu 两条路径）→ 详情面板
 *   短按 → 启动小程序
 *   详情面板 → 导出 / 两步删除 / 关闭
 *
 *   npm i && npm run test:shell
 *
 * 背景：0.4.0 曾经因为替换代码时误删了 showDetail，长按只在控制台报错、界面无反应。
 * 这个脚本就是防止同类问题再发生。
 */
import { JSDOM } from "jsdom";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const base = path.join(here, "..", "app", "assets", "shell");

const html = fs.readFileSync(path.join(base, "index.html"), "utf8");
const js = fs.readFileSync(path.join(base, "launcher.js"), "utf8");

const dom = new JSDOM(html, {
  runScripts: "outside-only",
  pretendToBeVisual: true,
  url: "file:///android_asset/shell/index.html",
});
const { window } = dom;
const doc = window.document;
const errors = [];
window.addEventListener("error", (e) => errors.push(String(e.error || e.message)));

const apps = [
  { id: "hello", name: "你好，小程序", version: "1.0.0", description: "示例", icon: "" },
  { id: "notes", name: "备忘录", version: "1.0.0", description: "", icon: "" },
];
const calls = {};
window.MiniHost = {
  apps: () => JSON.stringify(apps),
  status: () => JSON.stringify({ port: 8790, ip: "192.168.0.178" }),
  stats: () => JSON.stringify({ bytes: 1234, files: 5 }),
  launch: (id) => (calls.launch = id),
  close: () => {},
  remove: (id) => (calls.remove = id),
  exportApp: (id) => (calls.export = id),
  importApp: () => (calls.import = true),
  copy: () => {},
  toast: () => {},
  log: () => {},
};

window.eval(js);
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
await wait(30);

let failed = 0;
function check(name, ok, extra) {
  console.log(`${ok ? "✓" : "✗"} ${name}${extra ? "  " + extra : ""}`);
  if (!ok) failed++;
}
const tiles = doc.querySelectorAll(".tile");
const sheet = doc.getElementById("sheetWrap");
const nameEl = doc.getElementById("dName");

check("渲染出小程序卡片", tiles.length === apps.length, `${tiles.length} 个`);

// 1) 长按：定时器路径
tiles[0].dispatchEvent(new window.MouseEvent("pointerdown", { bubbles: true, clientX: 10, clientY: 10, button: 0 }));
await wait(600);
check("长按 480ms 打开详情", sheet.hidden === false && nameEl.textContent === "你好，小程序",
  nameEl.textContent + " / " + doc.getElementById("dMeta").textContent);

// 2) 长按：contextmenu 兜底
doc.getElementById("dClose").click();
tiles[1].dispatchEvent(new window.MouseEvent("contextmenu", { bubbles: true }));
check("contextmenu 打开详情", sheet.hidden === false && nameEl.textContent === "备忘录");

// 3) 短按仍然只是启动
doc.getElementById("dClose").click();
tiles[1].dispatchEvent(new window.MouseEvent("pointerdown", { bubbles: true, clientX: 10, clientY: 10, button: 0 }));
tiles[1].dispatchEvent(new window.MouseEvent("pointerup", { bubbles: true }));
tiles[1].click();
check("短按启动小程序", calls.launch === "notes" && sheet.hidden === true);

// 4) 导出
tiles[0].dispatchEvent(new window.MouseEvent("contextmenu", { bubbles: true }));
doc.getElementById("dExport").click();
check("详情里导出", calls.export === "hello" && sheet.hidden === true);

// 5) 两步删除
tiles[0].dispatchEvent(new window.MouseEvent("contextmenu", { bubbles: true }));
const del = doc.getElementById("dDelete");
del.click();
check("删除需要二次确认", calls.remove === undefined && del.textContent === "确认删除");
del.click();
check("二次确认后删除", calls.remove === "hello" && sheet.hidden === true);

check("没有未捕获异常", errors.length === 0, errors.join(" | "));

console.log(failed ? `\n${failed} 项失败` : "\n全部通过");
process.exit(failed ? 1 : 0);
