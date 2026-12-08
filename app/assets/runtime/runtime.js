(function () {
  var N = window.MiniRuntime;
  var appId = N ? N.appId() : "";
  var handlers = { "message": [] };
  var booted = false;

  function str(x) {
    if (typeof x === "string") return x;
    if (x instanceof Error) return x.stack || x.message || String(x);
    try { return JSON.stringify(x); } catch (e) { return String(x); }
  }

  function log(level, msg) {
    if (N) N.log(level, str(msg));
  }

  var console = {
    log: function () { log("INFO", Array.prototype.join.call(arguments, " ")); },
    info: function () { log("INFO", Array.prototype.join.call(arguments, " ")); },
    warn: function () { log("WARN", Array.prototype.join.call(arguments, " ")); },
    error: function () { log("ERROR", Array.prototype.join.call(arguments, " ")); }
  };

  // ---------- 内置模块 ----------
  function fail(p, m) { throw new Error(p + ": " + m); }

  var fs = {
    readFile: function (p) {
      var s = N.read(p);
      if (s === null) fail("readFile", p + " 不存在");
      return s;
    },
    readText: function (p) { return fs.readFile(p); },
    writeFile: function (p, d) {
      if (!N.write(p, String(d))) fail("writeFile", p);
      return true;
    },
    exists: function (p) { return !!N.exists(p); },
    readdir: function (p) { return JSON.parse(N.list(p) || "[]"); },
    readBase64: function (p) {
      var s = N.readBase64(p);
      if (s === null) fail("readBase64", p);
      return s;
    },
    writeBase64: function (p, b64) {
      if (!N.writeBase64(p, String(b64))) fail("writeBase64", p);
      return true;
    },
    stat: function (p) { var s = N.stat(p); return s ? JSON.parse(s) : null; },
    mkdir: function (p) { return !!N.mkdir(p); },
    rename: function (from, to) { return !!N.rename(from, to); },
    copy: function (from, to) { return !!N.copy(from, to); },
    append: function (p, d) { return !!N.append(p, String(d)); },
    unlink: function (p) { return !!N.remove(p); },
    rm: function (p) { return !!N.remove(p); }
  };

  var storage = {
    get: function (k, def) {
      var v = N ? N.read(".data/" + k) : null;
      return v === null || v === undefined ? (def === undefined ? null : def) : v;
    },
    set: function (k, v) { if (N) N.write(".data/" + k, String(v)); return v; },
    del: function (k) { if (N) N.remove(".data/" + k); }
  };

  var seq = 0;
  var pending = {};

  function httpFetch(url, opts) {
    opts = opts || {};
    return new Promise(function (resolve, reject) {
      var id = "h" + (++seq);
      pending[id] = { resolve: resolve, reject: reject };
      try {
        N.http(id, String(url), (opts.method || "GET").toUpperCase(),
          JSON.stringify(opts.headers || {}), opts.body == null ? "" : String(opts.body));
      } catch (e) {
        delete pending[id];
        reject(e);
      }
    });
  }

  window.__httpCb = function (id, status, headers, body) {
    var p = pending[id];
    if (!p) return;
    delete pending[id];
    if (status === 0) return p.reject(new Error(body || "网络错误"));
    p.resolve({
      status: status,
      ok: status >= 200 && status < 300,
      headers: headers || {},
      text: body,
      json: function () { return JSON.parse(body); }
    });
  };

  var builtins = {
    fs: fs,
    storage: storage,
    http: { fetch: httpFetch },
    path: {
      join: function () {
        return Array.prototype.slice.call(arguments).join("/").replace(/\/+/g, "/");
      }
    }
  };

  function require(name) {
    if (builtins[name]) return builtins[name];
    var src = N.read("lib/" + name + ".js") || N.read(name + ".js");
    if (src === null) fail("require", "找不到模块 " + name);
    var mod = { exports: {} };
    var fn = new Function("module", "exports", "require", "console", src + "\n//# sourceURL=" + name + ".js");
    fn(mod, mod.exports, require, console);
    return mod.exports;
  }

  // ---------- 小程序 API（后端侧） ----------
  var mini = {
    id: appId,
    manifest: (function () {
      try { return JSON.parse(N.read("mini.json") || "{}"); } catch (e) { return {}; }
    })(),
    log: function () { console.log.apply(console, arguments); },
    onMessage: function (fn) { handlers.message.push(fn); },
    on: function (type, fn) {
      (handlers[type] = handlers[type] || []).push(fn);
    },
    send: function (type, data) {
      if (!N) return;
      N.send(JSON.stringify({ type: type, data: data === undefined ? null : data }));
    },
    fetch: httpFetch,
    storage: storage,
    ready: function () { if (N) N.booted(); }
  };

  // ---------- 系统能力（传感器 / 相机 / 文件 / 通知 / 存储 / 上传）----------
  var sysSeq = 0, sysMap = {};

  window.__sysCb = function (id, ok, payload) {
    var p = sysMap[id];
    if (!p) return;
    var data;
    try { data = JSON.parse(payload || "{}"); } catch (e) { data = {}; }
    if (p.stream) {
      if (ok) { try { p.stream(data); } catch (e) { log("ERROR", e); } }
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
  mini.camera = { take: function () { return sysCall("camera.take", {}); } };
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
  window.require = require;
  window.console = console;

  function dispatch(json) {
    var msg;
    try { msg = JSON.parse(json); } catch (e) { return; }
    var list = (handlers[msg.type] || []).slice();
    if (handlers.message) list = list.concat(handlers.message);
    if (handlers["*"]) list = list.concat(handlers["*"]);
    for (var i = 0; i < list.length; i++) {
      try { list[i](msg.data, msg); } catch (e) { log("ERROR", e); }
    }
  }

  window.__miniMsg = dispatch;

  window.__rtBoot = function () {
    if (booted) return;
    booted = true;
    var src;
    try {
      src = N.read("app.js") || N.read("main.js");
    } catch (e) {
      src = null;
    }
    if (src === null || src === undefined) {
      N.fail("小程序缺少 app.js");
      return;
    }
    try {
      var wrap = new Function(
        "module", "exports", "require", "console", "mini", "setTimeout", "setInterval",
        "clearTimeout", "clearInterval", "fetch",
        src + "\n//# sourceURL=app.js");
      var mod = { exports: {} };
      wrap(mod, mod.exports, require, console, mini,
        window.setTimeout.bind(window), window.setInterval.bind(window),
        window.clearTimeout.bind(window), window.clearInterval.bind(window), httpFetch);
      var entry = mod.exports && (mod.exports.onLaunch || mod.exports.default);
      if (typeof entry === "function") {
        entry.call(mod.exports, { id: appId, manifest: mini.manifest });
      }
      log("INFO", "app.js 启动完成");
      N.booted();
    } catch (e) {
      log("ERROR", "app.js 出错: " + (e && e.stack ? e.stack : e));
      N.fail(String((e && e.message) || e));
    }
  };
})();
