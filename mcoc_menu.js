/*
 * MCOC MOD MENU v3 —— 只对自己生效 + 自动攻击开关
 * ------------------------------------------------------------
 * 敌我判据：UltimatePlayerController 上「类型为 UltimateControls」的字段
 *   运行时自解析（不再硬编码），解析不到才回退到实测值 1432
 *   有值 = 玩家（玩家角色挂 UltimateControls）
 *   null = 敌人（AI 角色没有输入控制对象）
 *
 * 挂钩点：ApplyDamageInternal(float damage, ...) —— 最终落地伤害
 *   this = 受伤方
 *   玩家挨打 → damage ÷ DEF
 *   敌人挨打 → damage × ATK
 *
 * v2 相对 v1 的改动
 *   1. 偏移自愈：按字段类型找 UltimateControls，游戏更新后偏移漂移不再直接失效
 *   2. 重复 hook 保护：检测函数头是否已被别人改成跳转，是则跳过 —— 同一进程
 *      被注入两个 agent 时，第二个会覆写第一个的 trampoline，触发 SIGILL(信号4)
 *      导致游戏启动即闪退/黑屏。这是 11-28~29 闪退事故的根因
 *   3. 默认倍率改回 1.0（v1 在配置缺失时会静默 ×3，容易造成"没配也有效果"的误判）
 *   4. 去掉 mod APK 路线的死代码（启动 com.rea.modmenu.ModMenuService）
 *
 * v3 新增：
 *   auto=0 关闭 / auto=1 原生自动战斗（MarvelAutoFightManager）/ auto=2 触摸模拟（App 侧执行）
 *   原生：强制 _debugAutoFightEnabled=1，并在捕获到 ActiveQuest 时调用 ToggleAutoFightActive(quest, true)
 *
 * 配置：/data/local/tmp/mcoc_cfg.txt   "atk=5.0 def=3.0 auto=0"
 */
const VERSION = "3.6";
const CFG_CANDIDATES = [
  "/data/local/tmp/mcoc_cfg.txt",
  "/sdcard/Android/data/com.kabam.marvelbattle/files/mcoc_cfg.txt",
  "/sdcard/mcoc_cfg.txt",
];
const DEFAULT_ATK = 1.0;
const DEFAULT_DEF = 1.0;
const FALLBACK_CONTROLS_OFF = 1432;
const LOGFILE = "/data/local/tmp/mcoc_hook.log";

let CFG_PATH = CFG_CANDIDATES[0];
let OFF_CONTROLS = FALLBACK_CONTROLS_OFF;

const CONFIG = { atkMult: 1.0, defMult: 1.0, logFirst: 10, autoMode: 0 };
let AF = { ok: false, applied: false, lastChanged: -1, calls: 0, inToggle: false, lastQuest: "" };
let buf = [];
const LOG = (t, b) => {
  send({ tag: t, body: b });
  try { buf.push(new Date().toISOString().slice(11, 23) + " " + t + " " + JSON.stringify(b)); } catch (e) {}
};
setInterval(() => {
  if (!buf.length) return;
  let prev = "";
  try { prev = File.readAllText(LOGFILE); } catch (e) {}
  if (prev.length > 60000) prev = prev.slice(-30000);
  try { File.writeAllText(LOGFILE, prev + buf.join("\n") + "\n"); buf = []; } catch (e) {}
}, 500);

LOG("boot", { version: VERSION });

function bind(mod, n, r, a) { try { const p = mod.findExportByName(n); return p ? new NativeFunction(p, r, a) : null; } catch (e) { return null; } }
function cstr(p) { try { return p.isNull() ? null : p.readUtf8String(); } catch (e) { return null; } }

/* -------- 配置轮询 -------- */
let lastRaw = "";
function pollConfig() {
  try {
    let txt = "";
    for (let i = 0; i < CFG_CANDIDATES.length; i++) {
      try { txt = File.readAllText(CFG_CANDIDATES[i]).trim(); if (txt) { CFG_PATH = CFG_CANDIDATES[i]; break; } } catch (e) {}
    }
    if (!txt) {
      if (CONFIG.atkMult === 1) CONFIG.atkMult = DEFAULT_ATK;
      if (CONFIG.defMult === 1) CONFIG.defMult = DEFAULT_DEF;
      CONFIG.autoMode = 0;
      applyAutoMode();
      return;
    }
    if (txt === lastRaw) return;
    lastRaw = txt;
    const m = txt.match(/atk=([0-9.]+)\s+def=([0-9.]+)/);
    if (m) {
      const a = parseFloat(m[1]), d = parseFloat(m[2]);
      if (isFinite(a) && a >= 1 && a <= 10) CONFIG.atkMult = a;
      if (isFinite(d) && d >= 1 && d <= 10) CONFIG.defMult = d;
      const ma = txt.match(/auto=([0-9]+)/);
      CONFIG.autoMode = ma ? parseInt(ma[1], 10) : 0;
      if (CONFIG.autoMode !== 0 && CONFIG.autoMode !== 1 && CONFIG.autoMode !== 2) CONFIG.autoMode = 0;
      LOG("cfg", { atk: CONFIG.atkMult, def: CONFIG.defMult, auto: CONFIG.autoMode, from: CFG_PATH });
      applyAutoMode();
    }
  } catch (e) {}
}

function afApplyToggle() {
  try {
    if (CONFIG.autoMode !== 1) return;
    if (!AF.ok || !AF.F || !AF.ton3 || !AF.inst || AF.inst.isNull()) return;
    if (!AF.isoModes || !AF.isoMode || AF.isoModes.isNull() || AF.isoMode.isNull()) return;
    var key = AF.isoModes.toString() + "|" + AF.isoMode.toString();
    if (AF.lastIsoKey === key && AF.applied) return;   // 本次开启已点过
    AF.lastIsoKey = key;
    AF.inToggle = true;
    try {
      var bSlot = Memory.alloc(1); bSlot.writeU8(1);
      var params = Memory.alloc(Process.pointerSize * 3);
      params.writePointer(AF.isoModes);
      params.add(Process.pointerSize).writePointer(AF.isoMode);
      params.add(Process.pointerSize * 2).writePointer(bSlot);
      var exc = Memory.alloc(Process.pointerSize); exc.writePointer(ptr(0));
      AF.F.runtime_invoke(AF.ton3.m, AF.inst, params, exc);
      LOG("af-toggle3", { key: key, exc: exc.readPointer().toString(), via: "apply" });
    } finally { AF.inToggle = false; }
  } catch (e) { try { LOG("af-toggle3-err", { msg: String(e) }); } catch (e2) {} }
}

function applyAutoMode() {
  if (!AF.ok) return;
  try {
    if (CONFIG.autoMode === 1) {
      if (AF.inst && !AF.inst.isNull() && AF.origDebug !== undefined) {
        AF.inst.add(32).writeU8(1);
        if (!AF.applied) { AF.lastIsoKey = ""; AF.lastQuest = ""; }
        AF.applied = true;
      }
      afApplyToggle();          // 主动触发一次：不依赖游戏再次调用 IsAutoFightActive
    } else if (AF.applied && AF.inst && !AF.inst.isNull()) {
      // 关闭原生自动战斗：启用时调用了 ToggleAutoFightActive(..., true) 打开了游戏自身的自动状态，
      // 只还原 debug 字节并不会关掉它；这里再用同一组参数调 ToggleAutoFightActive(..., false)。
      try {
        if (AF.ton3 && AF.isoModes && !AF.isoModes.isNull() && AF.isoMode && !AF.isoMode.isNull()) {
          AF.inToggle = true;
          try {
            var offSlot = Memory.alloc(1); offSlot.writeU8(0);
            var offParams = Memory.alloc(Process.pointerSize * 3);
            offParams.writePointer(AF.isoModes);
            offParams.add(Process.pointerSize).writePointer(AF.isoMode);
            offParams.add(Process.pointerSize * 2).writePointer(offSlot);
            var offExc = Memory.alloc(Process.pointerSize); offExc.writePointer(ptr(0));
            AF.F.runtime_invoke(AF.ton3.m, AF.inst, offParams, offExc);
            LOG("af-off3", { key: AF.isoModes.toString() + "|" + AF.isoMode.toString(), exc: offExc.readPointer().toString() });
          } finally { AF.inToggle = false; }
        }
      } catch (e) { LOG("af-off-err", { msg: String(e) }); }
      try { AF.inst.add(32).writeU8(AF.origDebug); } catch (e) {}
      AF.applied = false;
      AF.lastIsoKey = ""; AF.lastQuest = "";
    }
    if (AF.lastChanged !== CONFIG.autoMode) {
      AF.lastChanged = CONFIG.autoMode;
      LOG("af-mode", { auto: CONFIG.autoMode, debugByte: (AF.inst && !AF.inst.isNull()) ? AF.inst.add(32).readU8() : null });
    }
  } catch (e) { LOG("af-apply-err", { msg: String(e) }); }
}

function setupAF(img, F) {
  try {
    const MK = (s) => Memory.allocUtf8String(s);
    const AFC = F.class_from_name(img, MK(""), MK("MarvelAutoFightManager"));
    if (!AFC || AFC.isNull()) { LOG("af", { ok: false, why: "no class" }); return; }
    let inst = ptr(0);
    try {
      const it = Memory.alloc(Process.pointerSize); it.writePointer(ptr(0));
      let f, g = 0;
      while (g++ < 200) {
        f = F.class_get_fields(AFC, it);
        if (!f || f.isNull()) break;
        if (cstr(F.field_get_name(f)) === "_instance") {
          const buf = Memory.alloc(Process.pointerSize); buf.writePointer(ptr(0));
          F.field_static_get_value(f, buf);
          inst = buf.readPointer();
        }
      }
    } catch (e) {}
    let is1 = null, is2 = null, ton2 = null, ton3 = null;
    try {
      const it = Memory.alloc(Process.pointerSize); it.writePointer(ptr(0));
      let m, g = 0;
      while (g++ < 3000) {
        m = F.class_get_methods(AFC, it);
        if (!m || m.isNull()) break;
        const mn = cstr(F.method_get_name(m)) || "";
        const pc = Number(F.method_get_param_count(m));
        if (mn === "IsAutoFightActive" && pc === 1) is1 = { m: m, ptr: m.readPointer() };
        if (mn === "IsAutoFightActive" && pc === 2) is2 = { m: m, ptr: m.readPointer() };
        if (mn === "ToggleAutoFightActive" && pc === 2) ton2 = { m: m, ptr: m.readPointer() };
        if (mn === "ToggleAutoFightActive" && pc === 3) ton3 = { m: m, ptr: m.readPointer() };
      }
    } catch (e) {}
    AF = { ok: true, cls: AFC, inst: inst, origDebug: inst.isNull() ? 0 : inst.add(32).readU8(),
           is1: is1, is2: is2, ton2: ton2, ton3: ton3, applied: false, lastChanged: -1, calls: 0, is2calls: 0,
           inToggle: false, lastQuest: "", lastIsoKey: "" };
    LOG("af", { inst: inst.toString(), origDebug: AF.origDebug, is1: !!is1, is2: !!is2, ton2: !!ton2, ton3: !!ton3 });
    AF.F = F;

    if (is1) {
      Interceptor.attach(is1.ptr, {
        onEnter() {
          try {
            // 静态方法：x0 = ActiveQuest
            AF.questPtr = this.context.x0;
            if (AF.calls < 6) LOG("af-is1-enter", { quest: this.context.x0.toString(), auto: CONFIG.autoMode });
          } catch (e) {}
        },
        onLeave(retval) {
          try {
            if (CONFIG.autoMode === 1) {
              const raw = retval.toString();
              if (!AF.inToggle && AF.ton2 && AF.inst && !AF.inst.isNull() && AF.questPtr && !AF.questPtr.isNull()) {
                const key = AF.questPtr.toString();
                if (AF.lastQuest !== key) {
                  AF.lastQuest = key;
                  AF.inToggle = true;
                  try {
                    const bSlot = Memory.alloc(1); bSlot.writeU8(1);
                    const params = Memory.alloc(Process.pointerSize * 2);
                    // 引用类型参数直接放对象指针；值类型(bool)放指向值的指针
                    params.writePointer(AF.questPtr);
                    params.add(Process.pointerSize).writePointer(bSlot);
                    const exc = Memory.alloc(Process.pointerSize); exc.writePointer(ptr(0));
                    F.runtime_invoke(AF.ton2.m, AF.inst, params, exc);
                    LOG("af-toggle", { quest: key, exc: exc.readPointer().toString() });
                  } catch (e) { LOG("af-toggle-err", { msg: String(e) }); }
                  AF.inToggle = false;
                }
              }
              try { retval.replace(ptr(1)); } catch (e) { try { this.context.x0 = ptr(1); } catch (e2) {} }
              if (AF.calls++ < 6) LOG("af-is1-leave", { raw: raw, forced: true });
            }
          } catch (e) {}
        },
      });
    }
    if (is2) {
      Interceptor.attach(is2.ptr, {
        onEnter() {
          try {
            // 静态方法：x0 = modes(IReadOnlyList<string>), x1 = mode(string)
            // 只记录两者都非空的合法组合，供主动 toggle 复用
            if (this.context.x0 && !this.context.x0.isNull() && this.context.x1 && !this.context.x1.isNull()) {
              AF.isoModes = this.context.x0;
              AF.isoMode = this.context.x1;
            }
            if (CONFIG.autoMode === 1 && AF.is2calls < 8) LOG("af-is2-enter", { modes: this.context.x0.toString(), mode: this.context.x1.toString() });
          } catch (e) {}
        },
        onLeave(retval) {
          try {
            if (CONFIG.autoMode === 1) {
              const raw = retval.toString();
              if (!AF.inToggle && AF.ton3 && AF.inst && !AF.inst.isNull()
                  && AF.isoModes && !AF.isoModes.isNull() && AF.isoMode && !AF.isoMode.isNull()) {
                const key = AF.isoModes.toString() + "|" + (AF.isoMode ? AF.isoMode.toString() : "");
                if (AF.lastIsoKey !== key) {
                  AF.lastIsoKey = key;
                  AF.inToggle = true;
                  try {
                    const bSlot = Memory.alloc(1); bSlot.writeU8(1);
                    const params = Memory.alloc(Process.pointerSize * 3);
                    // 引用类型参数直接放对象指针；值类型(bool)放指向值的指针
                    params.writePointer(AF.isoModes);
                    params.add(Process.pointerSize).writePointer(AF.isoMode);
                    params.add(Process.pointerSize * 2).writePointer(bSlot);
                    const exc = Memory.alloc(Process.pointerSize); exc.writePointer(ptr(0));
                    F.runtime_invoke(AF.ton3.m, AF.inst, params, exc);
                    LOG("af-toggle3", { key: key, exc: exc.readPointer().toString() });
                  } catch (e) { LOG("af-toggle3-err", { msg: String(e) }); }
                  AF.inToggle = false;
                }
              }
              try { retval.replace(ptr(1)); } catch (e) { try { this.context.x0 = ptr(1); } catch (e2) {} }
              if (AF.is2calls++ < 8) LOG("af-is2-leave", { raw: raw, forced: true });
            }
          } catch (e) {}
        },
      });
    }
    applyAutoMode();
  } catch (e) { LOG("af-err", { msg: String(e) }); }
}

/* -------- 重复 hook 探测（arm64）--------
 * frida 的 Interceptor 会把函数头改成跳到进程外的 trampoline。
 * 若头部已经是这种跳转，说明这个函数已被别的 agent 挂上，再挂一次会互相覆写。 */
function looksAlreadyHooked(p) {
  try {
    const insn = Instruction.parse(p);
    if (insn.mnemonic === "b" || insn.mnemonic === "bl") {
      const t = insn.operands[0].value;
      const mod = Process.findModuleByAddress(p);
      if (mod && (t < mod.base || t.compare(mod.base.add(mod.size)) >= 0)) return true;
    }
  } catch (e) {}
  return false;
}

function waitMod(name, cb) {
  let n = 0;
  const iv = setInterval(() => {
    n++;
    let m = null;
    try { m = Process.getModuleByName(name); } catch (e) {}
    if (m) { clearInterval(iv); cb(m); } else if (n > 300) { clearInterval(iv); LOG("fatal", { why: name }); }
  }, 200);
}

waitMod("libil2cpp.so", (mod) => {
  const F = {
    domain_get: bind(mod, "il2cpp_domain_get", "pointer", []),
    thread_attach: bind(mod, "il2cpp_thread_attach", "pointer", ["pointer"]),
    domain_assembly_open: bind(mod, "il2cpp_domain_assembly_open", "pointer", ["pointer", "pointer"]),
    assembly_get_image: bind(mod, "il2cpp_assembly_get_image", "pointer", ["pointer"]),
    class_from_name: bind(mod, "il2cpp_class_from_name", "pointer", ["pointer", "pointer", "pointer"]),
    class_get_methods: bind(mod, "il2cpp_class_get_methods", "pointer", ["pointer", "pointer"]),
    class_get_fields: bind(mod, "il2cpp_class_get_fields", "pointer", ["pointer", "pointer"]),
    method_get_name: bind(mod, "il2cpp_method_get_name", "pointer", ["pointer"]),
    method_get_param_count: bind(mod, "il2cpp_method_get_param_count", "uint32", ["pointer"]),
    field_get_name: bind(mod, "il2cpp_field_get_name", "pointer", ["pointer"]),
    field_get_offset: bind(mod, "il2cpp_field_get_offset", "size_t", ["pointer"]),
    field_get_type: bind(mod, "il2cpp_field_get_type", "pointer", ["pointer"]),
    field_static_get_value: bind(mod, "il2cpp_field_static_get_value", "void", ["pointer", "pointer"]),
    type_get_name: bind(mod, "il2cpp_type_get_name", "pointer", ["pointer"]),
    runtime_invoke: bind(mod, "il2cpp_runtime_invoke", "pointer", ["pointer", "pointer", "pointer", "pointer"]),
    object_get_class: bind(mod, "il2cpp_object_get_class", "pointer", ["pointer"]),
    class_get_name: bind(mod, "il2cpp_class_get_name", "pointer", ["pointer"]),
  };
  function typeName(p) {
    try {
      if (!p || p.isNull()) return "null";
      const k = F.object_get_class(p);
      return cstr(F.class_get_name(k)) || "?";
    } catch (e) { return "err"; }
  }

  const domain = F.domain_get();
  if (!domain || domain.isNull()) return LOG("fatal", { why: "no domain" });
  F.thread_attach(domain);
  const asm = F.domain_assembly_open(domain, Memory.allocUtf8String("Marvel.Runtime"));
  if (!asm || asm.isNull()) return LOG("fatal", { why: "no assembly" });
  const img = F.assembly_get_image(asm);
  if (!img || img.isNull()) return LOG("fatal", { why: "no image" });

  const PUC = (() => {
    for (const ns of ["", "Kabam", "Marvel"]) {
      const c = F.class_from_name(img, Memory.allocUtf8String(ns), Memory.allocUtf8String("UltimatePlayerController"));
      if (c && !c.isNull()) return c;
    }
    return null;
  })();
  if (!PUC) return LOG("fatal", { why: "no UltimatePlayerController" });
  setupAF(img, F);

  /* ---- 解析字段偏移：按类型找 UltimateControls，找不到再用实测回退值 ---- */
  let aiOff = -1, ctrlType = null, matchedBy = "none";
  try {
    const it = Memory.alloc(Process.pointerSize);
    it.writePointer(ptr(0));
    let f, g = 0;
    while (g++ < 2000) {
      f = F.class_get_fields(PUC, it);
      if (!f || f.isNull()) break;
      const nm = cstr(F.field_get_name(f)) || "";
      const off = Number(F.field_get_offset(f));
      const tn = cstr(F.type_get_name(F.field_get_type(f))) || "";
      if (nm === "_aiControllerContainer") aiOff = off;
      if (ctrlType === null && /UltimateControls$/.test(tn)) {
        OFF_CONTROLS = off;
        ctrlType = tn;
        matchedBy = "type:" + nm;
      }
    }
  } catch (e) { LOG("warn", { why: "field-scan-failed", msg: String(e) }); }

  if (ctrlType === null) OFF_CONTROLS = FALLBACK_CONTROLS_OFF;
  LOG("offsets", {
    controls: OFF_CONTROLS, matchedBy: matchedBy, type: ctrlType || "?",
    fallback: ctrlType === null, aiContainerDeprecated: aiOff,
  });
  if (OFF_CONTROLS !== FALLBACK_CONTROLS_OFF) {
    LOG("warn", { why: "controls-offset-drift", expected: FALLBACK_CONTROLS_OFF, actual: OFF_CONTROLS });
  }

  /* ---- 解析方法 ---- */
  const M = {};
  try {
    const it = Memory.alloc(Process.pointerSize);
    it.writePointer(ptr(0));
    let m, g = 0;
    while (g++ < 1500) {
      m = F.class_get_methods(PUC, it);
      if (!m || m.isNull()) break;
      const mn = cstr(F.method_get_name(m));
      if (mn === "ApplyDamageInternal") M.internal = { ptr: m.readPointer(), params: F.method_get_param_count(m) };
      if (mn === "ApplyDamage") M.public = { ptr: m.readPointer(), params: F.method_get_param_count(m) };
    }
  } catch (e) {}
  LOG("resolved", { internal: !!M.internal, public: !!M.public, rule: "Controls!=null => player" });

  const n = { player: 0, enemy: 0, skip: 0 };
  const seen = {};

  function kindOf(puc) {
    try {
      if (!puc || puc.isNull()) return -1;
      const c = puc.add(OFF_CONTROLS).readPointer();
      return c.isNull() ? 0 : 1;      // 1=玩家, 0=敌人
    } catch (e) { return -1; }
  }

  const target = M.internal || M.public;
  if (!target) return LOG("fatal", { why: "no hook target" });

  /* ---- 重复注入保护：已被别人 hook 过就直接放弃，绝不再挂第二层 ---- */
  if (looksAlreadyHooked(target.ptr)) {
    LOG("hook-skip", { why: "already-hooked-by-another-agent", ptr: target.ptr.toString() });
    return;
  }

  Interceptor.attach(target.ptr, {
    onEnter() {
      try {
        const self = this.context.x0;
        const k = kindOf(self);
        if (k === -1) { n.skip++; return; }
        const before = this.context.s0;
        if (typeof before !== "number" || !isFinite(before) || before <= 0) return;

        const key = self.toString();
        if (!seen[key]) {
          seen[key] = true;
          LOG("instance", {
            self: key, type: typeName(self),
            controls: typeName(self.add(OFF_CONTROLS).readPointer()),
            role: k === 1 ? "player" : "enemy",
          });
        }

        if (k === 1) {
          if (CONFIG.defMult === 1) return;
          this.context.s0 = before / CONFIG.defMult;
          n.player++;
          if (n.player <= CONFIG.logFirst) LOG("DEF", { n: n.player, role: "player_hurt", before: before, after: before / CONFIG.defMult, x: CONFIG.defMult });
        } else {
          if (CONFIG.atkMult === 1) return;
          this.context.s0 = before * CONFIG.atkMult;
          n.enemy++;
          if (n.enemy <= CONFIG.logFirst) LOG("ATK", { n: n.enemy, role: "enemy_hurt", before: before, after: before * CONFIG.atkMult, x: CONFIG.atkMult });
        }
      } catch (e) { n.skip++; }
    },
  });

  LOG("hooked", {
    fn: M.internal ? "ApplyDamageInternal" : "ApplyDamage",
    ptr: target.ptr.toString(), params: target.params, version: VERSION,
  });

  setInterval(() => {
    LOG("stat", { player: n.player, enemy: n.enemy, skip: n.skip, cfg: { a: CONFIG.atkMult, d: CONFIG.defMult } });
  }, 15000);

  LOG("ready", { version: VERSION });
});

setInterval(pollConfig, 400);
pollConfig();
