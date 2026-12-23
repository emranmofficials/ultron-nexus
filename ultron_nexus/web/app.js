(() => {
  const CSRF = document.body.dataset.csrf || "";
  let visualMode = "orb"; // orb | humanoid
  let currentStatus = "IDLE";
  let ttsEnabled = true;
  let wakeEnabled = false;
  let audioEnergy = 0;
  let escTimes = [];
  let recognition = null;

  const $ = (id) => document.getElementById(id);

  function ownerKey() {
    return localStorage.getItem("ultron_owner_key") || "";
  }

  async function api(path, opts = {}) {
    const headers = Object.assign({ "Content-Type": "application/json", "X-CSRF-Token": CSRF }, opts.headers || {});
    const ok = ownerKey();
    if (ok) headers["X-Ultron-Owner"] = ok;
    const res = await fetch(path, Object.assign({}, opts, { headers }));
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || data.message || `HTTP ${res.status}`);
    return data;
  }

  // ---- Tabs ----
  document.querySelectorAll(".tab").forEach((btn) => {
    btn.addEventListener("click", () => {
      document.querySelectorAll(".tab").forEach((b) => b.classList.remove("active"));
      document.querySelectorAll(".panel").forEach((p) => p.classList.remove("active"));
      btn.classList.add("active");
      $(`tab-${btn.dataset.tab}`).classList.add("active");
      const t = btn.dataset.tab;
      if (t === "cerebro") { loadGraph(); loadReminders(); }
      if (t === "tools") loadTools();
      if (t === "prometheus") loadTools();
      if (t === "pilot") loadPilot();
      if (t === "security") { loadAudit(); loadUndo(); loadVoiceId(); }
      if (t === "settings") { loadConfig(); loadTelegram(); }
    });
  });

  // ---- Emergency Stop (Esc x 2) ----
  window.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      const now = Date.now();
      escTimes = escTimes.filter((t) => now - t < 700);
      escTimes.push(now);
      if (escTimes.length >= 2) {
        escTimes = [];
        stopPilot();
      }
    }
  });

  async function stopPilot() {
    try {
      const r = await api("/api/pilot/stop", { method: "POST", body: "{}" });
      setStatus("ALERT");
      addChat("assistant", "Pilot Emergency Stop engaged immediately.", "pilot");
      if ($("pilotOut")) $("pilotOut").textContent = JSON.stringify(r, null, 2);
      loadPilot();
    } catch (err) {
      console.error(err);
    }
  }
  $("btnEmergencyStop").addEventListener("click", stopPilot);
  $("btnPilotStop").addEventListener("click", stopPilot);

  function setStatus(s) {
    currentStatus = (s || "IDLE").toUpperCase();
    $("badgeMode").textContent = currentStatus;
    $("hudOverlayLabel").textContent = `${visualMode === "orb" ? "NEURAL ORB" : "SENTINEL HUMANOID"} · ${currentStatus}`;
  }

  // ---- Canvas HUD: Neural Orb & Sentinel Humanoid ----
  const hudCanvas = $("hudCanvas");
  const ctx = hudCanvas.getContext("2d");
  const particles = Array.from({ length: 48 }, (_, i) => ({
    angle: (Math.PI * 2 * i) / 48,
    radius: 88 + Math.random() * 55,
    speed: 0.004 + Math.random() * 0.009,
    size: 1 + Math.random() * 2,
  }));

  function renderHud(ts) {
    const t = ts * 0.001;
    const w = hudCanvas.width, h = hudCanvas.height;
    const cx = w / 2, cy = h / 2 - 6;
    ctx.clearRect(0, 0, w, h);

    const col = currentStatus === "AUDIT" || currentStatus === "ALERT" ? "#ff3b4f"
      : currentStatus === "CODE" || currentStatus === "SEARCH" ? "#38bdf8"
      : currentStatus === "PILOT" ? "#f59e0b"
      : currentStatus === "MEMORY" ? "#a78bfa"
      : "#ff3b4f";

    const pulse = 1 + Math.sin(t * 2.8) * 0.05 + audioEnergy * 0.28;
    audioEnergy *= 0.92;

    if (visualMode === "orb") {
      // Ambient glow
      const g = ctx.createRadialGradient(cx, cy, 12, cx, cy, 130 * pulse);
      g.addColorStop(0, col);
      g.addColorStop(0.32, col + "66");
      g.addColorStop(1, "rgba(0,0,0,0)");
      ctx.fillStyle = g;
      ctx.beginPath();
      ctx.arc(cx, cy, 130 * pulse, 0, Math.PI * 2);
      ctx.fill();

      // Rotating HUD rings
      for (let r = 0; r < 3; r++) {
        ctx.save();
        ctx.translate(cx, cy);
        ctx.rotate(t * (0.45 + r * 0.28) * (r % 2 ? -1 : 1));
        ctx.strokeStyle = col + (r === 0 ? "bb" : "66");
        ctx.lineWidth = r === 0 ? 2.5 : 1.4;
        ctx.setLineDash(r === 1 ? [14, 10] : r === 2 ? [4, 8] : []);
        ctx.beginPath();
        ctx.arc(0, 0, (66 + r * 24) * (1 + audioEnergy * 0.12), 0, Math.PI * 2);
        ctx.stroke();
        ctx.restore();
      }

      // Core lattice
      ctx.fillStyle = "#fff";
      ctx.globalAlpha = 0.85;
      ctx.beginPath();
      ctx.arc(cx, cy, 24 * pulse, 0, Math.PI * 2);
      ctx.fill();
      ctx.globalAlpha = 1;

      // Particles
      particles.forEach((p) => {
        p.angle += p.speed * (1 + audioEnergy * 3);
        const px = cx + Math.cos(p.angle) * (p.radius + Math.sin(t * 2 + p.angle) * 6);
        const py = cy + Math.sin(p.angle) * (p.radius * 0.88);
        ctx.fillStyle = col;
        ctx.globalAlpha = 0.65;
        ctx.beginPath();
        ctx.arc(px, py, p.size, 0, Math.PI * 2);
        ctx.fill();
      });
      ctx.globalAlpha = 1;
    } else {
      // Stylized Sentinel Humanoid Wireframe Hologram
      ctx.save();
      ctx.translate(cx, cy + 8);
      ctx.strokeStyle = col;
      ctx.shadowColor = col;
      ctx.shadowBlur = 12;
      ctx.lineWidth = 1.8;

      // Head silhouette
      ctx.beginPath();
      ctx.ellipse(0, -34, 50, 66, 0, 0, Math.PI * 2);
      ctx.stroke();

      // Inner visor & cheekbones
      ctx.beginPath();
      ctx.moveTo(-42, -46); ctx.lineTo(-14, -36); ctx.lineTo(14, -36); ctx.lineTo(42, -46);
      ctx.moveTo(-36, -12); ctx.lineTo(-16, 12); ctx.lineTo(16, 12); ctx.lineTo(36, -12);
      ctx.moveTo(0, -98); ctx.lineTo(0, 32);
      ctx.stroke();

      // Glowing eyes
      ctx.fillStyle = "#fff";
      const eyeW = 14, eyeH = 5 + audioEnergy * 4;
      ctx.fillRect(-28, -42 - eyeH / 2, eyeW, eyeH);
      ctx.fillRect(14, -42 - eyeH / 2, eyeW, eyeH);

      // Voice waveform mouth
      ctx.beginPath();
      const waveAmp = 4 + audioEnergy * 18 + (currentStatus === "SPEAKING" ? 6 * Math.abs(Math.sin(t * 14)) : 0);
      for (let x = -22; x <= 22; x += 4) {
        const y = 8 + Math.sin(x * 0.4 + t * 12) * waveAmp * (1 - Math.abs(x) / 26);
        if (x === -22) ctx.moveTo(x, y); else ctx.lineTo(x, y);
      }
      ctx.stroke();

      // Shoulders
      ctx.beginPath();
      ctx.moveTo(-32, 30); ctx.lineTo(-95, 76); ctx.lineTo(-112, 120);
      ctx.moveTo(32, 30); ctx.lineTo(95, 76); ctx.lineTo(112, 120);
      ctx.moveTo(-32, 30); ctx.lineTo(0, 56); ctx.lineTo(32, 30);
      ctx.stroke();

      // Hologram scanline
      const sy = -100 + ((t * 55) % 215);
      ctx.shadowBlur = 0;
      ctx.strokeStyle = col + "55";
      ctx.beginPath();
      ctx.moveTo(-110, sy); ctx.lineTo(110, sy);
      ctx.stroke();
      ctx.restore();
    }

    requestAnimationFrame(renderHud);
  }
  requestAnimationFrame(renderHud);

  $("btnToggleVisual").addEventListener("click", () => {
    visualMode = visualMode === "orb" ? "humanoid" : "orb";
    $("btnToggleVisual").textContent = visualMode === "orb" ? "Switch: Humanoid" : "Switch: Orb";
    setStatus(currentStatus);
  });

  // ---- Chat & Speech ----
  function addChat(role, text, meta = "") {
    const log = $("chatLog");
    const div = document.createElement("div");
    div.className = `msg ${role}`;
    div.textContent = text;
    if (meta) {
      const m = document.createElement("div");
      m.className = "msg-meta";
      m.textContent = meta;
      div.appendChild(m);
    }
    log.appendChild(div);
    log.scrollTop = log.scrollHeight;
  }

  function speak(text) {
    if (!ttsEnabled || !("speechSynthesis" in window)) return;
    try {
      window.speechSynthesis.cancel();
      const u = new SpeechSynthesisUtterance(text.slice(0, 320));
      u.rate = 0.96;
      u.pitch = 0.78;
      u.onstart = () => { audioEnergy = 0.9; setStatus("SPEAKING"); };
      u.onend = () => { setStatus("IDLE"); };
      window.speechSynthesis.speak(u);
    } catch {}
  }

  async function sendChat(msg) {
    const clean = (msg || "").trim();
    if (!clean) return;
    addChat("user", clean);
    setStatus("THINKING");
    audioEnergy = 0.55;
    try {
      const res = await api("/api/chat", { method: "POST", body: JSON.stringify({ message: clean }) });
      if (res.ui && res.ui.hud_mode) {
        visualMode = res.ui.hud_mode;
        $("btnToggleVisual").textContent = visualMode === "orb" ? "Switch: Humanoid" : "Switch: Orb";
      }
      setStatus(res.status || "IDLE");
      $("badgeProvider").textContent = res.provider || "local";
      const meta = [res.provider, res.redacted?.length ? `redacted: ${res.redacted.join(",")}` : ""].filter(Boolean).join(" · ");
      addChat("assistant", res.reply, meta);
      audioEnergy = 0.85;
      speak(res.reply);
      loadOverview();
    } catch (err) {
      setStatus("ALERT");
      addChat("assistant", `Error: ${err.message}`, "error");
    }
  }

  $("chatForm").addEventListener("submit", (e) => {
    e.preventDefault();
    const val = $("chatInput").value;
    $("chatInput").value = "";
    sendChat(val);
  });
  document.querySelectorAll(".chip[data-cmd]").forEach((c) => {
    c.addEventListener("click", () => sendChat(c.dataset.cmd));
  });
  $("btnClearChat").addEventListener("click", async () => {
    await api("/api/chat/clear", { method: "POST", body: "{}" });
    $("chatLog").innerHTML = "";
  });
  $("btnUndoTop").addEventListener("click", async () => {
    const r = await api("/api/undo", { method: "POST", body: "{}" });
    addChat("assistant", r.message, "undo");
    loadOverview();
  });

  $("btnTts").addEventListener("click", () => {
    ttsEnabled = !ttsEnabled;
    $("btnTts").textContent = `TTS: ${ttsEnabled ? "ON" : "OFF"}`;
    $("btnTts").classList.toggle("active", ttsEnabled);
  });

  function setupSpeech(continuousWake = false) {
    const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
    if (!SR) {
      addChat("assistant", "Browser Web Speech API not available in this WebView. You can type commands or use Chrome/Edge for voice.");
      return null;
    }
    const r = new SR();
    r.lang = "en-US";
    r.interimResults = false;
    r.continuous = continuousWake;
    r.onstart = () => { setStatus("LISTENING"); audioEnergy = 0.7; };
    r.onresult = (ev) => {
      const idx = ev.results.length - 1;
      const transcript = (ev.results[idx][0].transcript || "").trim();
      if (continuousWake) {
        const low = transcript.toLowerCase();
        if (low.includes("ultron") || low.includes("আলট্রন")) {
          const cmd = transcript.replace(/hey\s+ultron|ultron|আলট্রন/gi, "").trim() || "status";
          sendChat(cmd);
        }
      } else {
        sendChat(transcript);
      }
    };
    r.onerror = () => setStatus("IDLE");
    r.onend = () => {
      if (wakeEnabled && continuousWake) {
        try { r.start(); } catch {}
      } else {
        setStatus("IDLE");
      }
    };
    return r;
  }

  $("btnMic").addEventListener("click", () => {
    const r = setupSpeech(false);
    if (r) r.start();
  });
  $("btnWake").addEventListener("click", () => {
    wakeEnabled = !wakeEnabled;
    $("btnWake").textContent = `Wake Word: ${wakeEnabled ? "ON" : "OFF"}`;
    $("btnWake").classList.toggle("active", wakeEnabled);
    if (wakeEnabled) {
      recognition = setupSpeech(true);
      if (recognition) recognition.start();
    } else if (recognition) {
      recognition.stop();
      recognition = null;
    }
  });

  // ---- Overview ----
  async function loadOverview() {
    try {
      const o = await api("/api/overview");
      $("badgeTools").textContent = `${o.active_actions} active / ${o.catalog_count} catalog`;
      $("stNodes").textContent = o.cerebro_nodes;
      $("stEdges").textContent = o.cerebro_edges;
      $("stRem").textContent = o.pending_reminders;
      $("stLock").textContent = o.owner_locked ? "LOCKED" : "OPEN";
    } catch {}
  }

  async function loadHistory() {
    try {
      const h = await api("/api/chat/history?limit=30");
      $("chatLog").innerHTML = "";
      if (!h.messages.length) {
        addChat("assistant", "Ultron Nexus online. OpenUltron security + Ultron-main tools unified locally. Try 'status', 'audit example.com', or 'calc 12*30'.", "system");
      } else {
        h.messages.forEach((m) => addChat(m.role, m.content, m.provider));
      }
    } catch {}
  }

  // ---- Cerebro Graph ----
  async function loadGraph() {
    const g = await api("/api/cerebro/graph");
    const cv = $("graphCanvas");
    const c = cv.getContext("2d");
    c.clearRect(0, 0, cv.width, cv.height);
    const nodes = g.nodes || [];
    const pos = {};
    const cx = cv.width / 2, cy = cv.height / 2;
    nodes.forEach((n, i) => {
      const a = (Math.PI * 2 * i) / Math.max(1, nodes.length);
      const rad = i === 0 ? 0 : Math.min(cv.width, cv.height) * 0.36;
      pos[n.id] = { x: cx + Math.cos(a) * rad, y: cy + Math.sin(a) * rad, n };
    });
    // Edges
    c.strokeStyle = "rgba(255,90,110,0.4)";
    c.lineWidth = 1.4;
    (g.edges || []).forEach((e) => {
      const a = pos[e.source_id], b = pos[e.target_id];
      if (!a || !b) return;
      c.beginPath(); c.moveTo(a.x, a.y); c.lineTo(b.x, b.y); c.stroke();
      c.fillStyle = "rgba(255,210,215,0.65)";
      c.font = "10px system-ui";
      c.fillText(e.relation, (a.x + b.x) / 2, (a.y + b.y) / 2 - 4);
    });
    // Nodes
    Object.values(pos).forEach(({ x, y, n }) => {
      c.fillStyle = n.node_type === "system" ? "#ff3b4f" : n.node_type === "source" ? "#38bdf8" : "#a78bfa";
      c.beginPath(); c.arc(x, y, 10, 0, Math.PI * 2); c.fill();
      c.fillStyle = "#eef1f7";
      c.font = "11px system-ui";
      c.textAlign = "center";
      c.fillText(n.label, x, y + 22);
    });
    loadOverview();
  }
  $("btnRefreshGraph").addEventListener("click", loadGraph);
  $("btnCbAddNode").addEventListener("click", async () => {
    const r = await api("/api/cerebro/node", {
      method: "POST",
      body: JSON.stringify({ entity: $("cbEntity").value, node_type: $("cbType").value, info: $("cbInfo").value }),
    });
    $("cbResults").textContent = JSON.stringify(r, null, 2);
    $("cbEntity").value = ""; $("cbInfo").value = "";
    loadGraph();
  });
  $("btnCbLink").addEventListener("click", async () => {
    const r = await api("/api/cerebro/link", {
      method: "POST",
      body: JSON.stringify({ source: $("cbSrc").value, target: $("cbDst").value, relation: $("cbRel").value }),
    });
    $("cbResults").textContent = JSON.stringify(r, null, 2);
    loadGraph();
  });
  $("btnCbQuery").addEventListener("click", async () => {
    const r = await api("/api/cerebro/query", { method: "POST", body: JSON.stringify({ query: $("cbQuery").value }) });
    $("cbResults").textContent = JSON.stringify(r.results, null, 2);
  });

  async function loadReminders() {
    const r = await api("/api/reminders");
    const box = $("remList");
    box.innerHTML = "";
    (r.reminders || []).forEach((item) => {
      const div = document.createElement("div");
      div.className = "list-item";
      div.innerHTML = `<strong>#${item.id}</strong> ${item.message} ${item.done ? '<span class="tag active">done</span>' : item.overdue ? '<span class="tag owner">overdue</span>' : ''}`;
      if (!item.done) {
        const b = document.createElement("button");
        b.className = "btn-mini"; b.style.float = "right"; b.textContent = "Done";
        b.onclick = async () => { await api("/api/reminders/done", { method: "POST", body: JSON.stringify({ id: item.id }) }); loadReminders(); loadOverview(); };
        div.appendChild(b);
      }
      box.appendChild(div);
    });
  }
  $("btnRemAdd").addEventListener("click", async () => {
    await api("/api/reminders", { method: "POST", body: JSON.stringify({ message: $("remMsg").value, minutes: Number($("remMin").value || 5) }) });
    $("remMsg").value = "";
    loadReminders(); loadOverview();
  });

  // ---- Tools & Prometheus ----
  async function loadTools() {
    const data = await api("/api/tools");
    $("activeToolsCount").textContent = data.active.length;
    const al = $("activeToolsList");
    al.innerHTML = "";
    data.active.forEach((a) => {
      const d = document.createElement("div");
      d.className = "list-item clickable";
      d.innerHTML = `<strong>${a.name}</strong><span class="tag">${a.category}</span>${a.owner_only ? '<span class="tag owner">owner</span>' : ""}<div class="muted">${a.description}</div>`;
      d.onclick = () => {
        $("runToolName").value = a.name;
        const props = (a.parameters && a.parameters.properties) || {};
        const sample = {};
        Object.keys(props).forEach((k) => { sample[k] = ""; });
        $("runToolParams").value = JSON.stringify(sample, null, 2);
      };
      al.appendChild(d);
    });
    const cl = $("catalogList");
    cl.innerHTML = "";
    data.catalog.forEach((c) => {
      const d = document.createElement("div");
      d.className = "list-item";
      d.innerHTML = `<strong>${c.name}</strong><span class="tag ${c.status === "active" ? "active" : "extra"}">${c.status}</span><span class="tag">${c.origin}</span><div class="muted">${c.note}</div>`;
      cl.appendChild(d);
    });
    const pl = $("pluginsList");
    pl.innerHTML = "";
    if (!data.plugins.length) {
      pl.innerHTML = '<div class="muted">No custom Prometheus plugins loaded yet.</div>';
    } else {
      data.plugins.forEach((p) => {
        const d = document.createElement("div");
        d.className = "list-item";
        d.innerHTML = `<strong>${p.file}</strong> (${p.size} bytes)<pre class="console mt">${p.code.replace(/</g, "&lt;")}</pre>`;
        pl.appendChild(d);
      });
    }
  }
  $("btnRunTool").addEventListener("click", async () => {
    try {
      const params = JSON.parse($("runToolParams").value || "{}");
      const r = await api("/api/tools/run", { method: "POST", body: JSON.stringify({ name: $("runToolName").value, params }) });
      $("runToolOut").textContent = r.output;
    } catch (err) {
      $("runToolOut").textContent = `Error: ${err.message}`;
    }
  });
  $("btnPromEvolve").addEventListener("click", async () => {
    try {
      const r = await api("/api/prometheus/evolve", {
        method: "POST",
        body: JSON.stringify({ name: $("promName").value, description: $("promDesc").value, code: $("promCode").value }),
      });
      $("promOut").textContent = JSON.stringify(r, null, 2);
      loadTools(); loadOverview();
    } catch (err) {
      $("promOut").textContent = `Blocked/Error: ${err.message}`;
    }
  });

  // ---- Pilot ----
  async function loadPilot() {
    const s = await api("/api/pilot");
    $("pilotCaps").innerHTML = "";
    Object.entries(s.capabilities || {}).forEach(([k, v]) => {
      const sp = document.createElement("span");
      sp.className = `tag ${v ? "active" : "extra"}`;
      sp.textContent = `${k}: ${v ? "ready" : "optional"}`;
      $("pilotCaps").appendChild(sp);
    });
    const box = $("pilotHistory");
    box.innerHTML = "";
    (s.history || []).forEach((h) => {
      const d = document.createElement("div");
      d.className = "list-item";
      d.innerHTML = `<strong>${h.status}</strong> — ${h.goal}<div class="muted">${(h.steps || []).length} steps · ${h.reason || h.mode || ""}</div>`;
      box.appendChild(d);
    });
  }
  $("btnPilotPlan").addEventListener("click", async () => {
    try {
      const r = await api("/api/pilot/plan", { method: "POST", body: JSON.stringify({ goal: $("pilotGoal").value }) });
      $("pilotOut").textContent = JSON.stringify(r, null, 2);
      loadPilot();
    } catch (err) {
      $("pilotOut").textContent = `Error: ${err.message}`;
    }
  });

  // ---- Security & Voice ID ----
  $("btnSecTest").addEventListener("click", async () => {
    const r = await api("/api/security/test", { method: "POST", body: JSON.stringify({ text: $("secTestText").value }) });
    $("secTestOut").textContent = JSON.stringify(r, null, 2);
  });
  async function loadAudit() {
    const a = await api("/api/audit?limit=40");
    const box = $("auditList");
    box.innerHTML = "";
    (a.entries || []).forEach((e) => {
      const d = document.createElement("div");
      d.className = "list-item";
      d.innerHTML = `<strong>${e.action}</strong><span class="tag ${e.status === "ok" ? "active" : "owner"}">${e.status}</span><span class="tag">${e.source}</span><div class="muted">${e.result_preview}</div>`;
      box.appendChild(d);
    });
  }
  async function loadUndo() {
    const u = await api("/api/undo");
    const box = $("undoList");
    box.innerHTML = "";
    if (!u.history.length) box.innerHTML = '<div class="muted">Stack empty.</div>';
    u.history.forEach((h) => {
      const d = document.createElement("div");
      d.className = "list-item";
      d.textContent = h.label;
      box.appendChild(d);
    });
  }
  $("btnAuditRefresh").addEventListener("click", () => { loadAudit(); loadUndo(); });
  $("btnAuditClear").addEventListener("click", async () => { await api("/api/audit/clear", { method: "POST", body: "{}" }); loadAudit(); });

  $("btnOwnerEnable").addEventListener("click", async () => {
    const r = await api("/api/security/owner-lock", { method: "POST", body: JSON.stringify({ action: "enable" }) });
    if (r.owner_key) {
      localStorage.setItem("ultron_owner_key", r.owner_key);
      $("ownerKeyInput").value = r.owner_key;
    }
    $("ownerLockMsg").textContent = "Owner Lock ENABLED. Key saved in browser storage and ~/.ultron_nexus/owner.key.";
    loadOverview();
  });
  $("btnOwnerDisable").addEventListener("click", async () => {
    try {
      const entered = $("ownerKeyInput").value.trim();
      if (entered) localStorage.setItem("ultron_owner_key", entered);
      await api("/api/security/owner-lock", { method: "POST", body: JSON.stringify({ action: "disable" }) });
      localStorage.removeItem("ultron_owner_key");
      $("ownerLockMsg").textContent = "Owner Lock disabled.";
      loadOverview();
    } catch (err) {
      $("ownerLockMsg").textContent = `Denied: ${err.message}`;
    }
  });
  $("ownerKeyInput").addEventListener("input", () => {
    const v = $("ownerKeyInput").value.trim();
    if (v) localStorage.setItem("ultron_owner_key", v);
  });

  async function loadVoiceId() {
    const st = await api("/api/voice-id");
    $("voiceIdMsg").textContent = st.active
      ? `Voice ID ACTIVE (${st.samples} samples, ${st.vector_dim}-dim, mode: ${st.mode})`
      : `Voice ID OFF (mode: ${st.mode}). Click Enroll to record a 3s spectral voiceprint.`;
  }
  $("btnVoiceEnroll").addEventListener("click", async () => {
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      $("voiceIdMsg").textContent = "Microphone API unavailable in this browser context.";
      return;
    }
    try {
      $("voiceIdMsg").textContent = "Recording 3s voiceprint sample — speak naturally...";
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      const actx = new (window.AudioContext || window.webkitAudioContext)();
      const src = actx.createMediaStreamSource(stream);
      const analyser = actx.createAnalyser();
      analyser.fftSize = 64;
      src.connect(analyser);
      const buf = new Uint8Array(analyser.frequencyBinCount);
      const acc = new Array(16).fill(0);
      let frames = 0;
      const timer = setInterval(() => {
        analyser.getByteFrequencyData(buf);
        for (let i = 0; i < 16; i++) acc[i] += buf[i] / 255;
        audioEnergy = Math.min(1, buf.reduce((a, b) => a + b, 0) / (buf.length * 100));
        frames++;
      }, 100);
      setTimeout(async () => {
        clearInterval(timer);
        stream.getTracks().forEach((t) => t.stop());
        actx.close();
        const vec = acc.map((v) => v / Math.max(1, frames));
        await api("/api/voice-id/enroll", { method: "POST", body: JSON.stringify({ vectors: [vec] }) });
        loadVoiceId();
      }, 3000);
    } catch (err) {
      $("voiceIdMsg").textContent = `Mic error: ${err.message}`;
    }
  });
  $("btnVoiceForget").addEventListener("click", async () => {
    await api("/api/voice-id/forget", { method: "POST", body: "{}" });
    loadVoiceId();
  });

  // ---- Settings & Telegram ----
  async function loadConfig() {
    const c = await api("/api/config");
    $("cfgProvider").value = c.ai.provider || "auto";
    $("cfgHonorific").value = c.honorific || "Boss";
    $("cfgPersona").value = c.persona_mode || "ultron";
    $("cfgGeminiKey").value = c.ai.gemini_api_key || "";
    $("cfgGeminiModel").value = c.ai.gemini_model || "gemini-2.0-flash";
    $("cfgNvidiaKey").value = c.ai.nvidia_api_key || "";
    $("cfgOpenrouterKey").value = c.ai.openrouter_api_key || "";
    $("cfgOllamaUrl").value = c.ai.ollama_url || "http://127.0.0.1:11434";
    $("cfgOllamaModel").value = c.ai.ollama_model || "qwen3.5:2b";
    $("tgToken").value = c.telegram.bot_token || "";
    $("tgAllowed").value = (c.telegram.allowed_chat_ids || []).join(",");
  }
  $("btnSaveCfg").addEventListener("click", async () => {
    try {
      await api("/api/config", {
        method: "POST",
        body: JSON.stringify({
          honorific: $("cfgHonorific").value,
          persona_mode: $("cfgPersona").value,
          ai: {
            provider: $("cfgProvider").value,
            gemini_api_key: $("cfgGeminiKey").value,
            gemini_model: $("cfgGeminiModel").value,
            nvidia_api_key: $("cfgNvidiaKey").value,
            openrouter_api_key: $("cfgOpenrouterKey").value,
            ollama_url: $("cfgOllamaUrl").value,
            ollama_model: $("cfgOllamaModel").value,
          },
        }),
      });
      $("cfgMsg").textContent = "Settings saved locally (~/.ultron_nexus/config.json).";
      loadOverview();
    } catch (err) {
      $("cfgMsg").textContent = `Error: ${err.message}`;
    }
  });
  async function loadTelegram() {
    const s = await api("/api/telegram");
    $("tgStatus").textContent = JSON.stringify(s, null, 2);
  }
  $("btnTgSave").addEventListener("click", async () => {
    const ids = $("tgAllowed").value.split(",").map((x) => x.trim()).filter(Boolean);
    await api("/api/config", { method: "POST", body: JSON.stringify({ telegram: { bot_token: $("tgToken").value, allowed_chat_ids: ids } }) });
    loadTelegram();
  });
  $("btnTgStart").addEventListener("click", async () => { $("tgStatus").textContent = JSON.stringify(await api("/api/telegram/start", { method: "POST", body: "{}" }), null, 2); });
  $("btnTgStop").addEventListener("click", async () => { $("tgStatus").textContent = JSON.stringify(await api("/api/telegram/stop", { method: "POST", body: "{}" }), null, 2); });

  // Initial boot
  loadOverview();
  loadHistory();
  loadVoiceId();
  setInterval(loadOverview, 15000);
})();
