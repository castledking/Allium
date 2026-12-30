const assert = require("node:assert/strict");
const test = require("node:test");
const { parse, History, LogBuffer, create } = require("../../main/resources/panel/console.js");

test("Minecraft, ANSI and RGB colors become plain text with bounded style attributes", () => {
  const result = parse("§a[Server/WARN] §lgreen§r \x1b[1;31mANSI\x1b[0m <img onerror=bad>");
  assert.equal(result.plain, "[Server/WARN] green ANSI <img onerror=bad>");
  assert.equal(result.level, "warn");
  assert.equal(result.runs[0].color, "#55ff55");
  assert.equal(result.runs[1].bold, true);
  assert.equal(result.runs[3].bold, true);
  assert.deepEqual(result.runs.at(-1), {text:" <img onerror=bad>"});
  assert.equal(parse("§x§f§0§a§0§0§9rgb").runs[0].color, "#f0a009");
  assert.equal(parse("\x1b[38;2;0;60;255mblue").runs[0].color, "rgb(0,60,255)");
  assert.equal(parse("\x1b[38;5;196mred").runs[0].color, "rgb(255,0,0)");
  assert.equal(parse("[00:38:22 ERROR]: line").level, "error");
  assert.equal(parse("INFO: shutdown").level, "info");
});

test("a cursor survives clearing, rejects repeats and resets if the server restarts", () => {
  const log = new LogBuffer(3);
  log.append({lines:[{id:1,text:"first"},{id:2,text:"§eWARN echo"}],last:2});
  log.append({lines:[{id:2,text:"duplicate"},{id:3,text:"echo"},{id:4,text:"WARN other"}],last:4});
  assert.deepEqual(log.lines.map(r=>r.plain), ["WARN echo","echo","WARN other"]);
  assert.deepEqual(log.visible(" ECHO ", "warn").map(r=>r.plain), ["WARN echo"]);
  log.clear();
  assert.equal(log.last,4);
  log.append({lines:[{id:4,text:"repeat"}],last:4});
  assert.deepEqual(log.lines,[]);
  log.append({lines:[{id:1,text:"new server"}],last:1});
  assert.equal(log.lines[0].plain,"new server");
  assert.equal(log.last,1);
});

test("history restores the draft and stays bounded in memory", () => {
  const history = new History();
  history.remember("list");
  history.remember("say welcome");
  history.remember("say welcome");
  assert.equal(history.move(-1,"unfinished"),"say welcome");
  assert.equal(history.move(-1,"say welcome"),"list");
  assert.equal(history.move(1,"list"),"say welcome");
  assert.equal(history.move(1,"say welcome"),"unfinished");
  for (let i=0;i<120;i++) history.remember(String(i));
  assert.equal(history.entries.length,60);
  history.reset();
  assert.equal(history.move(-1,""),"");
});

function fixture() {
  const reads=[], writes=[], elements = new Map();
  function element() {
    const events = new Map();
    return {
      value:"", style:{}, dataset:{}, children:[], checked:true, classList:{add(){},toggle(){}},
      addEventListener:(name,fn)=>events.set(name,fn),
      removeEventListener:name=>events.delete(name),
      dispatch:(name,props={})=>events.get(name)?.({preventDefault(){},...props}),
      setAttribute(){}, querySelector:element, focus(){}, setSelectionRange(){},
      replaceChildren(){ this.children=[]; }, appendChild(e){ this.children.push(e); }
    };
  }
  const doc = Object.assign(element(),{ createElement:element, getElementById(id) {
    if(!elements.has(id)) elements.set(id,element());
    return elements.get(id);
  }});
  const el = id => doc.getElementById("console-"+id);
  const api = create(doc,async path=>{
    reads.push(path);
    return {json:async()=>({lines:[{id:11,text:"<svg onload=bad()>"}],last:11})};
  },async(path,data)=>{
    writes.push({path,data});
    return data.command==="forbidden" ? {error:"Not allowed"} : {success:true};
  });
  return {api,el,reads,writes,doc};
}

const flush = () => new Promise(setImmediate);

test("only polls when visible, resumes at the last cursor, and disposes sensitive state", async t => {
  const {api,el,reads,doc} = fixture();
  t.after(()=>api.dispose());
  api.activate(true);
  await flush();
  assert.deepEqual(reads,["/api/console?after=0"]);
  const span=el("log").children[0].children[0];
  assert.equal(span.textContent,"<svg onload=bad()>");
  assert.equal(span.innerHTML,undefined);
  api.activate(false);
  await doc.dispatch("visibilitychange");
  assert.equal(reads.length,1);
  api.activate(true);
  await flush();
  assert.equal(reads.at(-1),"/api/console?after=11");
  el("clear").dispatch("click");
  assert.equal(el("log").children.length,0);
  el("pause").dispatch("click");
  await doc.dispatch("visibilitychange");
  assert.equal(reads.length,2);
  el("command").value="secret";
  api.dispose();
  assert.equal(el("command").value,"");
  assert.equal(el("log").children.length,0);
});

test("command input is independently authorized and failed sends preserve drafts", async t => {
  const {api,el,writes} = fixture();
  t.after(()=>api.dispose());
  api.activate(true);
  api.setCommands(false);
  assert.equal(el("form").hidden,true);
  el("command").value="list";
  await el("form").dispatch("submit");
  assert.deepEqual(writes,[]);
  api.setCommands(true);
  el("command").value="/say hi";
  await el("form").dispatch("submit");
  assert.deepEqual(writes,[{path:"/api/console",data:{command:"say hi"}}]);
  assert.equal(el("command").value,"");
  el("command").value="forbidden";
  await el("form").dispatch("submit");
  assert.equal(el("command").value,"forbidden");
  assert.equal(el("feedback").textContent,"Not allowed");
  el("command").dispatch("keydown",{key:"ArrowUp"});
  assert.equal(el("command").value,"say hi");
  api.setCommands(false);
  assert.equal(el("command").value,"");
});
