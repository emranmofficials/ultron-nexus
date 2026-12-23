(() => {
  const $ = (id) => document.getElementById(id);
  let lang = localStorage.getItem("ultron_ui_lang") || "bn";
  let view = "voice";
  let mode = "Assistant";
  let vs = "idle"; // idle | connecting | listening | speaking | error
  let liveActive = false;
  let muted = false;
  let scribeRunning = false;
  let honorific = "Boss";
  let userGender = "male";
  let aiName = "ULTRON";
  let aiGender = "male";
  let aiVoice = "Charon";
  let apiConfigured = false;
  let factCount = 0;
  let currentSessionId = localStorage.getItem("ultron_session_id") || "default";
  let themePreset = localStorage.getItem("ultron_theme") || "obsidian";
  let fontScale = Number(localStorage.getItem("ultron_fs") || "1");
  let cfgFlags = { offline_mode: false, auto_memory: true, phone_control: true };
  let cbSeq = 0;
  const THEMES = {
    obsidian: { name: "Obsidian Ruby", bg: "#060609", ac: "#e11d48", soft: "#fb7185", aura: "rgba(225,29,72,0.28)", tint: "rgba(225,29,72,0.11)" },
    amoled:   { name: "AMOLED Pure",   bg: "#000000", ac: "#e11d48", soft: "#fb7185", aura: "rgba(225,29,72,0.22)", tint: "rgba(225,29,72,0.09)" },
    ocean:    { name: "Midnight Ocean",bg: "#05070e", ac: "#0ea5e9", soft: "#7dd3fc", aura: "rgba(14,165,233,0.26)", tint: "rgba(14,165,233,0.11)" },
    emerald:  { name: "Emerald Carbon",bg: "#040a08", ac: "#10b981", soft: "#6ee7b7", aura: "rgba(16,185,129,0.26)", tint: "rgba(16,185,129,0.11)" },
    amber:    { name: "Amber Dusk",    bg: "#090704", ac: "#f59e0b", soft: "#fcd34d", aura: "rgba(245,158,11,0.26)", tint: "rgba(245,158,11,0.11)" },
  };
  function applyTheme(key, fs) {
    const k = THEMES[key] ? key : "obsidian";
    themePreset = k;
    if (typeof fs === "number" && fs >= 0.85 && fs <= 1.25) fontScale = fs;
    const th = THEMES[k], rs = document.documentElement.style;
    rs.setProperty("--bg", th.bg);
    rs.setProperty("--fs", String(fontScale));
    if (mode === "Assistant") {
      rs.setProperty("--accent", th.ac);
      rs.setProperty("--accent-soft", th.soft);
      rs.setProperty("--aura", th.aura);
      rs.setProperty("--tint", th.tint);
    }
    const vt = $("valThemeName");
    if (vt) vt.textContent = th.name.split(" ")[0];
    localStorage.setItem("ultron_theme", k);
    localStorage.setItem("ultron_fs", String(fontScale));
  }
  const VOICES = {
    male: ["Charon", "Puck", "Fenrir", "Orus"],
    female: ["Kore", "Aoede", "Leda", "Zephyr"],
  };
  let tt = null;
  const pendingCbs = {};

  const ownerKey = () => localStorage.getItem("ultron_owner_key") || "";
  const esc = (s) => String(s == null ? "" : s)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");

  const toast = (m) => {
    const el = $("toast"); el.textContent = m; el.classList.add("show");
    clearTimeout(tt); tt = setTimeout(() => el.classList.remove("show"), 2300);
  };

  const MODES = {
    Assistant: { ac: "#e11d48", soft: "#fb7185", aura: "rgba(225,29,72,0.30)", tint: "rgba(225,29,72,0.12)", c: [[225,29,72],[251,113,133],[136,19,55],[255,228,230]] },
    Partner:   { ac: "#0ea5e9", soft: "#7dd3fc", aura: "rgba(14,165,233,0.28)", tint: "rgba(14,165,233,0.12)", c: [[14,165,233],[125,211,252],[30,58,138],[224,242,254]] },
    Zen:       { ac: "#14b8a6", soft: "#5eead4", aura: "rgba(20,184,166,0.26)", tint: "rgba(20,184,166,0.11)", c: [[20,184,166],[94,234,212],[17,94,89],[204,251,241]] },
    Hype:      { ac: "#f59e0b", soft: "#fcd34d", aura: "rgba(245,158,11,0.28)", tint: "rgba(245,158,11,0.12)", c: [[245,158,11],[252,211,77],[146,64,14],[254,243,199]] },
  };

  const I18N = {
    bn: {
      eyebrow: "ব্রিফিং প্রস্তুত", greet: (n) => `হাই, ${n}`,
      modes: { Assistant: "সহকারী", Partner: "পার্টনার", Zen: "জেন", Hype: "হাইপ" },
      idle: { Assistant: "শুধু বলুন, আমি শুনছি", Partner: "চলুন একসাথে ভাবনা সাজাই", Zen: "শান্ত হোন, ধীরে কথা বলুন", Hype: "আজ দারুণ কিছু করা যাক!" },
      pill: { idle: "বলতে ট্যাপ করুন", connecting: "সংযোগ হচ্ছে...", listening: "শুনছি...", speaking: "বলছি...", error: "আবার চেষ্টা করুন" },
      privacy: "সেশন থামালেই মাইক বন্ধ হয়।",
      chatPh: "Ultron-কে লিখুন...", date: "আজ",
      welcome: "হাই! আমি Ultron — আপনার ফোনের কাজ, নোট, রিমাইন্ডার বা গভীর বিশ্লেষণের জন্য শুধু বলুন বা লিখুন।",
      spaceSub: "নোট, মেমোরি ও রিমাইন্ডার", focus: "আজকের ফোকাস",
      notes: "দ্রুত নোট", rem: "রিমাইন্ডার", mem: "মেমোরি", dev: "ডিভাইস",
      navChat: "চ্যাট", navSpace: "স্পেস",
      drNew: "নতুন চ্যাট", drTrans: "লাইভ ট্রান্সলেট", drBackup: "ডেটা ব্যাকআপ ও রিস্টোর",
      drLang: "ভাষা", drCfg: "API ও উন্নত সেটিংস", drPriv: "প্রাইভেসি ও ভয়েস আইডি",
      secUser: "User Profile", secAi: "Assistant", secConn: "Connection & API",
      secMem: "Memory & Context", secDev: "Device & Control", secPerms: "Permissions", secSys: "App & System",
      lblUserName: "ইউজারের নাম", lblUserGender: "লিঙ্গ",
      lblAiName: "অ্যাসিস্ট্যান্ট নাম", lblAiGender: "কণ্ঠের ধরন", lblAiVoice: "কণ্ঠ (Voice)", lblAiMode: "মোড",
      lblOffline: "অফলাইন / লোকাল মোড", lblSavedFacts: "সেভড ফ্যাক্টস",
      lblAutoMem: "অটো-লার্নিং মেমোরি", lblResetMem: "মেমোরি রিসেট",
      lblPhoneCtrl: "ফোন কন্ট্রোল", lblRoutines: "রুটিন ও শিডিউল", lblLogs: "অ্যাক্টিভিটি লগ",
      lblTheme: "থিম ও ডিসপ্লে", lblUpdate: "অ্যাপ আপডেট ও ইনস্টল",
      male: "ছেলে", female: "মেয়ে",
      pMic: "মাইক্রোফোন", pCam: "ক্যামেরা ভিশন", pNot: "নোটিফিকেশন",
      pLoc: "লোকেশন", pScr: "স্ক্রিন রিডিং", pCon: "কন্টাক্টস", pBri: "সিস্টেম সেটিংস", pNrd: "নোটিফিকেশন রিডার",
      saved: "সংরক্ষিত হয়েছে", del: "মুছুন", done: "সম্পন্ন", edit: "এডিট", undo: "আনডু",
      working: "কাজ করছি...", copied: "কপি হয়েছে",
    },
    en: {
      eyebrow: "Briefing ready", greet: (n) => `Hi, ${n}`,
      modes: { Assistant: "Assistant", Partner: "Partner", Zen: "Zen", Hype: "Hype" },
      idle: { Assistant: "Just speak, I'm listening", Partner: "Let's think it through together", Zen: "Breathe, speak calmly", Hype: "Let's build something awesome!" },
      pill: { idle: "Tap to speak", connecting: "Connecting...", listening: "Listening...", speaking: "Speaking...", error: "Try again" },
      privacy: "Mic stops immediately when session ends.",
      chatPh: "Message Ultron...", date: "Today",
      welcome: "Hi! I'm Ultron — just speak or write for phone controls, notes, reminders, or deep analysis.",
      spaceSub: "Notes, memories & schedule", focus: "Today's Focus",
      notes: "Quick Notes", rem: "Reminders", mem: "Memories", dev: "Device",
      navChat: "Chat", navSpace: "Space",
      drNew: "New conversation", drTrans: "Live translate", drBackup: "Backup & restore",
      drLang: "Language", drCfg: "API & advanced", drPriv: "Privacy & Voice ID",
      secUser: "User Profile", secAi: "Assistant", secConn: "Connection & API",
      secMem: "Memory & Context", secDev: "Device & Control", secPerms: "Permissions", secSys: "App & System",
      lblUserName: "User name", lblUserGender: "Gender",
      lblAiName: "Assistant name", lblAiGender: "Voice gender", lblAiVoice: "Voice", lblAiMode: "Mode",
      lblOffline: "Offline / Local mode", lblSavedFacts: "Saved facts",
      lblAutoMem: "Auto-learning memory", lblResetMem: "Reset memory",
      lblPhoneCtrl: "Phone control", lblRoutines: "Routines & schedule", lblLogs: "Activity log",
      lblTheme: "Theme & display", lblUpdate: "App update & install",
      male: "Male", female: "Female",
      pMic: "Microphone", pCam: "Camera vision", pNot: "Notifications",
      pLoc: "Location", pScr: "Screen reading", pCon: "Contacts", pBri: "System settings", pNrd: "Notification reader",
      saved: "Saved", del: "Delete", done: "Done", edit: "Edit", undo: "Undo",
      working: "Working on it...", copied: "Copied",
    },
  };
  const tr = () => I18N[lang] || I18N.bn;

  // ---------- Native Bridge ----------
  window.onNativeCallback = (id, jsonStr) => {
    const fn = pendingCbs[id]; if (!fn) return; delete pendingCbs[id];
    try { fn.resolve(JSON.parse(jsonStr)); } catch (e) { fn.reject(e); }
  };
  function bridge(action, payload = {}) {
    return new Promise((resolve, reject) => {
      if (!window.UltronAndroid) return reject(new Error("Bridge unavailable"));
      const id = "cb_" + (++cbSeq);
      pendingCbs[id] = { resolve, reject };
      window.UltronAndroid.callAsync(id, action, JSON.stringify(Object.assign({ owner_key: ownerKey() }, payload)));
    });
  }

  // ---------- Native Callbacks ----------
  window.onNativeVoice = (t) => { if (t) sendMsg(t, true); };
  window.onNativeToast = (m) => { if (m) toast(m); loadSpace(); };
  window.onPermissionsChanged = () => { loadPermissions(); };
  window.onNativeNavigate = (v) => { if (v === "chat" || v === "voice" || v === "space") go(v); };
  window.onNativeOpenUpdater = () => { closeD(); openUpdater(); };
  let activeStreamEl = null;
  let activeStreamText = "";
  window.onChatChunk = (chunk) => {
    if (!chunk || !activeStreamEl) return;
    activeStreamText += chunk;
    activeStreamEl.textContent = activeStreamText;
    const w = $("msgs"); if (w) w.scrollTop = w.scrollHeight;
  };
  let lastUpdateInfo = null;
  let downloadedUpdateFile = null;
  let dismissedUpdateVer = sessionStorage.getItem("ultron_dismissed_upd") || "";

  window.onUpdateProgress = (pct, done, total) => {
    const bar = $("updBar"), txt = $("updProgTxt");
    const mBar = $("updMBar"), mTxt = $("updMStatus");
    const mb = (n) => (n / (1024 * 1024)).toFixed(2) + " MB";
    const label = pct >= 0 ? `${pct}% · ${mb(done)} / ${mb(total)}` : `${mb(done)}`;
    if (bar && pct >= 0) bar.style.width = `${pct}%`;
    if (mBar && pct >= 0) mBar.style.width = `${pct}%`;
    if (txt) txt.textContent = label;
    if (mTxt) mTxt.textContent = lang === "bn" ? `ডাউনলোড হচ্ছে: ${label}` : `Downloading: ${label}`;
  };

  window.onInstallStatus = (status, message) => {
    if (message) toast(message);
    const mTxt = $("updMStatus");
    const mBtn = $("updMInstall");
    if (mTxt && message) mTxt.textContent = message;
    if (status === "error" && mBtn) {
      mBtn.disabled = false;
      mBtn.textContent = lang === "bn" ? "আবার চেষ্টা করুন" : "Retry install";
    } else if (status === "success" && $("updModal")) {
      $("updModal").classList.add("hidden");
    }
  };

  function showUpdateModal(info) {
    if (!info || !info.updateAvailable) return;
    lastUpdateInfo = info;
    const modal = $("updModal");
    if (!modal) return;
    const mb = info.size ? ` · ${(info.size / (1024 * 1024)).toFixed(1)} MB` : "";
    $("updMTitle").textContent = lang === "bn" ? `নতুন আপডেট · v${info.remoteVersion}` : `New Update · v${info.remoteVersion}`;
    $("updMMeta").textContent = `v${info.currentVersion} → v${info.remoteVersion}${mb}`;
    $("updMNotes").textContent = (info.notes || (lang === "bn" ? "পারফরম্যান্স ও ফিচার উন্নতি।" : "Improvements and bug fixes.")).slice(0, 600);
    $("updMLater").onclick = () => {
      dismissedUpdateVer = info.remoteVersion || "";
      sessionStorage.setItem("ultron_dismissed_upd", dismissedUpdateVer);
      modal.classList.add("hidden");
    };
    const btn = $("updMInstall");
    modal.classList.remove("hidden");

    const runInstall = async () => {
      if (!downloadedUpdateFile) return;
      btn.disabled = true;
      $("updMStatus").textContent = lang === "bn" ? "ইনস্টলার চালু হচ্ছে..." : "Launching installer...";
      const inst = await bridge("update_install_file", { file: downloadedUpdateFile });
      if (!inst.ok) {
        btn.disabled = false;
        btn.textContent = inst.needs_permission ? (lang === "bn" ? "অনুমতি দিয়ে আবার চাপুন" : "Allow & Retry") : (lang === "bn" ? "আবার চেষ্টা করুন" : "Retry");
        $("updMStatus").textContent = inst.error || "Install failed";
        toast(inst.error || "Install failed");
      } else {
        btn.disabled = false;
        btn.textContent = lang === "bn" ? "ইনস্টল নিশ্চিত করুন" : "Confirm install";
        $("updMStatus").textContent = lang === "bn" ? "Android ইনস্টল ডায়ালগে 'Update' চাপুন।" : "Tap 'Update' in the system dialog.";
      }
    };

    if (info.cached && info.cachedFile) {
      downloadedUpdateFile = info.cachedFile;
      $("updMBar").style.width = "100%";
      $("updMStatus").textContent = lang === "bn" ? "আপডেট ডাউনলোড করা আছে — ইনস্টলের জন্য প্রস্তুত!" : "Update downloaded — ready to install!";
      btn.disabled = false;
      btn.textContent = lang === "bn" ? "এখনই ইনস্টল করুন" : "Install now";
      btn.onclick = runInstall;
      return;
    }

    // Auto-download immediately in background
    downloadedUpdateFile = null;
    $("updMBar").style.width = "0%";
    $("updMStatus").textContent = lang === "bn" ? "অটো-ডাউনলোড শুরু হচ্ছে..." : "Auto-downloading update...";
    btn.disabled = true;
    btn.textContent = lang === "bn" ? "ডাউনলোড হচ্ছে..." : "Downloading...";

    bridge("update_download", {
      apk_url: info.apkUrl,
      version: info.remoteVersion,
      size: info.size || 0,
      sha256: info.sha256 || "",
    }).then((dl) => {
      if (!dl || !dl.ok) {
        $("updMStatus").textContent = (dl && dl.error) ? dl.error : "Download failed";
        btn.disabled = false;
        btn.textContent = lang === "bn" ? "আবার ডাউনলোড" : "Retry download";
        btn.onclick = () => showUpdateModal(info);
        return;
      }
      downloadedUpdateFile = dl.file;
      $("updMBar").style.width = "100%";
      $("updMStatus").textContent = lang === "bn" ? "ডাউনলোড সম্পন্ন — ইনস্টলের জন্য প্রস্তুত!" : "Download complete — ready to install!";
      btn.disabled = false;
      btn.textContent = lang === "bn" ? "এখনই ইনস্টল করুন" : "Install now";
      btn.onclick = runInstall;
    }).catch((e) => {
      $("updMStatus").textContent = String(e || "Download error");
      btn.disabled = false;
      btn.textContent = lang === "bn" ? "আবার ডাউনলোড" : "Retry download";
      btn.onclick = () => showUpdateModal(info);
    });
  }
  window.onOwnerUnlocked = () => { localStorage.removeItem("ultron_owner_key"); toast(lang === "bn" ? "লক খোলা হয়েছে" : "Unlocked"); loadPermissions(); };
  window.onNativeShared = (t) => { if (t) { go("chat"); sendMsg(t, false); } };
  window.onNativePhotoResult = (jsonStr) => {
    try {
      const res = JSON.parse(jsonStr); go("chat");
      addBubble("u", lang === "bn" ? "📷 [ছবি পাঠানো হয়েছে]" : "📷 [Photo sent]");
      if (res.reply) { addBubble("a", res.reply); if (!muted && !liveActive && window.UltronAndroid) window.UltronAndroid.speak(res.reply); }
    } catch (_) {}
  };
  window.onNativeFileResult = (jsonStr) => {
    try {
      const res = JSON.parse(jsonStr); go("chat");
      addBubble("u", lang === "bn" ? "📎 [ফাইল সংযুক্ত]" : "📎 [File attached]");
      if (res.reply) { addBubble("a", res.reply); if (!muted && !liveActive && window.UltronAndroid) window.UltronAndroid.speak(res.reply); }
    } catch (_) {}
  };
  window.onScribeState = (active, preview) => {
    scribeRunning = !!active;
    const b = $("shNoteScribe");
    if (b) b.textContent = scribeRunning ? (lang === "bn" ? "⏹ থামান ও সামারি" : "⏹ Stop & Save") : (lang === "bn" ? "🎙 ভয়েস নোট" : "🎙 Voice Note");
    if (preview && $("shNoteBody")) $("shNoteBody").value = preview;
  };
  window.onScribeDone = (ok, msg) => {
    scribeRunning = false; if (msg) toast(msg);
    if (ok) { loadSpace(); if ($("sheet").classList.contains("open")) openNotes(); }
  };
  window.onLiveState = (state, note) => {
    if (state === "connecting" || state === "setup") { liveActive = true; setVS("connecting", tr().pill.connecting); }
    else if (state === "live") { liveActive = true; setVS("listening", tr().pill.listening); }
    else if (state === "error") { liveActive = false; setVS("error", note || tr().pill.error); if (note) toast(note); }
    else { liveActive = false; setVS("idle", tr().idle[mode]); }
  };
  window.onTtsState = (sp) => { if (liveActive) setVS(sp ? "speaking" : "listening"); };
  window.onLiveTranscript = (role, txt) => {
    if (!txt) return;
    addBubble(role === "user" ? "u" : "a", txt);
    $("caption").textContent = txt.length > 92 ? txt.slice(0, 92) + "…" : txt;
  };
  window.onLiveAgent = (_a, _t, st) => { if (st === "working") $("caption").textContent = tr().working; };
  window.onWakeState = (active, note) => {
    const el = $("tg-wake_word");
    if (el) el.classList.toggle("on", !!active);
    if (note) toast(note);
  };

  // ---------- UI Helpers ----------
  function applyMode(m, idx) {
    mode = MODES[m] ? m : "Assistant";
    const c = (mode === "Assistant" && THEMES[themePreset]) ? THEMES[themePreset] : MODES[mode];
    const rs = document.documentElement.style;
    rs.setProperty("--accent", c.ac); rs.setProperty("--accent-soft", c.soft);
    rs.setProperty("--aura", c.aura); rs.setProperty("--tint", c.tint);
    if (typeof idx === "number") $("segThumb").style.transform = `translateX(${idx * 100}%)`;
    document.querySelectorAll(".seg-btn").forEach((b) => b.classList.toggle("active", b.dataset.m === mode));
    if (vs === "idle") $("caption").textContent = tr().idle[mode];
  }

  function applyIdentityUI() {
    const t = tr();
    const cleanAi = (aiName || "ULTRON").trim().toUpperCase();
    $("topWordmarkText").textContent = cleanAi;
    $("drawerBrandName").textContent = cleanAi;
    $("valUserName").textContent = honorific;
    $("valAiName").textContent = aiName || "ULTRON";
    $("valAiVoice").textContent = aiVoice;
    $("valAiMode").textContent = t.modes[mode] || mode;
    $("valFactCount").textContent = lang === "bn" ? `${factCount} টি` : `${factCount}`;
    $("valApiStatus").textContent = apiConfigured ? (lang === "bn" ? "সংযুক্ত" : "Configured") : (lang === "bn" ? "নেই" : "Missing");
    document.querySelectorAll("#userGenderSeg button").forEach((b) => b.classList.toggle("active", b.dataset.g === userGender));
    document.querySelectorAll("#aiGenderSeg button").forEach((b) => b.classList.toggle("active", b.dataset.ag === aiGender));
    ["offline_mode", "auto_memory", "phone_control"].forEach((k) => {
      const el = $("tg-" + k);
      if (el) el.classList.toggle("on", !!cfgFlags[k]);
    });
  }

  function applyLang() {
    const t = tr();
    document.documentElement.lang = lang;
    $("eyebrow").textContent = t.eyebrow;
    $("greeting").textContent = t.greet(honorific);
    $("privacyText").textContent = t.privacy;
    $("chatInp").placeholder = t.chatPh;
    $("dateChip").textContent = t.date;
    $("spaceSub").textContent = t.spaceSub;
    $("focusLabel").textContent = t.focus;
    $("wsNotesLabel").textContent = t.notes;
    $("wsRemLabel").textContent = t.rem;
    $("wsMemLabel").textContent = t.mem;
    $("wsDevLabel").textContent = t.dev;
    $("navChat").textContent = t.navChat;
    $("navSpace").textContent = t.navSpace;
    $("secUser").textContent = t.secUser;
    $("secAi").textContent = t.secAi;
    $("secConn").textContent = t.secConn;
    $("secMem").textContent = t.secMem;
    $("secDev").textContent = t.secDev;
    $("secPerms").textContent = t.secPerms;
    $("secSys").textContent = t.secSys;
    $("lblUserName").textContent = t.lblUserName;
    $("lblUserGender").textContent = t.lblUserGender;
    $("lblAiName").textContent = t.lblAiName;
    $("lblAiGender").textContent = t.lblAiGender;
    $("lblAiVoice").textContent = t.lblAiVoice;
    $("lblAiMode").textContent = t.lblAiMode;
    $("lblOffline").textContent = t.lblOffline;
    $("lblSavedFacts").textContent = t.lblSavedFacts;
    $("lblAutoMem").textContent = t.lblAutoMem;
    $("lblResetMem").textContent = t.lblResetMem;
    $("lblPhoneCtrl").textContent = t.lblPhoneCtrl;
    $("lblRoutines").textContent = t.lblRoutines;
    $("lblLogs").textContent = t.lblLogs;
    $("lblTheme").textContent = t.lblTheme;
    if ($("lblUpdate")) $("lblUpdate").textContent = t.lblUpdate;
    $("drNew").textContent = t.drNew;
    $("drTrans").textContent = t.drTrans;
    $("drBackup").textContent = t.drBackup;
    $("drLang").textContent = t.drLang;
    $("drPriv").textContent = t.drPriv;
    $("pMicLbl").textContent = t.pMic;
    $("pCamLbl").textContent = t.pCam;
    $("pNotLbl").textContent = t.pNot;
    $("pLocLbl").textContent = t.pLoc;
    $("pScrLbl").textContent = t.pScr;
    $("pConLbl").textContent = t.pCon;
    $("pBriLbl").textContent = t.pBri;
    if ($("pNrdLbl")) $("pNrdLbl").textContent = t.pNrd;
    document.querySelectorAll("#userGenderSeg button").forEach((b) => b.textContent = b.dataset.g === "female" ? t.female : t.male);
    document.querySelectorAll("#aiGenderSeg button").forEach((b) => b.textContent = b.dataset.ag === "female" ? t.female : t.male);
    document.querySelectorAll(".seg-btn").forEach((b) => b.textContent = t.modes[b.dataset.m]);
    document.querySelectorAll("#langSeg button").forEach((b) => b.classList.toggle("active", b.dataset.l === lang));
    $("pillLabel").textContent = t.pill[vs] || t.pill.idle;
    if (vs === "idle") $("caption").textContent = t.idle[mode];
    applyIdentityUI();
  }

  function setVS(s, cap) {
    vs = s;
    const isLive = s === "connecting" || s === "listening" || s === "speaking";
    $("mainPill").classList.toggle("live", isLive);
    $("stopDot").classList.toggle("hidden", !isLive);
    $("privacyStrip").classList.toggle("hidden", !isLive);
    $("orbAmbient").classList.toggle("speaking", s === "speaking" || s === "listening");
    $("caption").classList.toggle("live", isLive);
    $("pillLabel").textContent = tr().pill[s] || tr().pill.idle;
    if (cap) $("caption").textContent = cap;
  }

  function go(v) {
    view = v;
    ["voice", "chat", "space"].forEach((k) => $(k + "View").classList.toggle("hidden-v", k !== v));
    document.querySelectorAll(".dock-tab").forEach((b) => b.classList.toggle("active", b.dataset.nav === v));
    if (v === "space") loadSpace();
  }
  document.querySelectorAll(".dock-tab").forEach((b) => b.addEventListener("click", () => go(b.dataset.nav)));

  document.querySelectorAll(".seg-btn").forEach((b) => {
    b.addEventListener("click", () => {
      applyMode(b.dataset.m, Number(b.dataset.idx));
      bridge("set_ui_mode", { mode: b.dataset.m }).catch(() => {});
      if (window.UltronAndroid) window.UltronAndroid.haptic(18);
    });
  });

  const toggleLive = () => {
    if (!window.UltronAndroid) return;
    window.UltronAndroid.haptic(28);
    window.UltronAndroid.setLiveMode(!liveActive);
  };
  $("orbBtn").addEventListener("click", toggleLive);
  $("mainPill").addEventListener("click", toggleLive);
  $("visionBtn").addEventListener("click", () => window.UltronAndroid && window.UltronAndroid.startCamera());
  $("muteBtn").addEventListener("click", () => {
    muted = !muted;
    $("muteBtn").classList.toggle("muted", muted);
    if (window.UltronAndroid) {
      if (window.UltronAndroid.setMuted) window.UltronAndroid.setMuted(muted);
      else if (muted) window.UltronAndroid.stopSpeak();
    }
    toast(muted ? (lang === "bn" ? "আউটপুট মিউট" : "Audio muted") : (lang === "bn" ? "অডিও চালু" : "Audio on"));
  });

  // ---------- Chat (Markdown + Multi-Thread + Search) ----------
  function renderMd(raw) {
    const blocks = [];
    let s = String(raw == null ? "" : raw).replace(/```([a-zA-Z0-9_-]*)\n?([\s\S]*?)```/g, (_, lg, code) => {
      const idx = blocks.push({ lg: lg || "code", code: code.replace(/\n$/, "") }) - 1;
      return `\u0000CODE${idx}\u0000`;
    });
    s = esc(s)
      .replace(/`([^`\n]+)`/g, '<code class="md-code">$1</code>')
      .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
      .replace(/\*([^*\n]+)\*/g, "<em>$1</em>")
      .replace(/(https?:\/\/[^\s<)"']+)/g, '<a class="md-link" data-url="$1" href="#">$1</a>');
    const lines = s.split("\n");
    let html = "", inUl = false;
    for (const ln of lines) {
      if (ln.match(/^#{1,3}\s+(.+)$/)) {
        if (inUl) { html += "</ul>"; inUl = false; }
        html += `<strong class="md-h">${ln.replace(/^#{1,3}\s+/, "")}</strong>`;
      } else if (ln.match(/^\s*[-*•]\s+(.+)$/)) {
        if (!inUl) { html += '<ul class="md-ul">'; inUl = true; }
        html += `<li>${ln.replace(/^\s*[-*•]\s+/, "")}</li>`;
      } else if (ln.match(/^\u0000CODE(\d+)\u0000$/)) {
        if (inUl) { html += "</ul>"; inUl = false; }
        const b = blocks[Number(RegExp.$1)];
        html += `<div class="md-pre-wrap"><div class="md-pre-hdr"><span>${esc(b.lg)}</span><button type="button" class="md-copy" data-cp="${RegExp.$1}">Copy</button></div><pre class="md-pre">${esc(b.code)}</pre></div>`;
      } else {
        if (inUl) { html += "</ul>"; inUl = false; }
        if (ln.trim()) html += `<p>${ln}</p>`;
      }
    }
    if (inUl) html += "</ul>";
    return { html: html || esc(raw), blocks };
  }
  function addBubble(role, txt) {
    const w = $("msgs"), d = document.createElement("div");
    d.className = role === "u" ? "msg-u" : "msg-a";
    if (role === "u") {
      d.textContent = txt;
    } else {
      const { html, blocks } = renderMd(txt);
      d.innerHTML = html + `<div class="msg-acts"><button type="button" class="msg-act-btn" data-say="1">🔊 ${lang === "bn" ? "শুনুন" : "Listen"}</button><button type="button" class="msg-act-btn" data-cpall="1">📋 ${lang === "bn" ? "কপি" : "Copy"}</button></div>`;
      d.querySelectorAll(".md-copy").forEach((btn) => {
        btn.addEventListener("click", (ev) => {
          ev.stopPropagation();
          const b = blocks[Number(btn.dataset.cp)];
          if (b) { bridge("phone_action", { kind: "copy", value: b.code }).catch(() => {}); toast(tr().copied); }
        });
      });
      const sayBtn = d.querySelector("[data-say]");
      if (sayBtn) sayBtn.addEventListener("click", (ev) => {
        ev.stopPropagation();
        if (window.UltronAndroid) window.UltronAndroid.speak(txt);
      });
      const cpBtn = d.querySelector("[data-cpall]");
      if (cpBtn) cpBtn.addEventListener("click", (ev) => {
        ev.stopPropagation();
        bridge("phone_action", { kind: "copy", value: txt }).catch(() => {});
        toast(tr().copied);
      });
      d.querySelectorAll("[data-url]").forEach((a) => {
        a.addEventListener("click", (ev) => {
          ev.preventDefault(); ev.stopPropagation();
          if (window.UltronAndroid && window.UltronAndroid.openBrowser) {
            window.UltronAndroid.openBrowser(a.dataset.url);
          }
        });
      });
    }
    w.appendChild(d); w.scrollTop = w.scrollHeight;
    return d;
  }
  async function loadChat(sid) {
    if (sid) { currentSessionId = sid; localStorage.setItem("ultron_session_id", sid); }
    const h = await bridge("chat_history", { session_id: currentSessionId });
    $("msgs").innerHTML = "";
    if (!h.messages || !h.messages.length) addBubble("a", tr().welcome);
    else h.messages.forEach((m) => addBubble(m.role === "user" ? "u" : "a", m.content));
  }
  async function startNewThread() {
    const r = await bridge("chat_session_new", { title: lang === "bn" ? "নতুন চ্যাট" : "New chat" });
    if (r && r.session_id) {
      currentSessionId = r.session_id;
      localStorage.setItem("ultron_session_id", currentSessionId);
    }
    await loadChat(currentSessionId);
    go("chat");
    toast(lang === "bn" ? "নতুন চ্যাট শুরু" : "New thread started");
  }
  async function openChatHistory() {
    const r = await bridge("chat_sessions");
    const list = r.sessions || [];
    const items = list.map((s) => `
      <div class="row-item" style="align-items:center">
        <div style="flex:1;cursor:pointer" data-sw="${esc(s.id)}"><strong>${esc(s.title)}</strong><p>${s.id === currentSessionId ? (lang === "bn" ? "বর্তমান" : "Active") : ""}</p></div>
        <button class="btn-del" data-ds="${esc(s.id)}">${tr().del}</button>
      </div>`).join("") || `<p class="hint">${lang === "bn" ? "এখনো কোনো চ্যাট থ্রেড নেই।" : "No saved threads yet."}</p>`;
    openS(lang === "bn" ? "চ্যাট হিস্টোরি ও সার্চ" : "Chat History & Search", `
      <div class="row-btns">
        <input id="chSearchInp" class="inp" style="flex:1" placeholder="${lang === "bn" ? "মেসেজ খুঁজুন..." : "Search messages..."}" />
        <button id="chSearchBtn" class="btn-sec">${lang === "bn" ? "খুঁজুন" : "Find"}</button>
      </div>
      <div id="chSearchOut"></div>
      <button id="chNewThr" class="btn-pri">+ ${lang === "bn" ? "নতুন থ্রেড" : "New Thread"}</button>
      ${items}
    `);
    $("chNewThr").onclick = () => { closeS(); startNewThread(); };
    $("chSearchBtn").onclick = async () => {
      const q = $("chSearchInp").value.trim(); if (!q) return;
      const sr = await bridge("chat_search", { query: q });
      const hits = sr.hits || [];
      $("chSearchOut").innerHTML = hits.map((h) => `
        <div class="row-item" style="cursor:pointer" data-sw="${esc(h.session_id)}">
          <div><strong>${esc(h.role)}</strong><p>${esc(String(h.content || "").slice(0, 110))}</p></div>
        </div>`).join("") || `<p class="hint">${lang === "bn" ? "কিছু পাওয়া যায়নি।" : "No matches found."}</p>`;
      $("chSearchOut").querySelectorAll("[data-sw]").forEach((el) => {
        el.onclick = () => { closeS(); loadChat(el.dataset.sw); go("chat"); };
      });
    };
    $("shBody").querySelectorAll("[data-sw]").forEach((el) => {
      el.onclick = () => { closeS(); loadChat(el.dataset.sw); go("chat"); };
    });
    $("shBody").querySelectorAll("[data-ds]").forEach((el) => {
      el.onclick = async () => {
        await bridge("chat_session_delete", { session_id: el.dataset.ds });
        if (el.dataset.ds === currentSessionId) { currentSessionId = "default"; localStorage.setItem("ultron_session_id", "default"); await loadChat("default"); }
        openChatHistory();
      };
    });
  }
  $("chatHistBtn").addEventListener("click", openChatHistory);
  $("chatNewBtn").addEventListener("click", startNewThread);
  async function sendMsg(txt, speakBack) {
    const clean = (txt || "").trim(); if (!clean) return;
    addBubble("u", clean);
    const typ = document.createElement("div");
    typ.className = "msg-a"; typ.innerHTML = '<span class="typing-dots"><i></i><i></i><i></i></span>';
    $("msgs").appendChild(typ); $("msgs").scrollTop = $("msgs").scrollHeight;
    activeStreamEl = typ; activeStreamText = "";
    try {
      const res = await bridge("chat", { message: clean });
      activeStreamEl = null; activeStreamText = "";
      typ.remove();
      if (!res.streamed && res.reply) {
        addBubble("a", res.reply);
        $("caption").textContent = res.reply.length > 92 ? res.reply.slice(0, 92) + "…" : res.reply;
        if (speakBack && !muted && !liveActive && window.UltronAndroid) window.UltronAndroid.speak(res.reply);
      }
      loadSpace();
    } catch (_) {
      activeStreamEl = null; activeStreamText = "";
      typ.remove();
      addBubble("a", lang === "bn" ? "দুঃখিত, সংযোগে সমস্যা হয়েছে।" : "Sorry, connection issue.");
    }
  }
  $("chatForm").addEventListener("submit", (e) => {
    e.preventDefault(); const v = $("chatInp").value; $("chatInp").value = ""; sendMsg(v, false);
  });
  $("chatMic").addEventListener("click", () => window.UltronAndroid && window.UltronAndroid.startVoice());
  $("attachBtn").addEventListener("click", () => {
    openS(lang === "bn" ? "সংযুক্ত করুন" : "Attach", `
      <div class="row-btns">
        <button id="aCam" class="btn-pri" style="flex:1">📷 ${lang === "bn" ? "ছবি" : "Snap"}</button>
        <button id="aGal" class="btn-sec" style="flex:1">🖼 ${lang === "bn" ? "গ্যালারি" : "Gallery"}</button>
        <button id="aFile" class="btn-sec" style="flex:1">📄 ${lang === "bn" ? "ফাইল" : "File"}</button>
      </div>
      <div class="row-btns">
        <button id="aLiveCam" class="btn-sec" style="flex:1">🎥 ${lang === "bn" ? "লাইভ ক্যামেরা" : "Live Camera"}</button>
        <button id="aScr" class="btn-sec" style="flex:1">🖥 ${lang === "bn" ? "স্ক্রিন শেয়ার" : "Screen"}</button>
        <button id="aWeb" class="btn-sec" style="flex:1">🌐 ${lang === "bn" ? "ব্রাউজার" : "Browser"}</button>
      </div>
    `);
    $("aCam").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.startCamera(); };
    $("aGal").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.pickGallery(); };
    $("aFile").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.pickFile(); };
    $("aLiveCam").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.toggleLiveCamera && window.UltronAndroid.toggleLiveCamera(); };
    $("aScr").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.toggleScreenShare(); };
    $("aWeb").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.openBrowser && window.UltronAndroid.openBrowser("https://duckduckgo.com"); };
  });

  // ---------- Space & Sheets ----------
  const openD = () => { $("dBg").classList.add("open"); $("drawer").classList.add("open"); $("drawer").setAttribute("aria-hidden", "false"); loadPermissions(); };
  const closeD = () => { $("dBg").classList.remove("open"); $("drawer").classList.remove("open"); $("drawer").setAttribute("aria-hidden", "true"); };
  const openS = (title, html) => { $("shTitle").textContent = title; $("shBody").innerHTML = html; $("sBg").classList.add("open"); $("sheet").classList.add("open"); $("sheet").setAttribute("aria-hidden", "false"); };
  const closeS = () => { $("sBg").classList.remove("open"); $("sheet").classList.remove("open"); $("sheet").setAttribute("aria-hidden", "true"); };

  async function loadPermissions() {
    try {
      const p = await bridge("permissions_status");
      ["mic", "camera", "notifications", "location", "screen", "contacts", "write_settings", "notif_reader", "wake_word"].forEach((k) => {
        const el = $("tg-" + k);
        if (el) el.classList.toggle("on", !!p[k]);
      });
    } catch (_) {}
  }

  document.querySelectorAll("[data-perm]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      await bridge("request_permission", { kind: btn.dataset.perm });
      setTimeout(loadPermissions, 350);
    });
  });

  document.querySelectorAll("[data-cfg]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const k = btn.dataset.cfg;
      cfgFlags[k] = !cfgFlags[k];
      btn.classList.toggle("on", cfgFlags[k]);
      const payload = {}; payload[k] = cfgFlags[k];
      await bridge("config_save", payload);
      const label = btn.previousElementSibling ? btn.previousElementSibling.textContent.trim() : k;
      toast(`${label}: ${cfgFlags[k] ? (lang === "bn" ? "চালু" : "On") : (lang === "bn" ? "বন্ধ" : "Off")}`);
    });
  });

  // 1. User Profile
  $("editUserNameBtn").addEventListener("click", () => {
    openS(lang === "bn" ? "ইউজারের নাম পরিবর্তন" : "Edit User Name",
      `<input id="tmpNameInp" class="inp" value="${esc(honorific)}" placeholder="${lang === "bn" ? "আপনার নাম লিখুন" : "Enter your name"}" />
       <button id="saveNameBtn" class="btn-pri">${lang === "bn" ? "সংরক্ষণ করুন" : "Save"}</button>`);
    $("saveNameBtn").onclick = async () => {
      const val = $("tmpNameInp").value.trim();
      if (val) {
        honorific = val;
        await bridge("config_save", { honorific });
        applyLang();
        toast(tr().saved);
      }
      closeS();
    };
  });

  document.querySelectorAll("#userGenderSeg button").forEach((b) => {
    b.addEventListener("click", async () => {
      userGender = b.dataset.g;
      applyIdentityUI();
      await bridge("config_save", { user_gender: userGender });
      toast(`${userGender === "female" ? tr().female : tr().male}`);
    });
  });

  // 2. Assistant
  $("editAiNameBtn").addEventListener("click", () => {
    openS(lang === "bn" ? "অ্যাসিস্ট্যান্টের নাম" : "Assistant Name",
      `<input id="tmpAiInp" class="inp" value="${esc(aiName)}" placeholder="ULTRON, ZOYA..." />
       <button id="saveAiBtn" class="btn-pri">${lang === "bn" ? "সংরক্ষণ করুন" : "Save"}</button>`);
    $("saveAiBtn").onclick = async () => {
      const val = $("tmpAiInp").value.trim();
      if (val) {
        aiName = val;
        await bridge("config_save", { ai_name: aiName });
        applyIdentityUI();
        toast(tr().saved);
      }
      closeS();
    };
  });

  document.querySelectorAll("#aiGenderSeg button").forEach((b) => {
    b.addEventListener("click", async () => {
      aiGender = b.dataset.ag;
      aiVoice = (VOICES[aiGender] || VOICES.male)[0];
      applyIdentityUI();
      await bridge("config_save", { ai_gender: aiGender, gemini_voice: aiVoice });
      toast(`${aiVoice} (${aiGender === "female" ? tr().female : tr().male})`);
    });
  });

  $("pickVoiceBtn").addEventListener("click", () => {
    const list = VOICES[aiGender] || VOICES.male;
    const html = list.map((v) => `
      <div class="row-item" data-vpick="${v}" style="cursor:pointer;align-items:center">
        <div><strong>${v}</strong><p>${aiGender === "male" ? (lang === "bn" ? "পুরুষ কণ্ঠ" : "Male voice") : (lang === "bn" ? "নারী কণ্ঠ" : "Female voice")}</p></div>
        <span class="radio-dot ${aiVoice === v ? "checked" : ""}"></span>
      </div>`).join("");
    openS(lang === "bn" ? "কণ্ঠ নির্বাচন করুন" : "Select Voice", html);
    $("shBody").querySelectorAll("[data-vpick]").forEach((row) => {
      row.onclick = async () => {
        aiVoice = row.dataset.vpick;
        await bridge("config_save", { gemini_voice: aiVoice });
        applyIdentityUI(); closeS(); toast(aiVoice);
      };
    });
  });

  $("pickModeBtn").addEventListener("click", () => {
    const keys = Object.keys(MODES);
    const html = keys.map((k) => `
      <div class="row-item" data-mpick="${k}" style="cursor:pointer;align-items:center">
        <div><strong>${esc(tr().modes[k])}</strong><p>${k}</p></div>
        <span class="radio-dot ${mode === k ? "checked" : ""}"></span>
      </div>`).join("");
    openS(lang === "bn" ? "মোড নির্বাচন করুন" : "Select Mode", html);
    $("shBody").querySelectorAll("[data-mpick]").forEach((row) => {
      row.onclick = () => {
        const k = row.dataset.mpick;
        applyMode(k, keys.indexOf(k));
        applyIdentityUI();
        bridge("set_ui_mode", { mode: k }).catch(() => {});
        closeS();
      };
    });
  });

  // 3. Connection & API
  $("editApiBtn").addEventListener("click", () => { closeD(); openSettings(); });

  // 4. Memory & Context
  $("savedFactsBtn").addEventListener("click", () => { closeD(); openMemories(); });
  $("resetMemoryBtn").addEventListener("click", () => {
    openS(lang === "bn" ? "মেমোরি রিসেট" : "Reset Memory", `
      <p class="hint">${lang === "bn" ? "আপনার সব সংরক্ষিত মেমোরি/ফ্যাক্ট মুছে যাবে। আপনি কি নিশ্চিত?" : "All saved memories/facts will be permanently cleared. Continue?"}</p>
      <div class="row-btns">
        <button id="rmCancel" class="btn-sec" style="flex:1">${lang === "bn" ? "বাতিল" : "Cancel"}</button>
        <button id="rmOk" class="btn-del" style="flex:1;padding:11px;font-size:13px">${lang === "bn" ? "সব মুছুন" : "Clear all"}</button>
      </div>
    `);
    $("rmCancel").onclick = closeS;
    $("rmOk").onclick = async () => {
      await bridge("memory_clear");
      factCount = 0; applyIdentityUI(); loadSpace(); closeS();
      toast(lang === "bn" ? "সকল মেমোরি রিসেট হয়েছে" : "All memories cleared");
    };
  });

  // 5. Device & Control
  async function openRoutines() {
    const r = await bridge("routines");
    const items = (r.routines || []).map((rt) => {
      const hh = String(rt.hour).padStart(2, "0"), mm = String(rt.minute).padStart(2, "0");
      return `<div class="row-item" style="align-items:center">
        <div style="flex:1"><strong>${esc(rt.title)}</strong><p>${hh}:${mm} · ${esc(rt.action_type)}</p></div>
        <button class="radio-toggle ${rt.enabled ? "on" : ""}" data-rtg="${rt.id}" data-rton="${rt.enabled ? 1 : 0}" aria-label="Toggle"></button>
        <button class="btn-del" data-rdel="${rt.id}">${tr().del}</button>
      </div>`;
    }).join("") || `<p class="hint">${lang === "bn" ? "কোনো রুটিন নেই।" : "No routines yet."}</p>`;
    openS(tr().lblRoutines, `
      <input id="rtTitle" class="inp" placeholder="${lang === "bn" ? "রুটিনের নাম (যেমন: সকালের ব্রিফিং)" : "Routine title"}" />
      <div class="row-btns">
        <input id="rtTime" type="time" class="inp" value="08:00" style="flex:1" />
        <select id="rtType" class="inp" style="flex:1">
          <option value="briefing">${lang === "bn" ? "ব্রিফিং" : "Briefing"}</option>
          <option value="silent">${lang === "bn" ? "সাইলেন্ট/ভাইব্রেট" : "Vibrate/Silent"}</option>
          <option value="reminder">${lang === "bn" ? "অ্যালার্ট" : "Alert"}</option>
        </select>
      </div>
      <div class="row-btns">
        <button id="rtAdd" class="btn-pri" style="flex:1">+ ${lang === "bn" ? "রুটিন যোগ করুন" : "Add routine"}</button>
        <button id="rtRems" class="btn-sec">${lang === "bn" ? "রিমাইন্ডার" : "Reminders"}</button>
      </div>
      ${items}
    `);
    $("rtRems").onclick = openReminders;
    $("rtAdd").onclick = async () => {
      const title = $("rtTitle").value.trim() || "Daily Routine";
      const [hh, mm] = ($("rtTime").value || "08:00").split(":").map((x) => parseInt(x, 10) || 0);
      await bridge("routine_add", { title, hour: hh, minute: mm, action_type: $("rtType").value });
      toast(tr().saved); openRoutines();
    };
    $("shBody").querySelectorAll("[data-rtg]").forEach((b) => {
      b.onclick = async () => {
        const next = b.dataset.rton !== "1";
        await bridge("routine_toggle", { id: Number(b.dataset.rtg), enabled: next });
        openRoutines();
      };
    });
    $("shBody").querySelectorAll("[data-rdel]").forEach((b) => {
      b.onclick = async () => { await bridge("routine_delete", { id: Number(b.dataset.rdel) }); openRoutines(); };
    });
  }
  $("routinesBtn").addEventListener("click", () => { closeD(); openRoutines(); });
  $("activityLogsBtn").addEventListener("click", async () => {
    closeD();
    try {
      const r = await bridge("audit");
      const items = (r.entries || []).slice(0, 25).map((l) => `
        <div class="row-item">
          <div><strong>${esc(l.action || "event")}</strong><p>${esc(l.preview || l.status || "")}</p></div>
        </div>`).join("") || `<p class="hint">${lang === "bn" ? "এখনো কোনো অ্যাক্টিভিটি নেই।" : "No activity recorded yet."}</p>`;
      openS(tr().lblLogs, items);
    } catch (_) {
      openS(tr().lblLogs, `<p class="hint">${lang === "bn" ? "লগ লোড করা যায়নি।" : "Could not load logs."}</p>`);
    }
  });

  // 7. App & System
  function openThemeSheet() {
    const thRows = Object.entries(THEMES).map(([k, v]) => `
      <div class="row-item" data-th="${k}" style="cursor:pointer;align-items:center">
        <div><strong>${esc(v.name)}</strong><p><span style="display:inline-block;width:10px;height:10px;border-radius:50%;background:${v.ac};vertical-align:middle;margin-right:6px"></span>${esc(v.bg)}</p></div>
        <span class="radio-dot ${themePreset === k ? "checked" : ""}"></span>
      </div>`).join("");
    openS(tr().lblTheme, `
      ${thRows}
      <div class="row-item" style="align-items:center">
        <div><strong>${lang === "bn" ? "ফন্ট সাইজ" : "Font size"}</strong></div>
        <div class="mini-seg" id="fsSeg">
          <button type="button" data-fs="0.92" class="${fontScale < 0.96 ? "active" : ""}">${lang === "bn" ? "ছোট" : "S"}</button>
          <button type="button" data-fs="1" class="${fontScale >= 0.96 && fontScale <= 1.05 ? "active" : ""}">${lang === "bn" ? "স্বাভাবিক" : "M"}</button>
          <button type="button" data-fs="1.12" class="${fontScale > 1.05 ? "active" : ""}">${lang === "bn" ? "বড়" : "L"}</button>
        </div>
      </div>
    `);
    $("shBody").querySelectorAll("[data-th]").forEach((row) => {
      row.onclick = () => { applyTheme(row.dataset.th, fontScale); toast(THEMES[row.dataset.th].name); openThemeSheet(); };
    });
    $("shBody").querySelectorAll("#fsSeg button").forEach((b) => {
      b.onclick = () => { applyTheme(themePreset, Number(b.dataset.fs)); openThemeSheet(); };
    });
  }
  $("themeBtn").addEventListener("click", openThemeSheet);
  $("newChatBtn").addEventListener("click", () => { closeD(); startNewThread(); });
  $("liveTransBtn").addEventListener("click", () => { closeD(); openTranslate(); });
  $("backupBtn").addEventListener("click", () => { closeD(); openBackup(); });
  $("privacyBtn").addEventListener("click", () => { closeD(); openPrivacy(); });
  async function openUpdater() {
    const [ver, cfg] = await Promise.all([bridge("app_version"), bridge("config_get")]);
    const vStr = `v${ver.versionName || "3.6.0"} (Build ${ver.versionCode || 17})`;
    const autoOn = cfg.auto_update_notify !== false;
    const defFeed = cfg.update_url || "https://api.github.com/repos/emranmofficials/ultron-nexus/releases/latest";
    if ($("valAppVer")) $("valAppVer").textContent = `v${ver.versionName || "3.6"}`;
    openS(tr().lblUpdate, `
      <div class="row-item" style="align-items:center">
        <div><strong>ULTRON AI · ${esc(vStr)}</strong><p>${ver.canInstall ? (lang === "bn" ? "ইনস্টল পারমিশন চালু আছে" : "Install permission enabled") : (lang === "bn" ? "ইনস্টলের আগে Unknown Apps অনুমতি দিন" : "Enable Unknown Apps permission to install")}</p></div>
        ${ver.canInstall ? "" : `<button id="updPermBtn" class="btn-sec">${lang === "bn" ? "চালু করুন" : "Enable"}</button>`}
      </div>
      <div class="row-item" style="align-items:center">
        <div style="flex:1"><strong>${lang === "bn" ? "আপডেট পুশ নোটিফিকেশন" : "Update push notifications"}</strong><p>${lang === "bn" ? "প্রতি ৬ ঘণ্টায় অটো-চেক করে জানাবে" : "Auto-checks every 6h and alerts you"}</p></div>
        <button type="button" id="updAutoTg" class="radio-toggle ${autoOn ? "on" : ""}" aria-label="Auto update notifications"></button>
      </div>
      <label class="field-label">${lang === "bn" ? "আপডেট ফিড URL (GitHub Releases API বা JSON)" : "Update Feed URL (GitHub Releases API or JSON)"}
        <input id="updUrl" class="inp" value="${esc(defFeed)}" placeholder="https://api.github.com/repos/user/repo/releases/latest" />
      </label>
      <div class="row-btns">
        <button id="updCheckBtn" class="btn-pri" style="flex:1">${lang === "bn" ? "আপডেট চেক করুন" : "Check for updates"}</button>
        <button id="updTestBtn" class="btn-sec">🔔 ${lang === "bn" ? "টেস্ট" : "Test"}</button>
      </div>
      <button id="updLocalBtn" class="btn-sec" style="width:100%">📦 ${lang === "bn" ? "লোকাল APK ফাইল থেকে ইনস্টল" : "Install local APK"}</button>
      <div id="updResult"></div>
    `);
    if ($("updPermBtn")) $("updPermBtn").onclick = () => window.UltronAndroid && window.UltronAndroid.openInstallSettings && window.UltronAndroid.openInstallSettings();
    $("updLocalBtn").onclick = () => window.UltronAndroid && window.UltronAndroid.pickLocalApk && window.UltronAndroid.pickLocalApk();
    $("updTestBtn").onclick = async () => { await bridge("update_test_notify"); toast(lang === "bn" ? "টেস্ট নোটিফিকেশন পাঠানো হয়েছে" : "Test notification sent"); };
    $("updAutoTg").onclick = async () => {
      const next = !$("updAutoTg").classList.contains("on");
      $("updAutoTg").classList.toggle("on", next);
      await bridge("config_save", { auto_update_notify: next });
      toast(next ? (lang === "bn" ? "আপডেট নোটিফিকেশন চালু" : "Update alerts enabled") : (lang === "bn" ? "আপডেট নোটিফিকেশন বন্ধ" : "Update alerts disabled"));
    };
    $("updCheckBtn").onclick = async () => {
      const url = $("updUrl").value.trim();
      if (url) await bridge("config_save", { update_url: url });
      $("updResult").innerHTML = `<p class="hint">${lang === "bn" ? "চেক করা হচ্ছে..." : "Checking..."}</p>`;
      const r = await bridge("update_check", { url });
      if (!r.ok) {
        $("updResult").innerHTML = `<p class="hint" style="color:#fb7185">${esc(r.error || "Failed")}</p>`;
        return;
      }
      if (!r.updateAvailable) {
        $("updResult").innerHTML = `<div class="row-item"><div><strong>✓ ${lang === "bn" ? "আপনি সর্বশেষ ভার্সনে আছেন" : "You are up to date"}</strong><p>Current: v${esc(r.currentVersion)}${r.remoteVersion ? ` · Latest: v${esc(r.remoteVersion)}` : ""}</p></div></div>`;
        return;
      }
      const mb = r.size ? ` · ${(r.size / (1024 * 1024)).toFixed(1)} MB` : "";
      $("updResult").innerHTML = `
        <div class="row-item" style="flex-direction:column;gap:8px">
          <div><strong>🎉 ${lang === "bn" ? "নতুন আপডেট পাওয়া গেছে" : "Update available"}: v${esc(r.remoteVersion)}${mb}</strong><p>${esc((r.notes || "").slice(0, 400))}</p></div>
          <div class="upd-bar-wrap"><div id="updBar" class="upd-bar"></div></div>
          <p id="updProgTxt" class="hint"></p>
          <button id="updDlBtn" class="btn-pri">${lang === "bn" ? "ডাউনলোড ও ইনস্টল করুন" : "Download & Install"}</button>
        </div>
      `;
      $("updDlBtn").onclick = async () => {
        closeS();
        showUpdateModal(r);
      };
    };
  }
  $("updateBtn").addEventListener("click", () => { closeD(); openUpdater(); });

  $("menuBtn").addEventListener("click", openD);
  $("dClose").addEventListener("click", closeD);
  $("dBg").addEventListener("click", closeD);
  $("shClose").addEventListener("click", closeS);
  $("sBg").addEventListener("click", closeS);
  $("notifBtn").addEventListener("click", openReminders);

  document.querySelectorAll("#langSeg button").forEach((b) => {
    b.addEventListener("click", () => {
      lang = b.dataset.l; localStorage.setItem("ultron_ui_lang", lang);
      bridge("config_save", { language: lang }).catch(() => {});
      applyLang(); loadSpace();
    });
  });

  async function loadSpace() {
    try {
      const [notes, mems, rems, tel] = await Promise.all([
        bridge("notes"), bridge("memories"), bridge("reminders"), bridge("device_telemetry"),
      ]);
      const nc = (notes.notes || []).length;
      const mc = (mems.memories || []).length;
      factCount = mc;
      applyIdentityUI();
      const allR = rems.reminders || [];
      const doneR = allR.filter((r) => r.done).length;
      const pendR = allR.filter((r) => !r.done);
      $("stNotesCount").textContent = nc;
      $("stRemCount").textContent = pendR.length;
      $("wsRemMeta").textContent = pendR.length ? (lang === "bn" ? `পরবর্তী: ${pendR[0].mins_left}মি` : `Next in ${pendR[0].mins_left}m`) : (lang === "bn" ? "কোনো বাকি নেই" : "All clear");
      $("wsMemMeta").textContent = lang === "bn" ? `${mc}টি সংরক্ষিত` : `${mc} saved`;
      $("wsDevMeta").textContent = `${tel.battery_pct}% · ${tel.network_type}`;
      $("notifPip").classList.toggle("hidden", pendR.length === 0);
      const pct = allR.length ? Math.round((doneR / allR.length) * 100) : 100;
      $("ringBadge").style.background = `conic-gradient(var(--accent) ${pct}%, rgba(255,255,255,0.08) 0)`;
      $("ringText").textContent = `${doneR}/${allR.length}`;
      $("focusHead").textContent = pendR.length ? pendR[0].message : (lang === "bn" ? "সব কাজ গুছানো আছে" : "All caught up");
      $("focusSub").textContent = lang === "bn"
        ? `ব্যাটারি ${tel.battery_pct}% (${tel.network_type}) · ${pendR.length}টি আসন্ন রিমাইন্ডার।`
        : `Battery ${tel.battery_pct}% (${tel.network_type}) · ${pendR.length} reminders remaining.`;
    } catch (_) {}
  }

  document.querySelectorAll(".b-card").forEach((c) => {
    c.addEventListener("click", () => {
      const w = c.dataset.ws;
      if (w === "notes") openNotes();
      if (w === "memories") openMemories();
      if (w === "reminders") openReminders();
      if (w === "device") openDevice();
    });
  });

  document.querySelectorAll("[data-act]").forEach((b) => {
    b.addEventListener("click", async () => {
      const a = b.dataset.act; closeD();
      if (a === "new") { await bridge("chat_clear"); loadChat(); go("chat"); toast(lang === "bn" ? "নতুন চ্যাট শুরু" : "New chat started"); }
      else if (a === "translate") openTranslate();
      else if (a === "screen") window.UltronAndroid && window.UltronAndroid.toggleScreenShare();
      else if (a === "backup") openBackup();
      else if (a === "ai-settings") openAiIdentitySheet();
      else if (a === "settings") openSettings();
      else if (a === "privacy") openPrivacy();
      else if (a === "about") openS("ULTRON AI", `<div class="row-item"><div><strong>ULTRON AI v3.0</strong><p>Flagship Edition · Gemini 4 Live Main Brain · Specialist background agents · Local Cerebro memory · Zero telemetry.</p></div></div>`);
    });
  });

  async function openNotes() {
    const r = await bridge("notes");
    const list = r.notes || [];
    const items = list.map((n) => `
      <div class="row-item">
        <div style="flex:1"><strong>${esc(n.title)}</strong><p>${esc(n.body)}</p></div>
        <div class="row-btns">
          <button class="btn-sec" data-en="${n.id}">${tr().edit}</button>
          <button class="btn-del" data-dn="${n.id}">${tr().del}</button>
        </div>
      </div>`).join("") || `<p class="hint">${lang === "bn" ? "কোনো নোট নেই।" : "No notes yet."}</p>`;
    openS(tr().notes, `
      <input id="shNoteId" type="hidden" value="" />
      <input id="shNoteTitle" class="inp" placeholder="${lang === "bn" ? "শিরোনাম" : "Title"}" />
      <textarea id="shNoteBody" rows="2" class="inp" placeholder="${lang === "bn" ? "লিখুন..." : "Write a note..."}"></textarea>
      <div class="row-btns">
        <button id="shNoteSave" class="btn-pri" style="flex:1">${lang === "bn" ? "সংরক্ষণ" : "Save"}</button>
        <button id="shNoteScribe" class="btn-sec">${scribeRunning ? (lang === "bn" ? "⏹ থামান" : "⏹ Stop") : (lang === "bn" ? "🎙 ভয়েস নোট" : "🎙 Voice")}</button>
        <button id="shNoteUndo" class="btn-sec">${tr().undo}</button>
      </div>${items}
    `);
    $("shNoteSave").onclick = async () => {
      const eid = Number($("shNoteId").value || 0);
      if (eid > 0) await bridge("note_update", { id: eid, title: $("shNoteTitle").value, body: $("shNoteBody").value });
      else await bridge("note_add", { title: $("shNoteTitle").value, body: $("shNoteBody").value });
      toast(tr().saved); openNotes(); loadSpace();
    };
    $("shNoteScribe").onclick = () => {
      if (!window.UltronAndroid) return;
      if (scribeRunning) { toast(lang === "bn" ? "সামারি হচ্ছে..." : "Summarizing..."); window.UltronAndroid.setScribe(false); }
      else { toast(lang === "bn" ? "রেকর্ড শুরু..." : "Recording..."); window.UltronAndroid.setScribe(true); }
    };
    $("shNoteUndo").onclick = async () => { const u = await bridge("undo"); toast(u.message || "OK"); openNotes(); loadSpace(); };
    $("shBody").querySelectorAll("[data-en]").forEach((b) => b.onclick = () => {
      const hit = list.find((x) => x.id === Number(b.dataset.en)); if (!hit) return;
      $("shNoteId").value = hit.id; $("shNoteTitle").value = hit.title; $("shNoteBody").value = hit.body;
    });
    $("shBody").querySelectorAll("[data-dn]").forEach((b) => b.onclick = async () => {
      await bridge("note_delete", { id: Number(b.dataset.dn) }); openNotes(); loadSpace();
    });
  }

  async function openMemories() {
    const r = await bridge("memories");
    const items = (r.memories || []).map((m) => `
      <div class="row-item"><p style="color:#fff;margin:0;flex:1">${esc(m.fact)}</p><button class="btn-del" data-dm="${m.id}">${tr().del}</button></div>`).join("") || `<p class="hint">No memories yet.</p>`;
    openS(tr().mem, `
      <input id="shMem" class="inp" placeholder="${lang === "bn" ? "কী মনে রাখতে বলবেন?" : "What should Ultron remember?"}" />
      <button id="shMemSave" class="btn-pri">${lang === "bn" ? "মনে রাখো" : "Save Memory"}</button>${items}
    `);
    $("shMemSave").onclick = async () => { await bridge("memory_add", { fact: $("shMem").value }); toast(tr().saved); openMemories(); loadSpace(); };
    $("shBody").querySelectorAll("[data-dm]").forEach((b) => b.onclick = async () => { await bridge("memory_delete", { id: Number(b.dataset.dm) }); openMemories(); loadSpace(); });
  }

  async function openReminders() {
    const r = await bridge("reminders");
    const items = (r.reminders || []).map((it) => `
      <div class="row-item">
        <div><strong>${esc(it.message)}</strong><p>${it.done ? tr().done : `${it.mins_left} min`}</p></div>
        <div class="row-btns">
          ${it.done ? "" : `<button class="btn-sec" data-drd="${it.id}">${tr().done}</button>`}
          <button class="btn-del" data-drx="${it.id}">×</button>
        </div>
      </div>`).join("") || `<p class="hint">${lang === "bn" ? "কোনো রিমাইন্ডার নেই।" : "No reminders yet."}</p>`;
    openS(tr().rem, `
      <input id="shRem" class="inp" placeholder="${lang === "bn" ? "কিসের রিমাইন্ডার?" : "Reminder text"}" />
      <input id="shMin" type="number" min="1" value="10" class="inp" placeholder="Minutes" />
      <button id="shRemSave" class="btn-pri">${lang === "bn" ? "রিমাইন্ডার সেট" : "Set Reminder"}</button>${items}
    `);
    $("shRemSave").onclick = async () => { await bridge("reminder_add", { message: $("shRem").value, minutes: Number($("shMin").value || 10) }); toast(tr().saved); openReminders(); loadSpace(); };
    $("shBody").querySelectorAll("[data-drd]").forEach((b) => b.onclick = async () => { await bridge("reminder_done", { id: Number(b.dataset.drd) }); openReminders(); loadSpace(); });
    $("shBody").querySelectorAll("[data-drx]").forEach((b) => b.onclick = async () => { await bridge("reminder_delete", { id: Number(b.dataset.drx) }); openReminders(); loadSpace(); });
  }

  async function openDevice() {
    const t = await bridge("device_telemetry");
    openS(tr().dev, `
      <div class="row-item"><div><strong>${esc(t.device)}</strong><p>Android ${esc(t.android)} · ${t.battery_pct}% ${t.charging ? "⚡" : ""} · ${t.network_type}</p></div></div>
      <div class="row-btns">
        <button id="dTo" class="btn-sec">🔦 Torch ON</button>
        <button id="dTf" class="btn-sec">🌑 Torch OFF</button>
        <button id="dMu" class="btn-sec">🔇 Mute</button>
        <button id="dVb" class="btn-sec">📳 Vibrate</button>
      </div>
      <label class="field-label">Volume (${t.volume_pct}%)<input id="dVol" type="range" min="0" max="100" value="${t.volume_pct}" /></label>
      <label class="field-label">Brightness (${t.brightness_pct}%)<input id="dBri" type="range" min="5" max="100" value="${t.brightness_pct}" /></label>
    `);
    $("dTo").onclick = () => bridge("phone_action", { kind: "torch_on" }).then((r) => toast(r.message));
    $("dTf").onclick = () => bridge("phone_action", { kind: "torch_off" }).then((r) => toast(r.message));
    $("dMu").onclick = () => bridge("phone_action", { kind: "volume_mute" }).then((r) => toast(r.message));
    $("dVb").onclick = () => bridge("phone_action", { kind: "ringer", value: "vibrate" }).then((r) => toast(r.message));
    $("dVol").onchange = (e) => bridge("phone_action", { kind: "volume_set", value: Number(e.target.value) }).then((r) => toast(r.message));
    $("dBri").onchange = (e) => bridge("phone_action", { kind: "brightness_set", value: Number(e.target.value) }).then((r) => toast(r.message));
  }

  function openTranslate() {
    openS(tr().drTrans, `
      <p class="hint">Gemini 4 Live Translate · real-time voice translation</p>
      <div class="row-btns"><button id="tEn" class="btn-pri" style="flex:1">বাংলা → English</button><button id="tBn" class="btn-sec" style="flex:1">English → বাংলা</button></div>
      <div class="row-btns"><button id="tAr" class="btn-sec" style="flex:1">→ العربية</button><button id="tHi" class="btn-sec" style="flex:1">→ हिन्दी</button><button id="tSt" class="btn-del">Stop</button></div>
    `);
    const run = (c) => { closeS(); go("voice"); window.UltronAndroid && window.UltronAndroid.startTranslate(c); };
    $("tEn").onclick = () => run("en"); $("tBn").onclick = () => run("bn");
    $("tAr").onclick = () => run("ar"); $("tHi").onclick = () => run("hi");
    $("tSt").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.setLiveMode(false); };
  }

  function openBackup() {
    openS(tr().drBackup, `
      <p class="hint">${lang === "bn" ? "নোট, মেমোরি ও রিমাইন্ডার JSON-এ সংরক্ষণ করুন। API কী কখনোই এক্সপোর্ট হয় না।" : "Exports notes, memories & reminders only. API keys are never exported."}</p>
      <div class="row-btns"><button id="bkE" class="btn-pri" style="flex:1">Export JSON</button><button id="bkI" class="btn-sec" style="flex:1">Import JSON</button></div>
    `);
    $("bkE").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.exportBackup(); };
    $("bkI").onclick = () => { closeS(); window.UltronAndroid && window.UltronAndroid.importBackup(); };
  }

  function openUserProfile() {
    const t = tr();
    openS(t.secUser, `
      <label class="field-label">${lang === "bn" ? "আপনার নাম" : "Your name"}<input id="upName" class="inp" value="${esc(honorific)}" /></label>
      <label class="field-label">${t.genderLbl}
        <select id="upGender" class="inp">
          <option value="male" ${userGender === "male" ? "selected" : ""}>${t.male}</option>
          <option value="female" ${userGender === "female" ? "selected" : ""}>${t.female}</option>
        </select>
      </label>
      <button id="upSave" class="btn-pri">${lang === "bn" ? "সংরক্ষণ করুন" : "Save"}</button>
    `);
    $("upSave").onclick = async () => {
      honorific = $("upName").value.trim() || "Boss";
      userGender = $("upGender").value;
      await bridge("config_save", { honorific, user_gender: userGender });
      applyLang(); toast(t.saved); closeS();
    };
  }

  function openAiIdentitySheet() {
    const t = tr();
    openS(t.secAi, `
      <label class="field-label">${lang === "bn" ? "AI অ্যাসিস্ট্যান্টের নাম" : "AI Assistant name"}<input id="aiNm" class="inp" value="${esc(aiName)}" /></label>
      <label class="field-label">${t.aiGenderLbl}
        <select id="aiGn" class="inp">
          <option value="male" ${aiGender === "male" ? "selected" : ""}>${t.male}</option>
          <option value="female" ${aiGender === "female" ? "selected" : ""}>${t.female}</option>
        </select>
      </label>
      <label class="field-label">${lang === "bn" ? "কণ্ঠ (Gemini 4 Live)" : "Voice (Gemini 4 Live)"}
        <select id="aiVc" class="inp">
          <option value="Charon" ${aiVoice === "Charon" ? "selected" : ""}>Charon (Male · Deep)</option>
          <option value="Fenrir" ${aiVoice === "Fenrir" ? "selected" : ""}>Fenrir (Male · Strong)</option>
          <option value="Puck" ${aiVoice === "Puck" ? "selected" : ""}>Puck (Male · Crisp)</option>
          <option value="Orus" ${aiVoice === "Orus" ? "selected" : ""}>Orus (Male · Firm)</option>
          <option value="Aoede" ${aiVoice === "Aoede" ? "selected" : ""}>Aoede (Female · Warm)</option>
          <option value="Kore" ${aiVoice === "Kore" ? "selected" : ""}>Kore (Female · Clear)</option>
          <option value="Leda" ${aiVoice === "Leda" ? "selected" : ""}>Leda (Female · Soft)</option>
          <option value="Zephyr" ${aiVoice === "Zephyr" ? "selected" : ""}>Zephyr (Female · Bright)</option>
        </select>
      </label>
      <button id="aiIdSave" class="btn-pri">${lang === "bn" ? "সংরক্ষণ করুন" : "Save"}</button>
    `);
    $("aiGn").onchange = () => {
      $("aiVc").value = $("aiGn").value === "female" ? "Aoede" : "Charon";
    };
    $("aiIdSave").onclick = async () => {
      aiName = $("aiNm").value.trim() || "ULTRON";
      aiGender = $("aiGn").value;
      aiVoice = $("aiVc").value;
      await bridge("config_save", { ai_name: aiName, ai_gender: aiGender, gemini_voice: aiVoice });
      applyIdentityUI(); toast(t.saved); closeS();
    };
  }

  async function openSettings() {
    const [c, o] = await Promise.all([bridge("config_get"), bridge("overview")]);
    openS(tr().drCfg, `
      <label class="field-label">${lang === "bn" ? "আপনার নাম" : "Your name"}<input id="sName" class="inp" value="${esc(c.honorific || "Boss")}" /></label>
      <label class="field-label">Gemini API Key (Gemini 4 Live)<input id="sGem" type="password" class="inp" value="${esc(c.gemini_key || "")}" placeholder="AIza..." /></label>
      <label class="field-label">${lang === "bn" ? "ভয়েস" : "Voice"}
        <select id="sVoice" class="inp">
          <option value="Charon" ${c.gemini_voice === "Charon" ? "selected" : ""}>Charon (Male · Deep)</option>
          <option value="Fenrir" ${c.gemini_voice === "Fenrir" ? "selected" : ""}>Fenrir (Male · Strong)</option>
          <option value="Puck" ${c.gemini_voice === "Puck" ? "selected" : ""}>Puck (Male · Crisp)</option>
          <option value="Orus" ${c.gemini_voice === "Orus" ? "selected" : ""}>Orus (Male · Firm)</option>
          <option value="Aoede" ${c.gemini_voice === "Aoede" ? "selected" : ""}>Aoede (Female · Warm)</option>
          <option value="Kore" ${c.gemini_voice === "Kore" ? "selected" : ""}>Kore (Female · Clear)</option>
          <option value="Leda" ${c.gemini_voice === "Leda" ? "selected" : ""}>Leda (Female · Soft)</option>
          <option value="Zephyr" ${c.gemini_voice === "Zephyr" ? "selected" : ""}>Zephyr (Female · Bright)</option>
        </select>
      </label>
      <label class="row-item" style="cursor:pointer;align-items:center">
        <div><strong>Wake Word ('Ultron' / 'আলট্রন')</strong><p>${lang === "bn" ? "ডাকলেই জেগে উঠবে" : "Hands-free trigger"}</p></div>
        <input id="sWake" type="checkbox" ${o.wake_word_enabled ? "checked" : ""} style="width:18px;height:18px;accent-color:var(--accent)" />
      </label>
      <details class="adv">
        <summary>${lang === "bn" ? "উন্নত (এজেন্ট ও ইন্টিগ্রেশন)" : "Advanced (Agents & Integrations)"}</summary>
        <div class="adv-inner">
          <input id="sNv" type="password" class="inp" value="${esc(c.nvidia_key || "")}" placeholder="NVIDIA API Key (nvapi-...)" />
          <input id="sOr" type="password" class="inp" value="${esc(c.openrouter_key || "")}" placeholder="OpenRouter API Key (sk-or-...)" />
          <input id="sOlU" class="inp" value="${esc(c.ollama_url || "http://127.0.0.1:11434")}" placeholder="Ollama URL" />
          <input id="sOlM" class="inp" value="${esc(c.ollama_model || "qwen3.5:2b")}" placeholder="Ollama Model" />
          <select id="sThink" class="inp">
            <option value="MINIMAL" ${c.gemini_thinking_level === "MINIMAL" ? "selected" : ""}>Thinking: MINIMAL</option>
            <option value="LOW" ${(c.gemini_thinking_level || "LOW") === "LOW" ? "selected" : ""}>Thinking: LOW</option>
            <option value="MEDIUM" ${c.gemini_thinking_level === "MEDIUM" ? "selected" : ""}>Thinking: MEDIUM</option>
            <option value="HIGH" ${c.gemini_thinking_level === "HIGH" ? "selected" : ""}>Thinking: HIGH</option>
          </select>
          <input id="sTgT" type="password" class="inp" value="${esc(c.tg_token || "")}" placeholder="Telegram Bot Token" />
          <input id="sTgC" class="inp" value="${esc(c.tg_chat_id || "")}" placeholder="Telegram Chat ID" />
          <input id="sPc" class="inp" value="${esc(c.server_url || "")}" placeholder="PC Companion URL" />
          <input id="sHaU" class="inp" value="${esc(c.ha_url || "")}" placeholder="Home Assistant URL" />
          <input id="sHaT" type="password" class="inp" value="${esc(c.ha_token || "")}" placeholder="Home Assistant Token" />
          <input id="sGh" type="password" class="inp" value="${esc(c.gh_token || "")}" placeholder="GitHub Token" />
          <div class="row-btns">
            <button id="sTestTg" type="button" class="btn-sec">Test Telegram</button>
            <button id="sTestPc" type="button" class="btn-sec">Test PC</button>
          </div>
        </div>
      </details>
      <button id="sSave" class="btn-pri">${lang === "bn" ? "সংরক্ষণ করুন" : "Save"}</button>
    `);
    $("sTestTg").onclick = async () => { const r = await bridge("tg_test"); toast(r.ok ? `TG OK: @${r.username}` : r.error); };
    $("sTestPc").onclick = async () => { const r = await bridge("pc_ping"); toast(r.ok ? `PC OK (${r.latency_ms}ms)` : r.error); };
    $("sSave").onclick = async () => {
      const wakeOn = $("sWake").checked;
      const r = await bridge("config_save", {
        honorific: $("sName").value.trim() || "Boss",
        gemini_key: $("sGem").value, gemini_voice: $("sVoice").value,
        gemini_live_model: "gemini-4-live", gemini_thinking_level: $("sThink").value,
        wake_word_enabled: wakeOn,
        nvidia_key: $("sNv").value, openrouter_key: $("sOr").value,
        ollama_url: $("sOlU").value.trim(), ollama_model: $("sOlM").value.trim(),
        tg_token: $("sTgT").value, tg_chat_id: $("sTgC").value.trim(),
        server_url: $("sPc").value.trim(),
        ha_url: $("sHaU").value.trim(), ha_token: $("sHaT").value, gh_token: $("sGh").value,
      });
      if (r.ok) {
        honorific = $("sName").value.trim() || "Boss";
        aiVoice = $("sVoice").value;
        apiConfigured = ($("sGem").value || "").trim().length > 0;
        applyLang(); if (window.UltronAndroid) window.UltronAndroid.setWakeMode(wakeOn);
        toast(tr().saved); closeS();
      } else toast(r.error || "Failed");
    };
  }

  async function openPrivacy() {
    const o = await bridge("overview");
    openS(tr().drPriv, `
      <p class="hint">${lang === "bn" ? "API কী, OTP ও কার্ড নম্বর ক্লাউডে যাওয়ার আগে স্বয়ংক্রিয়ভাবে লুকিয়ে রাখা হয়।" : "Secrets, OTPs & card numbers are automatically redacted before cloud calls."}</p>
      <div class="row-item"><div><strong>Owner Lock</strong><p>${o.owner_locked ? "Enabled" : "Off"}</p></div></div>
      <input id="pPin" type="password" class="inp" placeholder="PIN (min 4 chars)" />
      <div class="row-btns">
        <button id="pOn" class="btn-sec">Enable</button>
        <button id="pOff" class="btn-sec">Disable</button>
        <button id="pDev" class="btn-sec">Device Auth</button>
      </div>
      <div class="row-item"><div><strong>Voice ID</strong><p>${o.voice_enrolled ? "Enrolled" : "Not enrolled"}</p></div></div>
      <div class="row-btns">
        <button id="pEnr" class="btn-sec">🎙 Enroll (2s)</button>
        <button id="pVer" class="btn-sec">Verify</button>
        <button id="pClr" class="btn-del">Reset</button>
      </div>
      <label class="row-item" style="cursor:pointer;align-items:center">
        <div><strong>Voice ID Auto-Gate</strong><p>${lang === "bn" ? "সেন্সিটিভ কাজের আগে কণ্ঠ যাচাই" : "Require voice verify for sensitive actions"}</p></div>
        <input id="pVGate" type="checkbox" ${o.voice_id_gate ? "checked" : ""} style="width:18px;height:18px;accent-color:var(--accent)" />
      </label>
      <div class="row-item"><div><strong>Pilot Screen Control</strong><p>${o.pilot_enabled ? "Enabled" : "Off (optional)"}</p></div><button id="pAcc" class="btn-sec">Open</button></div>
      <div class="row-item"><div><strong>Contacts</strong><p>Dialer/SMS draft by name</p></div><button id="pCon" class="btn-sec">Allow</button></div>
    `);
    $("pOn").onclick = async () => { const r = await bridge("owner_enable", { pin: $("pPin").value.trim() }); if (r.owner_key) localStorage.setItem("ultron_owner_key", r.owner_key); openPrivacy(); };
    $("pOff").onclick = async () => { const r = await bridge("owner_disable", { owner_key: $("pPin").value.trim() || ownerKey() }); if (r.ok) localStorage.removeItem("ultron_owner_key"); toast(r.ok ? "Unlocked" : "Invalid PIN"); openPrivacy(); };
    $("pDev").onclick = () => bridge("owner_device_auth");
    $("pEnr").onclick = async () => { toast("Speak for 2s..."); const r = await bridge("voice_enroll"); toast(r.ok ? r.message : r.error); openPrivacy(); };
    $("pVer").onclick = async () => { const r = await bridge("voice_verify"); toast(r.ok ? `${r.message} (${r.similarity})` : r.error); };
    $("pClr").onclick = async () => { await bridge("voice_clear"); openPrivacy(); };
    $("pVGate").onchange = async () => { await bridge("config_save", { voice_id_gate: $("pVGate").checked }); toast(tr().saved); };
    $("pAcc").onclick = () => bridge("phone_action", { kind: "open_settings", value: "accessibility" });
    $("pCon").onclick = () => window.UltronAndroid && window.UltronAndroid.requestContactsPerm();
  }

  // ---------- Volumetric Liquid Plasma Sphere (60 FPS) ----------
  const cv = $("orbCanvas"), ctx = cv.getContext("2d");
  let W = 240, H = 240, t = 0;
  function resize() {
    const r = cv.getBoundingClientRect(); if (r.width <= 0) return;
    const d = Math.min(devicePixelRatio || 1, 2);
    W = r.width; H = r.height; cv.width = Math.round(W * d); cv.height = Math.round(H * d);
    ctx.setTransform(d, 0, 0, d, 0, 0);
  }
  window.addEventListener("resize", resize);

  function blob(cx, cy, R, amp, spd, f1, f2, ph, fill) {
    ctx.beginPath();
    for (let i = 0; i <= 96; i++) {
      const a = (i / 96) * Math.PI * 2;
      const r = R + Math.sin(a * f1 + t * spd + ph) * amp + Math.cos(a * f2 - t * spd * 0.72 + ph) * (amp * 0.55);
      const x = cx + Math.cos(a) * r, y = cy + Math.sin(a) * r;
      if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
    }
    ctx.closePath(); ctx.fillStyle = fill; ctx.fill();
  }

  function renderOrb() {
    if (view === "voice" && W > 0) {
      const en = vs === "speaking" ? 1 : vs === "listening" ? 0.65 : vs === "connecting" ? 0.45 : 0.2;
      t += 0.015 + en * 0.032;
      const cx = W / 2, cy = H / 2, R = Math.min(W, H) * 0.34, [c0, c1, c2, c3] = MODES[mode].c;
      ctx.clearRect(0, 0, W, H);
      ctx.save(); ctx.beginPath(); ctx.arc(cx, cy, R * 1.18, 0, Math.PI * 2); ctx.clip();
      ctx.globalCompositeOperation = "lighter";
      const g0 = ctx.createRadialGradient(cx, cy, 4, cx, cy, R * 1.25);
      g0.addColorStop(0, `rgba(${c2},0.85)`); g0.addColorStop(0.7, `rgba(${c0},0.28)`); g0.addColorStop(1, "rgba(0,0,0,0)");
      blob(cx, cy, R * 1.0, 5 + en * 10, 0.9, 3, 5, 0.2, g0);
      const g1 = ctx.createRadialGradient(cx - Math.sin(t) * 18, cy + Math.cos(t * 0.7) * 14, 4, cx, cy, R);
      g1.addColorStop(0, `rgba(${c1},0.9)`); g1.addColorStop(0.55, `rgba(${c0},0.48)`); g1.addColorStop(1, "rgba(0,0,0,0)");
      blob(cx, cy, R * 0.86, 6 + en * 11, -1.2, 4, 6, 1.7, g1);
      const g2 = ctx.createRadialGradient(cx + Math.cos(t * 1.1) * 12, cy - Math.sin(t * 0.9) * 10, 2, cx, cy, R * 0.75);
      g2.addColorStop(0, `rgba(${c3},0.95)`); g2.addColorStop(0.38, `rgba(${c1},0.55)`); g2.addColorStop(1, "rgba(0,0,0,0)");
      blob(cx, cy, R * 0.62, 4 + en * 8, 1.6, 5, 3, 3.2, g2);
      ctx.restore();
      const spec = ctx.createRadialGradient(cx - R * 0.28, cy - R * 0.36, 2, cx, cy, R * 1.1);
      spec.addColorStop(0, "rgba(255,255,255,0.28)"); spec.addColorStop(0.3, "rgba(255,255,255,0.03)"); spec.addColorStop(1, "rgba(0,0,0,0)");
      ctx.fillStyle = spec; ctx.beginPath(); ctx.arc(cx, cy, R * 1.15, 0, Math.PI * 2); ctx.fill();
    }
    requestAnimationFrame(renderOrb);
  }

  // ---------- Boot ----------
  (async function init() {
    applyMode("Assistant", 0);
    applyTheme(themePreset, fontScale);
    applyLang();
    setTimeout(resize, 60);
    requestAnimationFrame(renderOrb);
    try {
      const cfg = await bridge("config_get");
      if (cfg) {
        if (cfg.honorific) honorific = cfg.honorific;
        if (cfg.user_gender) userGender = cfg.user_gender;
        if (cfg.ai_name) aiName = cfg.ai_name;
        if (cfg.ai_gender) aiGender = cfg.ai_gender;
        if (cfg.gemini_voice) aiVoice = cfg.gemini_voice;
        apiConfigured = !!(cfg.gemini_key && cfg.gemini_key.length > 0);
        cfgFlags.offline_mode = !!cfg.offline_mode;
        cfgFlags.auto_memory = cfg.auto_memory !== false;
        cfgFlags.phone_control = cfg.phone_control !== false;
        if (cfg.ui_mode) {
          const idxs = { Assistant: 0, Partner: 1, Zen: 2, Hype: 3 };
          applyMode(cfg.ui_mode, idxs[cfg.ui_mode] || 0);
        }
        if (cfg.language === "bn" || cfg.language === "en") {
          lang = cfg.language;
          localStorage.setItem("ultron_ui_lang", lang);
        }
        applyLang();
      }
      await loadChat();
      await loadSpace();
      await loadPermissions();
      try {
        const ver = await bridge("app_version");
        if (ver && ver.versionName && $("valAppVer")) $("valAppVer").textContent = `v${ver.versionName}`;
      } catch (_) {}
      // Auto-check GitHub Releases on startup and launch Auto-Popup + Auto-Download if newer!
      setTimeout(async () => {
        try {
          const chk = await bridge("update_check", {});
          if (chk && chk.ok && chk.updateAvailable && chk.remoteVersion !== dismissedUpdateVer) {
            showUpdateModal(chk);
          }
        } catch (_) {}
      }, 2800);
    } catch (_) {
      addBubble("a", tr().welcome);
    }
  })();
})();
