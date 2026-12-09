const COLORS = ["#2563eb", "#16a34a", "#d97706", "#9333ea", "#dc2626", "#0891b2",
                "#db2777", "#65a30d", "#ea580c", "#4f46e5", "#0d9488", "#a16207"];
const DAYS = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday"];
const $ = id => document.getElementById(id);

const state = {
  sections: 3,
  subjects: [
    { name: "Mathematics", faculty: "Mr. Rao",     priority: "High" },
    { name: "Physics",     faculty: "Ms. Devi",    priority: "High" },
    { name: "English",     faculty: "Mrs. Sharma", priority: "Medium" },
    { name: "History",     faculty: "Mr. Khan",    priority: "Medium" },
    { name: "Art",         faculty: "Ms. Iyer",    priority: "Low" },
    { name: "Music",       faculty: "Mr. Paul",    priority: "Low" }
  ],
  used: [],        // subjects used for the generated timetable
  layout: null,
  grid: null,      // grid[section][day][slot] = subject index or -1
  conflicts: [],
  active: 0,
  edit: false,
  editTarget: null
};

/* ------------------------------------------------------------ helpers */
function toast(msg, type) {
  const t = $("toast");
  t.textContent = msg;
  t.className = "toast " + (type || "");
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => t.classList.add("hidden"), 3200);
}

async function api(path, body) {
  const res = await fetch(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body)
  });
  const data = await res.json();
  if (!res.ok) throw new Error(data.error || "Request failed");
  return data;
}

function esc(s) {
  return String(s).replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
}

async function download(path, body, fallbackName) {
  const res = await fetch(path, body
    ? { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) }
    : {});
  if (!res.ok) {
    let msg = "Download failed";
    try { msg = (await res.json()).error || msg; } catch (e) { /* ignore */ }
    throw new Error(msg);
  }
  const blob = await res.blob();
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = fallbackName;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(a.href), 2000);
}

/* ------------------------------------------------------------- setup */
function renderPills() {
  $("sectionPills").innerHTML = [1, 2, 3, 4, 5, 6, 7, 8]
    .map(n => `<button class="pill ${n === state.sections ? "active" : ""}" data-n="${n}">${n}</button>`).join("");
  $("sectionTags").innerHTML = Array.from({ length: state.sections }, (_, i) =>
    `<span class="section-tag">Section ${String.fromCharCode(65 + i)}</span>`).join("");
  $("generateBtn").textContent = `Generate Timetable for ${state.sections} Section${state.sections > 1 ? "s" : ""}`;
}

function renderSubjects() {
  $("subjectRows").innerHTML = state.subjects.map((s, i) => `
    <div class="subj-row" data-i="${i}">
      <input data-f="name" placeholder="Subject" value="${esc(s.name)}">
      <input data-f="faculty" placeholder="Faculty name" value="${esc(s.faculty)}">
      <select data-f="priority">
        ${["High", "Medium", "Low"].map(p => `<option ${p === s.priority ? "selected" : ""}>${p}</option>`).join("")}
      </select>
      <button class="del" title="Remove" data-del="${i}">&times;</button>
    </div>`).join("");
}

function updateTimingHint() {
  const [sh, sm] = $("startTime").value.split(":").map(Number);
  const [eh, em] = $("endTime").value.split(":").map(Number);
  const periods = parseInt($("periods").value, 10);
  const hint = $("timingHint");
  if ([sh, sm, eh, em].some(isNaN) || !periods) { hint.textContent = ""; return; }
  const len = Math.floor(((eh * 60 + em) - (sh * 60 + sm) - 45) / periods);
  if (len < 20) {
    hint.textContent = "Not enough time: each period would be shorter than 20 minutes.";
    hint.className = "hint warn";
  } else {
    hint.textContent = `${periods} periods of ${len} min each, plus a 45 min lunch break in the middle of the day.`;
    hint.className = "hint";
  }
}

$("sectionPills").addEventListener("click", e => {
  const b = e.target.closest(".pill");
  if (!b) return;
  state.sections = +b.dataset.n;
  renderPills();
});

$("subjectRows").addEventListener("input", e => {
  const row = e.target.closest(".subj-row");
  if (!row) return;
  state.subjects[+row.dataset.i][e.target.dataset.f] = e.target.value;
});
$("subjectRows").addEventListener("click", e => {
  const d = e.target.closest("[data-del]");
  if (!d) return;
  state.subjects.splice(+d.dataset.del, 1);
  renderSubjects();
});
$("addSubject").addEventListener("click", () => {
  state.subjects.push({ name: "", faculty: "", priority: "Medium" });
  renderSubjects();
  const inputs = $("subjectRows").querySelectorAll("input[data-f=name]");
  inputs[inputs.length - 1].focus();
});
["startTime", "endTime", "periods"].forEach(id => $(id).addEventListener("input", updateTimingHint));

/* ---------------------------------------------------------- generate */
function request() {
  return {
    subjects: state.subjects.filter(s => s.name.trim()),
    sections: state.sections,
    start: $("startTime").value,
    end: $("endTime").value,
    periods: parseInt($("periods").value, 10)
  };
}

async function generate() {
  const req = request();
  if (!req.subjects.length) return toast("Add at least one subject", "error");
  const btns = [$("generateBtn"), $("regenBtn")];
  btns.forEach(b => b.disabled = true);
  try {
    const r = await api("/api/generate", req);
    state.used = req.subjects;
    state.layout = r.layout;
    state.grid = r.grid;
    state.conflicts = r.conflicts;
    state.active = 0;
    state.edit = false;
    showTable();
    toast("Timetable generated", "success");
  } catch (e) {
    toast(e.message, "error");
  } finally {
    btns.forEach(b => b.disabled = false);
  }
}

function showTable() {
  $("setupScreen").classList.add("hidden");
  $("tableScreen").classList.remove("hidden");
  $("backBtn").classList.remove("hidden");
  $("statusText").textContent = `${state.grid.length} sections · ${state.used.length} subjects`;
  renderAll();
}

function renderAll() {
  renderStats();
  renderConflicts();
  renderTabs();
  renderGrid();
  renderLegend();
  $("editBtn").classList.toggle("on", state.edit);
  $("editBtn").textContent = state.edit ? "Done Editing" : "Edit";
  $("editHint").classList.toggle("hidden", !state.edit);
  $("fixBtn").disabled = state.conflicts.length === 0;
}

/* ------------------------------------------------------------ render */
function renderStats() {
  const periods = state.layout.periods * DAYS.length * state.grid.length;
  $("statsBar").innerHTML = `
    <div class="stat"><div class="v">${state.grid.length}</div><div class="l">Sections</div></div>
    <div class="stat"><div class="v">${state.used.length}</div><div class="l">Subjects</div></div>
    <div class="stat"><div class="v">${periods}</div><div class="l">Total Periods</div></div>
    <div class="stat"><div class="v ${state.conflicts.length ? "bad" : ""}">${state.conflicts.length}</div><div class="l">Conflicts</div></div>`;
}

function renderConflicts() {
  const box = $("conflictsBox");
  if (!state.conflicts.length) { box.classList.add("hidden"); return; }
  box.classList.remove("hidden");
  const n = state.conflicts.length;
  box.innerHTML = `<h4>${n} faculty conflict${n > 1 ? "s" : ""} found</h4><ul>` +
    state.conflicts.map(c => {
      const secs = c.sections.map(x => "Section " + String.fromCharCode(65 + x)).join(" & ");
      return `<li><b>${esc(c.faculty)}</b> is booked in ${secs} on ${DAYS[c.day]} at ${state.layout.slots[c.slot].label}</li>`;
    }).join("") + "</ul>";
}

function renderTabs() {
  $("sectionTabs").innerHTML = state.grid.map((_, i) =>
    `<button class="tab ${i === state.active ? "active" : ""}" data-i="${i}">Section ${String.fromCharCode(65 + i)}</button>`).join("");
}

function clashSet() {
  const set = new Set();
  state.conflicts.forEach(c => c.sections.forEach(s => set.add(`${s}|${c.day}|${c.slot}`)));
  return set;
}

function renderGrid() {
  const lay = state.layout, sec = state.active, clash = clashSet();
  let html = "<thead><tr><th></th>" + lay.slots.map(s =>
    `<th>${s.lunch ? "" : s.label}</th>`).join("") + "</tr></thead><tbody>";
  DAYS.forEach((day, d) => {
    html += `<tr><th class="day">${day.slice(0, 3).toUpperCase()}</th>`;
    lay.slots.forEach((slot, s) => {
      if (slot.lunch) {
        if (d === 0) html += `<td class="lunch" rowspan="${DAYS.length}"><span>LUNCH &middot; ${slot.label}</span></td>`;
        return;
      }
      const idx = state.grid[sec][d][s];
      const bad = clash.has(`${sec}|${d}|${s}`) ? " clash" : "";
      const ed = state.edit ? " editable" : "";
      if (idx < 0) {
        html += `<td><div class="cell empty${ed}" data-d="${d}" data-s="${s}"></div></td>`;
      } else {
        const sub = state.used[idx];
        html += `<td><div class="cell${bad}${ed}" style="--c:${COLORS[idx % COLORS.length]}" data-d="${d}" data-s="${s}">
          <div class="sn">${esc(sub.name)}</div><div class="fn">${esc(sub.faculty)}</div></div></td>`;
      }
    });
    html += "</tr>";
  });
  $("grid").innerHTML = html + "</tbody>";
}

function renderLegend() {
  const counts = new Array(state.used.length).fill(0);
  state.grid[state.active].forEach(day => day.forEach(x => { if (x >= 0) counts[x]++; }));
  $("legend").innerHTML = state.used.map((s, i) => `
    <div class="legend-item" style="--c:${COLORS[i % COLORS.length]}">
      <div class="n">${esc(s.name)}</div>
      <div class="f">${esc(s.faculty) || "-"} &middot; ${s.priority}</div>
      <div class="p">${counts[i]} periods / week</div>
    </div>`).join("");
}

/* ------------------------------------------------------- interactions */
$("sectionTabs").addEventListener("click", e => {
  const t = e.target.closest(".tab");
  if (!t) return;
  state.active = +t.dataset.i;
  renderTabs(); renderGrid(); renderLegend();
});

$("grid").addEventListener("click", e => {
  if (!state.edit) return;
  const c = e.target.closest(".cell");
  if (!c) return;
  const d = +c.dataset.d, s = +c.dataset.s;
  state.editTarget = { d, s };
  $("modalTitle").textContent = `${DAYS[d]} · ${state.layout.slots[s].label}`;
  $("modalSelect").innerHTML = `<option value="-1">(empty)</option>` + state.used.map((x, i) =>
    `<option value="${i}">${esc(x.name)} - ${esc(x.faculty)}</option>`).join("");
  $("modalSelect").value = state.grid[state.active][d][s];
  $("modal").classList.remove("hidden");
});
$("modalCancel").addEventListener("click", () => $("modal").classList.add("hidden"));
$("modalOk").addEventListener("click", async () => {
  const { d, s } = state.editTarget;
  state.grid[state.active][d][s] = +$("modalSelect").value;
  $("modal").classList.add("hidden");
  try {
    const r = await api("/api/check", { subjects: state.used, layout: state.layout, grid: state.grid });
    state.conflicts = r.conflicts;
  } catch (e) { toast(e.message, "error"); }
  renderAll();
});

$("editBtn").addEventListener("click", () => { state.edit = !state.edit; renderAll(); });

$("fixBtn").addEventListener("click", async () => {
  try {
    const r = await api("/api/fix", { subjects: state.used, layout: state.layout, grid: state.grid });
    state.grid = r.grid;
    state.conflicts = r.conflicts;
    renderAll();
    toast(r.conflicts.length ? `${r.conflicts.length} conflict(s) could not be fixed automatically` : "All conflicts fixed",
          r.conflicts.length ? "error" : "success");
  } catch (e) { toast(e.message, "error"); }
});

$("regenBtn").addEventListener("click", generate);
$("generateBtn").addEventListener("click", generate);

$("backBtn").addEventListener("click", () => {
  $("tableScreen").classList.add("hidden");
  $("setupScreen").classList.remove("hidden");
  $("backBtn").classList.add("hidden");
  $("statusText").textContent = "";
});

$("exportBtn").addEventListener("click", async () => {
  try {
    await download("/api/export", { subjects: state.used, layout: state.layout, grid: state.grid }, "Timetable.xlsx");
    toast("Exported Timetable.xlsx", "success");
  } catch (e) { toast(e.message, "error"); }
});

$("templateBtn").addEventListener("click", () =>
  download("/api/template", null, "Timetable_Import_Template.xlsx").catch(e => toast(e.message, "error")));

/* ------------------------------------------------------------ import */
$("importBtn").addEventListener("click", () => $("fileInput").click());
$("importBtn2").addEventListener("click", () => $("fileInput").click());

$("fileInput").addEventListener("change", async e => {
  const file = e.target.files[0];
  e.target.value = "";
  if (!file) return;
  try {
    const res = await fetch("/api/import", { method: "POST", body: await file.arrayBuffer() });
    const data = await res.json();
    if (!res.ok) throw new Error(data.error || "Import failed");
    state.subjects = data.subjects;
    if (data.sections) state.sections = data.sections;
    renderPills();
    renderSubjects();
    toast(`Imported ${data.subjects.length} subjects`, "success");
    await generate(); // build the timetable straight away
  } catch (err) {
    toast(err.message, "error");
  }
});

/* -------------------------------------------------------------- init */
renderPills();
renderSubjects();
updateTimingHint();
