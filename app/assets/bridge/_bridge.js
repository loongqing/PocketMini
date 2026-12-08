/* 小程序界面层桥（宿主安装时会自动放进每个小程序目录）。
   用法：<script src="_bridge.js"></script> 然后 window.mini.* */
(function () {
  if (window.mini) return;
  var N = window.MiniNative;
  if (!N) return;

  var handlers = {};
  var manifest = {};
  try { manifest = JSON.parse(N.manifest() || "{}"); } catch (e) {}

  var mini = {
    id: N.id(),
    manifest: manifest,
    send: function (type, data) {
      N.send(JSON.stringify({ type: type, data: data === undefined ? null : data }));
    },
    on: function (type, fn) {
      (handlers[type] = handlers[type] || []).push(fn);
      return mini;
    },
    onMessage: function (fn) {
      (handlers["*"] = handlers["*"] || []).push(fn);
      return mini;
    },
    ready: function () { N.ready(); },
    close: function () { N.close(); },
    log: function () { N.log("INFO", Array.prototype.join.call(arguments, " ")); },
    toast: function (m) { N.toast(String(m)); },
    kv: {
      get: function (k, def) {
        var v = N.kvGet(String(k));
        return v === null || v === "" || v === undefined ? (def === undefined ? null : def) : v;
      },
      set: function (k, v) { N.kvSet(String(k), String(v)); return v; }
    }
  };

  window.__miniMsg = function (raw) {
    var msg;
    try { msg = JSON.parse(raw); } catch (e) { return; }
    var list = (handlers[msg.type] || []).slice();
    if (handlers["*"]) list = list.concat(handlers["*"]);
    for (var i = 0; i < list.length; i++) {
      try { list[i](msg.data, msg); } catch (e) { N.log("ERROR", String(e && e.stack || e)); }
    }
  };

  // ---------- 系统能力（传感器 / 相机 / 文件 / 通知 / 存储 / 上传）----------
  var sysSeq = 0, sysMap = {};

  window.__sysCb = function (id, ok, payload) {
    var p = sysMap[id];
    if (!p) return;
    var data;
    try { data = JSON.parse(payload || "{}"); } catch (e) { data = {}; }
    if (p.stream) {
      if (ok) { try { p.stream(data); } catch (e) { N.log("ERROR", String(e)); } }
      return;
    }
    delete sysMap[id];
    if (ok) p.resolve(data); else p.reject(new Error(data.error || "操作失败"));
  };

  function merge(a, b) {
    if (b) for (var k in b) if (Object.prototype.hasOwnProperty.call(b, k)) a[k] = b[k];
    return a;
  }

  function sysCall(kind, args) {
    return new Promise(function (resolve, reject) {
      var id = "s" + (++sysSeq);
      sysMap[id] = { resolve: resolve, reject: reject };
      N.sys(id, kind, JSON.stringify(args || {}));
    });
  }

  function sysWatch(kind, type, cb) {
    var id = "w" + (++sysSeq);
    sysMap[id] = { stream: cb };
    N.sys(id, kind, JSON.stringify({ type: type }));
    return {
      stop: function () {
        delete sysMap[id];
        N.sys(id, "sensors.stop", "{}");
      }
    };
  }

  mini.sensors = {
    list: function () { return sysCall("sensors.list", {}); },
    watch: function (type, cb) { return sysWatch("sensors.watch", type, cb); }
  };
  mini.camera = {
    take: function () { return sysCall("camera.take", {}); }
  };
  mini.file = {
    pick: function (opts) { return sysCall("file.pick", opts || {}); },
    save: function (opts) { return sysCall("file.save", opts || {}); },
    share: function (path, opts) { return sysCall("file.share", merge({ path: path }, opts)); },
    url: function (path) { return N.contentUri(String(path || "")); }
  };
  mini.notify = function (opts) { return sysCall("notify", opts || {}); };
  mini.storage = {
    status: function () { return sysCall("storage.status", {}); },
    request: function () { return sysCall("storage.request", {}); },
    list: function (dir) { return sysCall("storage.list", { path: dir }); },
    read: function (path) { return sysCall("storage.read", { path: path }); },
    write: function (path, data) { return sysCall("storage.write", merge({ path: path }, data)); },
    remove: function (path) { return sysCall("storage.delete", { path: path }); },
    mkdir: function (path) { return sysCall("storage.mkdir", { path: path }); }
  };
  mini.upload = function (url, opts) { return sysCall("net.upload", merge({ url: url }, opts)); };

  // ---------- SQLite（只能打开 apps/<id>/ 里的 db，句柄绑定小程序）----------
  function dbParse(s) {
    var r;
    try { r = JSON.parse(s || "{}"); } catch (e) { r = { ok: false, error: "原生返回解析失败" }; }
    if (!r.ok) throw new Error(r.error || "数据库操作失败");
    return r;
  }

  mini.db = {
    open: function (path, opts) {
      var h = dbParse(N.dbOpen(String(path || "data/app.db"), !!(opts && opts.readOnly)));
      return {
        id: h.id,
        path: h.path,
        version: h.version,
        query: function (sql, params) {
          return dbParse(N.dbQuery(h.id, String(sql), JSON.stringify(params || []))).rows;
        },
        exec: function (sql, params) {
          var r = dbParse(N.dbExec(h.id, String(sql), JSON.stringify(params || [])));
          return { changes: r.changes, lastId: r.lastId };
        },
        tables: function () { return dbParse(N.dbTables(h.id)).tables; },
        close: function () { N.dbClose(h.id); }
      };
    }
  };

  // ---------- 页面导航 ----------
  mini.navigate = function (path) { N.navigate(String(path)); };
  mini.back = function () { N.back(); };
  mini.canBack = function () { return !!N.canGoBack(); };
  mini.fullscreen = function (on) { N.setFullscreen(!!on); };

  mini.host = N.host ? N.host() : "";

  window.mini = mini;
})();
