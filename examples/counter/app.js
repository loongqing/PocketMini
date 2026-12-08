// 后端层：状态存在手机文件里（storage 模块 -> 宿主沙箱目录）。
// 注意：mini.on(type, fn) 的回调参数是「data」，完整消息（含 type）是第二个参数。
var storage = require("storage");
var n = parseInt(storage.get("count", "0"), 10);
if (isNaN(n)) n = 0;

function save() {
  storage.set("count", String(n));
}

function push() {
  mini.send("state", {
    count: n,
    at: new Date().toLocaleTimeString("zh-CN")
  });
}

mini.on("inc", function (d) {
  n += Number((d && d.by) || 1);
  save();
  push();
});

mini.on("reset", function () {
  n = 0;
  save();
  push();
});

mini.on("sync", function () {
  push();
});

console.log("counter 后端已启动，当前计数=" + n);
