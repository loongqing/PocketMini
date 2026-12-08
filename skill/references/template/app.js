// 后端层：没有 DOM，只有 mini / console / require / 定时器。
// 回调第一个参数是 data，完整消息是第二个参数。
mini.on("ping", function (data, msg) {
  console.log("后端收到 " + JSON.stringify(data) + "，类型=" + msg.type);
  mini.send("pong", {
    text: "收到「" + (data && data.text) + "」",
    at: new Date().toLocaleTimeString("zh-CN")
  });
});

console.log("模板后端已启动 id=" + mini.id);
