(function () {
  var $ = function (s) { return document.querySelector(s); };
  var grid = $("#grid"), empty = $("#empty"), overlay = $("#overlay");
  var sheetWrap = $("#sheetWrap");
  var state = { apps: [], status: {}, pending: null, detail: null, deleteArm: false };
  var poll = null;

  function esc(s) {
    return String(s == null ? "" : s).replace(/[&<>"']/g, function (c) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
    });
  }

  function initial(name) {
    var t = String(name || "?").trim();
    return t ? t.slice(0, 1).toUpperCase() : "?";
  }

  function tileHtml(a, i) {
    var icon = a.icon
      ? '<img src="' + esc(a.icon) + '" alt="">'
      : '<span class="ph">' + esc(initial(a.name)) + "</span>";
    var no = ("0" + (i + 1)).slice(-2);
    return '<button class="tile" data-id="' + esc(a.id) + '">' +
      '<span class="idx">' + no + "</span>" +
      '<div class="ico">' + icon + "</div>" +
      '<div class="nm">' + esc(a.name) + "</div>" +
      '<div class="ver">v' + esc(a.version || "1.0.0") + "</div>" +
      "</button>";
  }

  var firstPaint = true;

  function render() {
    grid.innerHTML = state.apps.map(tileHtml).join("");
    if (firstPaint) {
      firstPaint = false;
      setTimeout(function () { grid.classList.add("settled"); }, 1000);
    } else {
      grid.classList.add("settled");
    }
    var none = state.apps.length === 0;
    empty.hidden = !none;
    grid.hidden = none;
    var count = $("#secCount");
    if (count) count.textContent = ("0" + state.apps.length).slice(-2);
  }

  function loadApps() {
    try {
      state.apps = JSON.parse(MiniHost.apps() || "[]");
    } catch (e) {
      state.apps = [];
    }
    render();
  }

  function loadStatus() {
    try {
      state.status = JSON.parse(MiniHost.status() || "{}");
    } catch (e) {
      state.status = {};
    }
    var s = state.status;
    var pill = $("#status");
    var addr = $("#footAddr");
    if (s.port) {
      $("#statusText").textContent = (s.ip || "127.0.0.1") + ":" + s.port;
      if (addr) addr.textContent = "http://" + (s.ip || "127.0.0.1") + ":" + s.port + "/mcp";
      pill.classList.add("ok");
      $("#hint").textContent = "推送：miniapp-cli deploy <目录> --host " + (s.ip || "127.0.0.1");
      if (poll) { clearInterval(poll); poll = null; }
    } else {
      $("#statusText").textContent = "服务启动中…";
      if (addr) addr.textContent = "—";
    }
  }

  function findApp(id) {
    for (var i = 0; i < state.apps.length; i++) if (state.apps[i].id === id) return state.apps[i];
    return null;
  }

  function iconHtml(app, cls) {
    return app && app.icon
      ? '<img src="' + esc(app.icon) + '" alt="">'
      : '<span class="ph">' + esc(initial(app && app.name)) + "</span>";
  }

  function openOverlay(id) {
    closeSheet();
    var app = findApp(id) || { name: id, icon: "" };
    state.pending = id;
    $("#ovName").textContent = app.name;
    $("#ovIco").innerHTML = iconHtml(app);
    $(".bar").classList.remove("bad");
    setProgress(3, "准备中…");
    overlay.hidden = false;
    overlay.classList.remove("show");
    requestAnimationFrame(function () { overlay.classList.add("show"); });
  }

  function setProgress(v, stage) {
    var pct = Math.max(0, Math.min(100, v || 0));
    $("#ovBar").style.width = Math.max(2, pct) + "%";
    var pctEl = $("#ovPct");
    if (pctEl) pctEl.textContent = Math.round(pct) + "%";
    if (stage) $("#ovStage").textContent = stage;
  }

  function hideOverlay() {
    state.pending = null;
    overlay.classList.remove("show");
    setTimeout(function () { overlay.hidden = true; }, 220);
  }

  function showError(msg) {
    $("#ovStage").textContent = msg || "启动失败";
    $(".bar").classList.add("bad");
    setProgress(100, msg || "启动失败");
    setTimeout(function () { $(".bar").classList.remove("bad"); }, 1800);
  }

  // 原生事件
  window.__hostEvent = function (raw) {
    var ev;
    try { ev = JSON.parse(raw); } catch (e) { return; }
    switch (ev.type) {
      case "server":
        state.status.port = ev.port;
        state.status.ip = ev.ip;
        loadStatus();
        break;
      case "serverError":
        $("#statusText").textContent = "服务未启动";
        break;
      case "apps":
        loadApps();
        break;
      case "launch":
        openOverlay(ev.id);
        break;
      case "progress":
        setProgress(ev.value, ev.stage);
        break;
      case "opened":
        setProgress(100, "已就绪");
        setTimeout(hideOverlay, 240);
        loadApps();
        break;
      case "closed":
        hideOverlay();
        loadApps();
        break;
      case "error":
        showError(ev.message);
        break;
    }
  };

  // 点击 / 长按
  // Android WebView 里长按会先触发 contextmenu，有时还会顺手发 pointercancel，
  // 所以两个入口都接：定时器（480ms）+ contextmenu 兜底，pointerleave 不再取消。
  var pressTimer = null, longFired = false, startX = 0, startY = 0, pressEl = null;

  function beginPress(t, x, y) {
    clearTimeout(pressTimer);
    longFired = false;
    pressEl = t;
    startX = x;
    startY = y;
    t.classList.add("pressing");
    var id = t.dataset.id;
    pressTimer = setTimeout(function () {
      longFired = true;
      t.classList.remove("pressing");
      try { if (navigator.vibrate) navigator.vibrate(12); } catch (e) {}
      showDetail(id);
    }, 480);
  }

  function endPress() {
    clearTimeout(pressTimer);
    if (pressEl) pressEl.classList.remove("pressing");
    pressEl = null;
  }

  grid.addEventListener("pointerdown", function (e) {
    if (e.button !== undefined && e.button !== 0) return;
    var t = e.target.closest(".tile");
    if (!t) return;
    beginPress(t, e.clientX, e.clientY);
  });
  grid.addEventListener("pointermove", function (e) {
    if (!pressEl) return;
    if (Math.abs(e.clientX - startX) > 18 || Math.abs(e.clientY - startY) > 18) endPress();
  });
  ["pointerup", "pointercancel"].forEach(function (name) {
    grid.addEventListener(name, endPress);
  });
  grid.addEventListener("contextmenu", function (e) {
    var t = e.target.closest(".tile");
    e.preventDefault();
    if (!t) return;
    longFired = true;
    endPress();
    showDetail(t.dataset.id);
  });
  grid.addEventListener("click", function (e) {
    var t = e.target.closest(".tile");
    if (!t) return;
    if (longFired) { longFired = false; return; }
    if (state.pending) return;
    MiniHost.launch(t.dataset.id);
  });

  // 详情 / 管理
  function fmtSize(n) {
    if (!n) return "0 B";
    if (n < 1024) return n + " B";
    if (n < 1048576) return (n / 1024).toFixed(1) + " KB";
    return (n / 1048576).toFixed(2) + " MB";
  }

  function showDetail(id) {
    var app = findApp(id);
    if (!app) return;
    var s = {};
    try { s = JSON.parse(MiniHost.stats(id) || "{}"); } catch (e) { s = {}; }
    state.detail = id;
    state.deleteArm = false;
    $("#dName").textContent = app.name;
    $("#dMeta").textContent = "v" + (app.version || "1.0.0") + " · " + fmtSize(s.bytes || 0) +
      " · " + (s.files || 0) + " 个文件";
    $("#dDesc").textContent = (app.description ? app.description + "\n" : "") + "id: " + app.id;
    $("#dIco").innerHTML = iconHtml(app);
    var del = $("#dDelete");
    del.textContent = "删除";
    del.classList.remove("armed");
    sheetWrap.hidden = false;
  }

  function closeSheet() {
    state.detail = null;
    state.deleteArm = false;
    sheetWrap.hidden = true;
  }

  $("#dOpen").addEventListener("click", function () {
    var id = state.detail;
    closeSheet();
    if (id) MiniHost.launch(id);
  });
  $("#dExport").addEventListener("click", function () {
    var id = state.detail;
    closeSheet();
    if (id) MiniHost.exportApp(id);
  });
  $("#dDelete").addEventListener("click", function () {
    var id = state.detail;
    if (!id) return;
    var btn = $("#dDelete");
    if (!state.deleteArm) {
      state.deleteArm = true;
      btn.textContent = "确认删除";
      btn.classList.add("armed");
      setTimeout(function () {
        if (state.detail === id) {
          btn.textContent = "删除";
          btn.classList.remove("armed");
          state.deleteArm = false;
        }
      }, 3000);
      return;
    }
    closeSheet();
    MiniHost.remove(id);
    setTimeout(loadApps, 150);
  });
  $("#dClose").addEventListener("click", closeSheet);
  sheetWrap.addEventListener("click", function (e) {
    if (e.target === sheetWrap) closeSheet();
  });

  // 其他交互
  $("#ovBack").addEventListener("click", function () {
    hideOverlay();
    MiniHost.close();
  });
  $("#import").addEventListener("click", function () {
    MiniHost.importApp();
  });
  $("#refresh").addEventListener("click", function () {
    loadApps();
    loadStatus();
  });
  $("#status").addEventListener("click", function () {
    if (state.status.port) {
      MiniHost.copy("http://" + (state.status.ip || "127.0.0.1") + ":" + state.status.port + "/mcp");
    }
  });

  document.addEventListener("visibilitychange", function () {
    if (!document.hidden) loadApps();
  });

  loadApps();
  loadStatus();
  poll = setInterval(function () {
    if (state.status.port) return;
    loadStatus();
  }, 1200);
})();
