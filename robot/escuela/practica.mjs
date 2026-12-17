// Iara se practica sola: abre la app como un usuario (cuenta "robot"), se hace las preguntas del día y guarda las respuestas.
import { chromium } from "playwright";
import fs from "fs";
const URL = process.env.IARA_URL || "https://santidratler.github.io/Iara_IA/";
const preguntas = JSON.parse(fs.readFileSync(process.argv[2] || "preguntas-de-hoy.json", "utf8"));
const salida = process.argv[3] || "escuela/practica/ultimo.json";
const b = await chromium.launch(); const ctx = await b.newContext({ viewport: { width: 1280, height: 900 } });
await ctx.addInitScript(() => { try { localStorage.setItem("iara_practica", "1"); localStorage.setItem("iara_voz", "false"); localStorage.setItem("iara_sonidos", "false"); localStorage.setItem("iara_resumenDiario", "false"); } catch (e) {} });
const pg = await ctx.newPage();
await pg.goto(URL, { waitUntil: "domcontentloaded" }); await pg.waitForTimeout(2500);
if (await pg.locator("#btnComenzar").isVisible().catch(() => false)) await pg.click("#btnComenzar");
await pg.fill("#email", process.env.ROBOT_EMAIL); await pg.fill("#clave", process.env.ROBOT_CLAVE); await pg.click("#btnEntrar");
await pg.waitForSelector("#preguntaInicio", { state: "visible", timeout: 30000 }); await pg.waitForTimeout(1500);
if (await pg.locator("#tutSaltar").count()) await pg.click("#tutSaltar");
const items = [];
for (const q of preguntas) {
  try {
    const sel = (await pg.locator("#preguntaChat").isVisible()) ? "#preguntaChat" : "#preguntaInicio";
    const n0 = await pg.locator(".msg.ia .acciones").count();
    await pg.fill(sel, q); await pg.press(sel, "Enter");
    await pg.waitForFunction((n) => document.querySelectorAll(".msg.ia .acciones").length > n, n0, { timeout: 45000 });
    const ultimo = pg.locator(".msg.ia").last();
    const respuesta = await ultimo.evaluate(m => { const c = m.children[1]; return [...c.children].slice(1).filter(x => !x.classList.contains("acciones")).map(x => x.innerText).join("\n").trim(); });
    const origen = await ultimo.locator(".acciones").innerText().catch(() => "");
    items.push({ pregunta: q, respuesta, origen: origen.replace(/^\d{2}:\d{2}\s*·\s*/, "").trim() });
    console.log("✓", q);
  } catch (e) { items.push({ pregunta: q, respuesta: "", error: String(e.message || e).slice(0, 120) }); console.log("✗", q, e.message); }
}
fs.mkdirSync(salida.replace(/\/[^/]+$/, ""), { recursive: true });
fs.writeFileSync(salida, JSON.stringify({ fecha: new Date().toISOString(), items }, null, 1));
console.log(`Práctica: ${items.filter(x => x.respuesta).length}/${items.length} respondidas`);
await b.close();
