// Robot de Iara: lee lo que Iara aprendió (anónimo) en Firebase y arma nucleo.json
// Lo ejecuta GitHub Actions. La clave secreta está en los Secrets de GitHub.
import { initializeApp, cert } from "firebase-admin/app";
import { getFirestore } from "firebase-admin/firestore";
import fs from "node:fs";

initializeApp({ credential: cert(JSON.parse(process.env.FIREBASE_SA)) });
const db = getFirestore();
const leer = async (nombre) => (await db.collection("aprendizaje").doc("datos").collection(nombre).get()).docs.map(d => d.data());

const votos = await leer("votos");
const sinRespuesta = await leer("sinRespuesta");

// Respuestas que gustaron: al menos 2 👍 y el doble de 👍 que de 👎
const favoritos = votos
  .filter(v => v.texto && (v.positivos || 0) >= 2 && (v.positivos || 0) >= 2 * (v.negativos || 0))
  .sort((a, b) => (b.positivos - (b.negativos || 0)) - (a.positivos - (a.negativos || 0)))
  .slice(0, 100).map(v => v.texto);

// Respuestas que no gustaron: al menos 3 👎 y el doble de 👎 que de 👍
const evitar = votos
  .filter(v => v.texto && (v.negativos || 0) >= 3 && (v.negativos || 0) >= 2 * (v.positivos || 0))
  .map(v => v.texto).sort();

// Cómo le va a cada tipo de respuesta (Wikipedia, clima, calculadora...)
const tipos = {};
for (const v of votos) {
  const t = v.tipo || "otro";
  tipos[t] = tipos[t] || { positivos: 0, negativos: 0 };
  tipos[t].positivos += v.positivos || 0; tipos[t].negativos += v.negativos || 0;
}

// Preguntas que Iara no supo responder (para que Santi les agregue respuesta)
const pendientes = sinRespuesta.sort((a, b) => (b.veces || 0) - (a.veces || 0)).slice(0, 50)
  .map(s => ({ tema: s.tema, veces: s.veces || 0 }));

// Respuestas que Santi escribió a mano en respuestas.json
let respuestas = {};
try { respuestas = JSON.parse(fs.readFileSync("respuestas.json", "utf8")); }
catch (e) { console.log("No hay respuestas.json o tiene un error:", e.message); }
const normalizar = (t) => t.normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase()
  .replace(/[^a-z0-9ñ ]/g, "").replace(/\s+/g, " ").trim();
const respuestasLimpias = {};
for (const [pregunta, respuesta] of Object.entries(respuestas)) {
  if (typeof respuesta === "string" && respuesta.trim()) respuestasLimpias[normalizar(pregunta)] = respuesta.trim().slice(0, 1000);
}

const nucleo = { favoritos, evitar, respuestas: respuestasLimpias, tipos, pendientes };
fs.writeFileSync("nucleo.json", JSON.stringify(nucleo, null, 2) + "\n");
console.log(`Núcleo listo: ${favoritos.length} favoritos, ${evitar.length} a evitar, ${Object.keys(respuestasLimpias).length} respuestas, ${pendientes.length} pendientes.`);
