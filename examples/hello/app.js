// 后端层：跑在隐藏的 JS 运行时里（无 DOM，只有 mini / console / require）。
// 注意：mini.on(type, fn) 的回调参数是「data」，完整消息（含 type）是第二个参数。
var count = 0;
var startedAt = Date.now();

mini.on("ping", function (data) {
  count++;
  console.log("后端收到第 " + count + " 条消息: " + (data && data.text));
  mini.send("pong", {
    text: "收到「" + (data && data.text) + "」",
    count: count,
    uptime: Date.now() - startedAt
  });
});

mini.on("slow", function () {
  // 演示异步：1.2 秒后再回
  setTimeout(function () {
    mini.send("pong", { text: "慢消息回来了", count: count, uptime: Date.now() - startedAt });
  }, 1200);
});

console.log("hello 后端已启动，id=" + mini.id + "，入口=" + (mini.manifest.entry || "index.html"));
