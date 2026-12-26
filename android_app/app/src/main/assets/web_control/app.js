(() => {
  "use strict";

  let themeMap = {};
  let lastState = null;
  let pollTimer = null;
  let debounceTimers = {};
  let toastTimer = null;
  let authenticated = false;

  const $ = (id) => document.getElementById(id);

  function setAuthenticatedUI(ok) {
    authenticated = !!ok;
    $("auth-gate").hidden = authenticated;
    $("studio-header").hidden = !authenticated;
    $("studio-grid").hidden = !authenticated;
    $("studio-statusbar").hidden = !authenticated;
    if (!authenticated) {
      $("pin-input").focus();
    }
  }

  function showAuthError(msg) {
    const el = $("auth-error");
    if (!msg) {
      el.hidden = true;
      el.textContent = "";
    } else {
      el.textContent = msg;
      el.hidden = false;
    }
  }

  function showToast(msg) {
    const el = $("toast");
    el.textContent = msg;
    el.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { el.hidden = true; }, 2200);
  }

  function applyTheme(name) {
    const t = themeMap[name] || themeMap["Prism Lime"];
    if (!t) return;
    const r = document.documentElement.style;
    r.setProperty("--bg", t.bg);
    r.setProperty("--chrome", t.chrome);
    r.setProperty("--panel", t.panel);
    r.setProperty("--sidebar", t.sidebar);
    r.setProperty("--input", t.input);
    r.setProperty("--border", t.border);
    r.setProperty("--hover", t.hover);
    r.setProperty("--accent", t.accent);
    r.setProperty("--accent-hover", t.accent_hover);
    r.setProperty("--accent-text", t.accent_text);
    r.setProperty("--group-title", t.group_title || t.accent);
    r.setProperty("--danger", t.danger);
    r.setProperty("--text", t.text);
    r.setProperty("--muted", t.muted);
  }

  async function loadThemes() {
    try {
      const res = await fetch("themes.json", { cache: "force-cache" });
      const data = await res.json();
      themeMap = data.themes || {};
      const sel = $("theme-select");
      sel.innerHTML = "";
      Object.keys(themeMap).forEach((name) => {
        const opt = document.createElement("option");
        opt.value = name;
        opt.textContent = name;
        sel.appendChild(opt);
      });
      applyTheme(data.default || "Prism Lime");
    } catch (e) {
      console.warn("Could not load themes.json", e);
    }
  }

  async function sendControl(action, value = null, quiet = false) {
    if (!authenticated) return;
    try {
      const res = await fetch("/api/control", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action, value })
      });
      if (res.status === 401) {
        setAuthenticatedUI(false);
        showAuthError("Session expired or revoked. Enter PIN again.");
        return;
      }
      const data = await res.json();
      if (!quiet && data.message) showToast(data.message);
      if (data.ok) setTimeout(fetchState, 120);
    } catch (_e) {
      if (!quiet) showToast("Connection lost");
    }
  }

  function sendDebounced(key, action, value, delayMs = 100) {
    clearTimeout(debounceTimers[key]);
    debounceTimers[key] = setTimeout(() => sendControl(action, value, true), delayMs);
  }

  function isInteracting(id) {
    const el = $(id);
    return el && document.activeElement === el;
  }

  function renderState(s) {
    lastState = s;

    if (s.theme && themeMap[s.theme]) {
      applyTheme(s.theme);
      if (!isInteracting("theme-select")) $("theme-select").value = s.theme;
    }

    $("device-model").textContent = s.deviceModel || "PrismCam Phone";
    const live = !!s.isStreaming;
    $("status-dot").classList.toggle("live", live);
    $("status-text").textContent = live ? (s.isHdrActive ? "LIVE HDR" : "LIVE") : (s.statusMessage || "WAITING");
    $("meta-stream").textContent = `${s.resolutionLabel || (s.width + "x" + s.height)} • ${s.activeFps || 0} FPS • ${(s.bitrateMbpsLive || 0).toFixed(1)} Mbps • ${s.codecLabel || "AVC"}`;
    $("battery-text").textContent = `${s.batteryPercent ?? "--"}%`;
    $("active-codec-badge").textContent = s.codecLabel || "AVC";

    // Screen Share vs Camera smart reactive UI
    const isScreen = s.source === "screen";
    document.querySelectorAll("#source-seg .seg-btn").forEach((b) => {
      b.classList.toggle("active", b.dataset.source === s.source);
    });
    $("screen-note").hidden = !isScreen;
    $("camera-controls-body").classList.toggle("disabled", isScreen);
    $("camera-lock-badge").hidden = !isScreen;
    $("res-fps-group").hidden = isScreen;

    // Quick toggle highlights
    $("btn-mirror").classList.toggle("active", !!s.mirrorEnabled);
    $("btn-flash").classList.toggle("active", !!s.torchEnabled);
    $("btn-flash").disabled = !s.hasTorch || !!s.useFrontCamera;
    $("btn-oled").classList.toggle("active", !!s.oledSaverEnabled);
    $("btn-rotate").classList.toggle("active", !!s.landscapeLock);

    // Microphone
    const muted = !!s.micMuted;
    $("mic-icon").style.setProperty("--ic", muted ? "url('icons/volume_off.svg')" : "url('icons/volume_up.svg')");
    $("mic-status").textContent = muted ? "Microphone Muted (Default OFF)" : "Microphone Active (44.1 kHz AAC)";
    $("btn-mic").textContent = muted ? "Unmute Mic" : "Mute Mic";

    // Lenses dropdown
    if (Array.isArray(s.availableLenses) && !isInteracting("lens-select")) {
      const sel = $("lens-select");
      const curKey = s.availableLenses.map((l) => l.id).join(",");
      if (sel.dataset.keys !== curKey) {
        sel.innerHTML = "";
        s.availableLenses.forEach((l) => {
          const opt = document.createElement("option");
          opt.value = l.id;
          opt.textContent = l.displayName;
          sel.appendChild(opt);
        });
        sel.dataset.keys = curKey;
      }
      if (s.activeCameraId) sel.value = s.activeCameraId;
      const picked = s.availableLenses.find((l) => l.id === sel.value);
      $("lens-meta").textContent = picked ? (picked.focalLengthLabel || picked.facing) : "--";
    }

    // Zoom slider & quick pills
    const minZ = Math.max(0.5, Number(s.minZoomRatio || 1.0));
    const maxZ = Math.max(minZ + 0.5, Number(s.maxZoomRatio || 4.0));
    const zSlider = $("zoom-slider");
    zSlider.min = String(Math.round(minZ * 100));
    zSlider.max = String(Math.round(maxZ * 100));
    if (!zSlider.matches(":active")) {
      const z = Number(s.zoomRatio || 1.0);
      zSlider.value = String(Math.round(z * 100));
      $("zoom-val").textContent = `${z.toFixed(2)}x`;
    }
    const zRow = $("zoom-presets");
    const stops = [];
    if (minZ <= 0.68) stops.push(0.6);
    stops.push(1.0);
    if (maxZ >= 2.0) stops.push(2.0);
    if (maxZ >= 5.0) stops.push(5.0);
    const stopKey = stops.join(",");
    if (zRow.dataset.key !== stopKey) {
      zRow.innerHTML = "";
      stops.forEach((ratio) => {
        const b = document.createElement("button");
        b.className = "chip-btn";
        b.textContent = `${ratio === Math.floor(ratio) ? ratio : ratio.toFixed(1)}x`;
        b.onclick = () => sendControl("zoom", ratio.toFixed(2), true);
        zRow.appendChild(b);
      });
      zRow.dataset.key = stopKey;
    }

    // EV & Manual Focus & WB
    const evSlider = $("ev-slider");
    if (!evSlider.matches(":active")) {
      const ev = Number(s.exposureEv || 0);
      evSlider.value = String(Math.round(ev * 10));
      $("ev-val").textContent = `${ev >= 0 ? "+" : ""}${ev.toFixed(1)} EV`;
    }
    const mfSupported = Number(s.minFocusDistance || 0) > 0;
    const mfSlider = $("mf-slider");
    mfSlider.disabled = !mfSupported;
    $("mf-note").hidden = mfSupported;
    if (!mfSlider.matches(":active")) {
      const mf = Math.round(Number(s.manualFocusNormalized || 0) * 100);
      mfSlider.value = String(mf);
      $("mf-val").textContent = s.focusMode === "manual" ? (mf < 5 ? "Inf" : (mf > 95 ? "Macro" : `${mf}%`)) : "Auto";
    }
    if (!isInteracting("wb-select") && s.whiteBalance) {
      $("wb-select").value = s.whiteBalance.toLowerCase();
    }

    // Dynamic Video Format Reactivity (MJPEG / AVC / HEVC+HDR)
    const codec = s.codec || "avc";
    document.querySelectorAll("#codec-seg .seg-btn").forEach((b) => {
      b.classList.toggle("active", b.dataset.codec === codec);
      if (b.dataset.codec === "hevc") b.disabled = s.hevcSupported === false;
    });
    $("panel-jpeg").hidden = codec !== "jpg";
    $("panel-bitrate").hidden = codec === "jpg";
    $("panel-hdr").hidden = codec !== "hevc";

    if (!$("jpeg-slider").matches(":active")) {
      $("jpeg-slider").value = String(s.jpegQuality || 85);
      $("jpeg-val").textContent = `${s.jpegQuality || 85}%`;
    }
    if (!$("bitrate-slider").matches(":active")) {
      $("bitrate-slider").value = String(s.bitrateMbps || 28);
      $("bitrate-val").textContent = s.bitrateAuto ? "Auto" : `${s.bitrateMbps || 28} Mbps`;
    }
    document.querySelectorAll("#bitrate-presets .chip-btn").forEach((b) => {
      const isActive = (b.dataset.br === "auto" && s.bitrateAuto) || (!s.bitrateAuto && Number(b.dataset.br) === Number(s.bitrateMbps));
      b.classList.toggle("active", isActive);
    });

    const hdrToggle = $("hdr-toggle");
    hdrToggle.disabled = !s.hdrSupported || isScreen;
    hdrToggle.checked = !!s.hdrEnabled && !!s.hdrSupported && !isScreen;
    $("hdr-note").textContent = s.hdrStatusNote || (s.hdrSupported ? "HLG10 10-bit ready" : "Unsupported on this device");

    // Resolution & High-FPS caps
    if (!isInteracting("custom-w")) $("custom-w").value = String(s.width || 1920);
    if (!isInteracting("custom-h")) $("custom-h").value = String(s.height || 1080);
    document.querySelectorAll("#res-presets .chip-btn").forEach((b) => {
      b.classList.toggle("active", Number(b.dataset.w) === Number(s.width) && Number(b.dataset.h) === Number(s.height));
    });

    const maxFps = Number(s.activeMaxFps || 60);
    const hsNote = Number(s.highSpeedMaxFps || 0) > 60 ? ` (HS up to ${s.highSpeedMaxFps})` : "";
    $("fps-caps-lbl").textContent = `HW Max: ${maxFps} FPS${hsNote}`;
    document.querySelectorAll("#fps-presets .chip-btn").forEach((b) => {
      const f = Number(b.dataset.fps);
      b.disabled = f > maxFps;
      b.classList.toggle("active", f === Number(s.targetFps));
    });

    // Status bar
    $("sb-left").textContent = `DroidCam Port: ${s.droidCamPort || 4747} • Web Studio: ${s.webControlPort || 8080}`;
    $("sb-right").textContent = s.lastClientIp
      ? `Client: ${s.lastClientIp} (${s.clientCount || 0}) • Latency: ${s.latencyMs || 0} ms`
      : "Client: Waiting • Zero-Overhead JSON Sync (No MJPEG Loop)";
  }

  async function fetchState() {
    if (document.hidden || !authenticated) return;
    try {
      const res = await fetch("/api/state", { cache: "no-store" });
      if (res.status === 401) {
        setAuthenticatedUI(false);
        showAuthError("Session locked or revoked. Enter PIN again.");
        return;
      }
      if (!res.ok) return;
      renderState(await res.json());
    } catch (_e) {
      $("status-text").textContent = "OFFLINE";
      $("status-dot").classList.remove("live");
    }
  }

  async function checkAuthStatus() {
    try {
      const res = await fetch("/api/auth/status", { cache: "no-store" });
      if (!res.ok) {
        setAuthenticatedUI(false);
        return false;
      }
      const data = await res.json();
      if (data.theme && themeMap[data.theme]) applyTheme(data.theme);
      setAuthenticatedUI(!!data.authenticated);
      return !!data.authenticated;
    } catch (_e) {
      setAuthenticatedUI(false);
      return false;
    }
  }

  function wireEvents() {
    $("theme-select").addEventListener("change", (e) => {
      applyTheme(e.target.value);
      sendControl("theme", e.target.value, true);
    });
    $("btn-refresh").addEventListener("click", () => {
      fetchState();
      showToast("State refreshed");
    });

    $("btn-logout").addEventListener("click", async () => {
      try { await fetch("/api/auth/logout", { method: "POST" }); } catch (_e) {}
      setAuthenticatedUI(false);
      showAuthError("");
      $("pin-input").value = "";
    });

    $("auth-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const pin = $("pin-input").value.trim();
      if (!pin) return;
      $("btn-unlock").disabled = true;
      showAuthError("");
      try {
        const res = await fetch("/api/auth/login", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ pin })
        });
        const data = await res.json();
        if (res.ok && data.ok) {
          $("pin-input").value = "";
          setAuthenticatedUI(true);
          await fetchState();
        } else {
          showAuthError(data.error || "Invalid PIN");
        }
      } catch (_e) {
        showAuthError("Cannot reach phone. Check connection.");
      } finally {
        $("btn-unlock").disabled = false;
      }
    });

    document.querySelectorAll("[data-action]").forEach((btn) => {
      btn.addEventListener("click", () => sendControl(btn.dataset.action, null, false));
    });

    $("lens-select").addEventListener("change", (e) => sendControl("lens", e.target.value, false));
    $("wb-select").addEventListener("change", (e) => sendControl("wb", e.target.value, true));

    $("zoom-slider").addEventListener("input", (e) => {
      const z = (Number(e.target.value) / 100).toFixed(2);
      $("zoom-val").textContent = `${z}x`;
      sendDebounced("zoom", "zoom", z, 80);
    });
    $("ev-slider").addEventListener("input", (e) => {
      const ev = (Number(e.target.value) / 10).toFixed(1);
      $("ev-val").textContent = `${Number(ev) >= 0 ? "+" : ""}${ev} EV`;
      sendDebounced("ev", "ev", ev, 90);
    });
    $("mf-slider").addEventListener("input", (e) => {
      const v = Number(e.target.value);
      $("mf-val").textContent = v < 5 ? "Inf" : (v > 95 ? "Macro" : `${v}%`);
      sendDebounced("mf", "manual_focus", (v / 100).toFixed(2), 90);
    });

    document.querySelectorAll("#source-seg .seg-btn").forEach((btn) => {
      btn.addEventListener("click", () => sendControl("source", btn.dataset.source, false));
    });
    document.querySelectorAll("#codec-seg .seg-btn").forEach((btn) => {
      btn.addEventListener("click", () => sendControl("codec", btn.dataset.codec, false));
    });

    $("jpeg-slider").addEventListener("input", (e) => {
      $("jpeg-val").textContent = `${e.target.value}%`;
      sendDebounced("jpeg", "jpeg_quality", e.target.value, 140);
    });
    $("bitrate-slider").addEventListener("input", (e) => {
      $("bitrate-val").textContent = `${e.target.value} Mbps`;
      sendDebounced("br", "bitrate_mbps", e.target.value, 140);
    });
    document.querySelectorAll("#bitrate-presets .chip-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        if (btn.dataset.br === "auto") sendControl("bitrate_auto", "true", false);
        else sendControl("bitrate_mbps", btn.dataset.br, false);
      });
    });

    $("hdr-toggle").addEventListener("change", (e) => {
      sendControl("hdr", e.target.checked ? "true" : "false", false);
    });

    document.querySelectorAll("#res-presets .chip-btn").forEach((btn) => {
      btn.addEventListener("click", () => sendControl("resolution", `${btn.dataset.w}x${btn.dataset.h}`, false));
    });
    $("btn-set-res").addEventListener("click", () => {
      const w = Number($("custom-w").value) || 1920;
      const h = Number($("custom-h").value) || 1080;
      sendControl("resolution", `${w}x${h}`, false);
    });
    document.querySelectorAll("#fps-presets .chip-btn").forEach((btn) => {
      btn.addEventListener("click", () => sendControl("fps", btn.dataset.fps, false));
    });

    $("btn-restart").addEventListener("click", () => sendControl("restart", null, false));

    document.addEventListener("visibilitychange", () => {
      if (!document.hidden) fetchState();
    });
  }

  (async function init() {
    await loadThemes();
    wireEvents();
    const ok = await checkAuthStatus();
    if (ok) await fetchState();
    pollTimer = setInterval(() => {
      if (authenticated) fetchState();
    }, 1000);
  })();
})();
