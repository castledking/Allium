/** Live server log. Keep log text and command history in this tab only. */
(function (root) {
  "use strict";

  const minecraft = ["#13151b", "#5555cb", "#00aa00", "#00aaaa", "#cc4444", "#aa00aa", "#ffaa00", "#aaaaaa",
    "#777777", "#7777ff", "#55ff55", "#55ffff", "#ff5555", "#ff55ff", "#ffff55", "#ffffff"];
  const ansi = ["#13151b", "#df6868", "#7dc58f", "#dbb975", "#73a4ed", "#cc8dd8", "#72c9c9", "#c4cbd7",
    "#8792a3", "#ff8888", "#9ee9af", "#ffdf94", "#96befe", "#e4a4ff", "#93e5ff", "#ffffff"];

  function indexed(n) {
    if (n < 16) return ansi[n];
    if (n > 255) return null;
    if (n >= 232) {
      const c = 8 + (n - 232) * 10;
      return "rgb(" + [c, c, c] + ")";
    }
    n -= 16;
    const ramp = [0, 95, 135, 175, 215, 255];
    return "rgb(" + [ramp[Math.floor(n / 36)], ramp[Math.floor(n / 6) % 6], ramp[n % 6]] + ")";
  }

  // Only accept color/format codes. Never interpret log lines as markup or arbitrary CSS.
  function parse(text) {
    const runs = [];
    let style = {};
    const pattern = /§x(?:§[0-9a-f]){6}|§[0-9a-fk-or]|\x1b\[([\d;]*)m/gi;
    let start = 0;
    function append(segment) {
      if (segment) runs.push({ text: segment, ...style });
    }
    for (const match of text.matchAll(pattern)) {
      append(text.slice(start, match.index));
      start = match.index + match[0].length;
      if (match[1] == null) {
        const code = match[0][1].toLowerCase();
        if (code === "r") style = {};
        else if (code === "x") style = { color: "#" + match[0].slice(2).replace(/§/g, "") };
        else if (code === "l") style.bold = true;
        else if (code === "o") style.italic = true;
        else if (code === "n") style.underline = true;
        else if (code === "m") style.strike = true;
        else if (code !== "k") style = { color: minecraft[parseInt(code, 16)] };
      } else {
        const codes = match[1].split(";").map(Number);
        for (let i = 0; i < codes.length; ++i) {
          const n = codes[i];
          if (n === 0) style = {};
          else if (n === 1 || n === 22) style.bold = n === 1;
          else if (n === 3 || n === 23) style.italic = n === 3;
          else if (n === 4 || n === 24) style.underline = n === 4;
          else if (n === 9 || n === 29) style.strike = n === 9;
          else if (n === 39) delete style.color;
          else if (n >= 30 && n <= 37) style.color = ansi[n - 30];
          else if (n >= 90 && n <= 97) style.color = ansi[n - 82];
          else if (n === 38 || n === 48) {
            const mode = codes[++i];
            if (mode === 5) {
              const color = indexed(codes[++i]);
              if (n === 38 && color) style.color = color;
            } else if (mode === 2) {
              const rgb = codes.slice(i + 1, i + 4);
              if (n === 38 && rgb.length === 3 && rgb.every(value => value <= 255)) style.color = "rgb(" + rgb + ")";
              i += 3;
            }
          }
        }
      }
    }
    append(text.slice(start));
    const plain = runs.map(r => r.text).join("");
    const level = plain.match(/(?:^|[\s/[])(FATAL|ERROR|SEVERE|WARNING|WARN|INFO)(?=[\s:\]/]|$)/i);
    const label = level ? level[1].toLowerCase() : "";
    return { runs, plain, level: /fatal|severe/.test(label) ? "error" : label === "warning" ? "warn" : label };
  }

  class History {
    constructor() { this.reset(); }
    reset() { this.entries = []; this.index = 0; this.draft = ""; }
    remember(command) {
      if (this.entries.at(-1) !== command) this.entries.push(command);
      if (this.entries.length > 60) this.entries.shift();
      this.index = this.entries.length;
      this.draft = "";
    }
    move(step, value) {
      if (this.index === this.entries.length) this.draft = value;
      this.index = Math.min(this.entries.length, Math.max(0, this.index + step));
      return this.entries[this.index] ?? this.draft;
    }
  }

  class LogBuffer {
    constructor(limit = 1500) {
      this.last = 0;
      this.limit = limit;
      this.lines = [];
    }
    append(data) {
      if (!Array.isArray(data.lines) || !Number.isSafeInteger(data.last)) throw new Error("Invalid console response");
      if (data.last < this.last) { this.last = 0; this.clear(); }
      const added = [];
      for (const item of data.lines) {
        if (!Number.isSafeInteger(item.id) || item.id <= this.last || typeof item.text !== "string") continue;
        added.push(parse(item.text));
        this.last = item.id;
      }
      this.last = Math.max(this.last, data.last);
      this.lines.push(...added.slice(-this.limit));
      this.lines.splice(0, Math.max(0, this.lines.length - this.limit));
    }
    clear() { this.lines.length = 0; }
    visible(filter, level) {
      const needle = filter.trim().toLowerCase();
      return this.lines.filter(row => (!level || row.level === level) && row.plain.toLowerCase().includes(needle));
    }
  }

  function create(doc, get, post) {
    const el = name => doc.getElementById("console-" + name);
    const log = el("log"), input = el("command"), follow = el("follow"), feedback = el("feedback");
    const buffer = new LogBuffer(), history = new History();
    let active = false, paused = false, disposed = false, busy = false, timer, failures = 0;
    let commandsEnabled = false;
    let shown = [];
    function renderLine(row) {
      if (row.element) return row.element;
      const line = doc.createElement("div");
      line.className = "log-line " + row.level;
      for (const run of row.runs) {
        const span = doc.createElement("span");
        span.textContent = run.text;
        if (run.color) span.style.color = run.color;
        if (run.bold) span.style.fontWeight = "bold";
        if (run.italic) span.style.fontStyle = "italic";
        if (run.underline || run.strike) span.style.textDecoration = run.strike ? "line-through" : "underline";
        line.appendChild(span);
      }
      row.element = line;
      return line;
    }
    function bottom() {
      log.scrollTop = log.scrollHeight;
      el("end").classList.add("hidden");
    }
    function render() {
      const rows = buffer.visible(el("filter").value, el("level").value);
      // Preserve text selection and the scroll anchor when appending a log batch.
      const start = shown.length ? rows.indexOf(shown.at(-1)) + 1 : 0;
      const retained = start && start <= shown.length && rows.slice(0, start).every((row, i) => row === shown[shown.length - start + i]);
      if (!retained) log.replaceChildren();
      else for (let i = 0; i < shown.length - start; i++) log.firstChild.remove();
      for (let i = retained ? start : 0; i < rows.length; ++i) log.appendChild(renderLine(rows[i]));
      shown = rows;
      el("count").textContent = rows.length + (rows.length === 1 ? " line" : " lines");
      el("empty").hidden = rows.length > 0;
      el("empty").textContent = buffer.lines.length ? "No matching lines" : "Waiting for log output…";
      if (follow.checked) bottom();
    }
    function status(text, state) {
      el("status").textContent = text;
      el("status").dataset.state = state;
    }
    function running() { return !disposed && active && !paused && !doc.hidden; }
    async function poll() {
      clearTimeout(timer);
      if (!running() || busy) return;
      busy = true;
      try {
        const response = await get("/api/console?after=" + buffer.last);
        const data = await response.json();
        if (!running()) return;
        buffer.append(data);
        failures = 0;
        status("Live", "live");
        render();
      } catch (_) {
        if (running()) {
          failures++;
          status("Reconnecting", "retry");
        }
      } finally {
        busy = false;
        if (running()) timer = setTimeout(poll, Math.min(10000, 1000 * (1 + failures)));
      }
    }

    function chooseCommand(step) {
      input.value = history.move(step, input.value);
      input.focus();
      input.setSelectionRange(input.value.length, input.value.length);
    }
    input.addEventListener("keydown", event => {
      if (event.isComposing || !["ArrowUp", "ArrowDown"].includes(event.key)) return;
      event.preventDefault();
      chooseCommand(event.key === "ArrowUp" ? -1 : 1);
    });
    el("history").addEventListener("click", () => chooseCommand(-1));
    el("form").addEventListener("submit", async event => {
      event.preventDefault();
      const command = input.value.trim().replace(/^\//, "");
      if (disposed || !active || !commandsEnabled || !command || el("send").disabled) return;
      const draft = input.value;
      el("send").disabled = true;
      feedback.textContent = "Sending…";
      try {
        const result = await post("/api/console", { command });
        if (disposed || !commandsEnabled) return;
        if (!result.success) throw new Error(result.error || "Command rejected");
        history.remember(command);
        if (input.value === draft) input.value = "";
        feedback.textContent = "Command sent";
        poll();
      } catch (error) {
        if (!disposed) feedback.textContent = error.message;
      } finally {
        el("send").disabled = false;
        if (!disposed && active && commandsEnabled) input.focus();
      }
    });
    log.addEventListener("scroll", () => {
      follow.checked = log.scrollHeight - log.clientHeight - log.scrollTop < 24;
      el("end").classList.toggle("hidden", follow.checked);
    });
    follow.addEventListener("change", () => { if (follow.checked) bottom(); });
    el("end").addEventListener("click", () => { follow.checked = true; bottom(); });
    el("filter").addEventListener("input", render);
    el("level").addEventListener("change", render);
    el("pause").addEventListener("click", () => {
      paused = !paused;
      el("pause").setAttribute("aria-pressed", String(paused));
      el("pause").querySelector("span").textContent = paused ? "Resume" : "Pause";
      el("pause").querySelector("use").setAttribute("href", paused ? "#i-play" : "#i-pause");
      status(paused ? "Paused" : "Connecting", "paused");
      poll();
    });
    el("clear").addEventListener("click", () => {
      buffer.clear();
      render();
      feedback.textContent = "View cleared";
    });
    el("copy").addEventListener("click", async () => {
      if (!shown.length) { feedback.textContent = "No lines to copy"; return; }
      try {
        await navigator.clipboard.writeText(shown.map(row => row.plain).join("\n"));
        feedback.textContent = "Copied visible lines";
      } catch (_) {
        // Clipboard API is unavailable on plain HTTP. Select only the log text for manual copying.
        const range = doc.createRange();
        range.selectNodeContents(log);
        const selection = doc.getSelection();
        selection.removeAllRanges();
        selection.addRange(range);
        feedback.textContent = "Log selected. Use Ctrl+C or ⌘C to copy.";
      }
    });
    doc.addEventListener("visibilitychange", poll);
    return {
      setCommands(enabled) {
        commandsEnabled = enabled && !disposed;
        el("form").hidden = !commandsEnabled;
        el("keys").hidden = !commandsEnabled;
        el("readonly").hidden = commandsEnabled;
        if (!commandsEnabled) {
          input.value = "";
          history.reset();
        }
      },
      activate(value) {
        active = value;
        if (active && follow.checked) bottom();
        poll();
      },
      dispose() {
        disposed = true;
        clearTimeout(timer);
        doc.removeEventListener("visibilitychange", poll);
        history.reset();
        buffer.clear();
        input.value = "";
        shown = [];
        log.replaceChildren();
      }
    };
  }

  const api = { create, parse, History, LogBuffer };
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.ServerConsole = api;
})(globalThis);
