// 系统能力演示的后端：只负责报个到，其余交互都在界面层。
// 后端也能用同一套 mini.sensors / mini.camera / mini.file / mini.notify / mini.storage / mini.upload。
console.log("system 后端已启动，host=" + mini.host);

mini.on("hi", function (d) {
  mini.send("hello", { text: "后端在，" + (d && d.text) });
});
