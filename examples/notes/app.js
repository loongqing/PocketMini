// 后端层：SQLite + fs，全部落在自己的 apps/notes/ 里。
var fs = require("fs");
var db = mini.db.open("data/notes.db");

db.exec("CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created INTEGER NOT NULL)");
console.log("notes 启动，库=" + db.path + "，表=" + db.tables().join(","));

function rows() {
  return db.query("SELECT id, text, created FROM notes ORDER BY id DESC LIMIT 200");
}

function push() {
  mini.send("list", { rows: rows(), db: db.path });
}

mini.on("add", function (d) {
  var text = String((d && d.text) || "").trim();
  if (!text) return;
  db.exec("INSERT INTO notes(text, created) VALUES(?, ?)", [text, Date.now()]);
  push();
});

mini.on("del", function (d) {
  db.exec("DELETE FROM notes WHERE id = ?", [Number(d && d.id)]);
  push();
});

mini.on("list", push);

mini.on("export", function () {
  var list = rows();
  var text = list.map(function (r) { return "#" + r.id + "  " + r.text; }).join("\n");
  var ok = fs.writeFile("data/notes.txt", text || "(空)");
  mini.send("exported", {
    ok: ok,
    path: "data/notes.txt",
    bytes: text.length,
    size: fs.stat("data/notes.txt")
  });
});

push();
