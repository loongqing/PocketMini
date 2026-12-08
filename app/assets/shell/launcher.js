(function () {
  var $ = function (s) { return document.querySelector(s); };
  var grid = $("#grid"), empty = $("#empty"), overlay = $("#overlay");
  var sheetWrap = $("#sheetWrap");
  var state = { apps: [], status: {}, pending: null, deleting: null };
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

  function tileHtml(a) {
    var icon = a.icon
      ? '<img src="' + esc(a.icon) + '" alt="">'
      : '<span class="ph">' + esc(initial(a.name)) + "</span>";
    return '<button class="tile" data-id="' + esc(a.id) + '">' +
      '<div class="ico">' + icon + "</div>" +
      '<div class="nm">' + esc(a.name) + "</div>" +
      '<div class="ver">v' + esc(a.version || "1.0.0") + "</div>" +
      "</button>";
  }

  function render() {
    grid.innerHTML = state.apps.map(tileHtml).join("");
    var none = state.apps.length === 0;
    empty.hidden = !none;
    grid.hidden = none;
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
    if (s.port) {
      $("#statusText").textContent = (s.ip || "127.0.0.1") + ":" + s.port;
      pill.classList.add("ok");
      $("#hint").textContent = "电脑推送：node tools/miniapp-cli.mjs deploy ./examples/hello --host " +
        (s.ip || "127.0.0.1");
      if (poll) { clearInterval(poll); poll = null; }
    } else {
      $("#statusText").textContent = "服务启动中…";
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
    $("#ovBar").style.width = Math.max(2, Math.min(100, v || 0)) + "%";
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
  var pressTimer = null, longFired = false, startX = 0, startY = 0;

  grid.addEventListener("pointerdown", function (e) {
    var t = e.target.closest(".tile");
    if (!t) return;
    startX = e.clientX; startY = e.clientY;
    longFired = false;
    var id = t.dataset.id;
    pressTimer = setTimeout(function () {
      longFired = true;
      askDelete(id);
    }, 560);
  });
  grid.addEventListener("pointermove", function (e) {
    if (Math.abs(e.clientX - startX) > 12 || Math.abs(e.clientY - startY) > 12) {
      clearTimeout(pressTimer);
    }
  });
  ["pointerup", "pointercancel", "pointerleave"].forEach(function (t) {
    grid.addEventListener(t, function () { clearTimeout(pressTimer); });
  });
  grid.addEventListener("click", function (e) {
    var t = e.target.closest(".tile");
    if (!t) return;
    if (longFired) { longFired = false; return; }
    if (state.pending) return;
    MiniHost.launch(t.dataset.id);
  });

  // 删除确认
  function askDelete(id) {
    var app = findApp(id);
    if (!app) return;
    state.deleting = id;
    $("#sheetTitle").textContent = "删除「" + app.name + "」？";
    sheetWrap.hidden = false;
  }
  function closeSheet() {
    state.deleting = null;
    sheetWrap.hidden = true;
  }
  $("#sheetDelete").addEventListener("click", function () {
    var id = state.deleting;
    closeSheet();
    if (id) { MiniHost.remove(id); setTimeout(loadApps, 120); }
  });
  $("#sheetCancel").addEventListener("click", closeSheet);
  sheetWrap.addEventListener("click", function (e) {
    if (e.target === sheetWrap) closeSheet();
  });

  // 其他交互
  $("#ovBack").addEventListener("click", function () {
    hideOverlay();
    MiniHost.close();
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
