"""LA CLASE DIARIA DE IARA
1) Repasa lo que sabía  2) Junta el material del día  3) Estudia N minutos (sobre todo gramática en español)
4) Rinde el examen  5) El corrector decide qué estudiar mañana  6) Escribe la libreta y guarda el cerebro."""
import json, math, os, random, sys, time, datetime
import torch
from tokenizers import Tokenizer, models, pre_tokenizers, decoders, trainers
sys.path.insert(0, os.path.dirname(__file__))
from modelo import IaraGPT
import datos, evaluar

T0 = time.time()
CEREBRO = os.environ.get("CEREBRO_DIR", "cerebro")        # lo baja/sube el robot (release "cerebro" de GitHub)
os.makedirs(CEREBRO, exist_ok=True)
CONF = json.load(open(os.path.join(datos.ESC, "config.json"), encoding="utf-8"))
MIN_ESTUDIO = float(os.environ.get("MINUTOS", CONF.get("minutos", 60)))
PLAN_P = os.path.join(datos.ESC, "plan.json")
PLAN = json.load(open(PLAN_P, encoding="utf-8")) if os.path.exists(PLAN_P) else {"foco": {}, "dia": 0}
DIA = PLAN.get("dia", 0) + 1
torch.manual_seed(DIA); random.seed(DIA)
torch.set_num_threads(os.cpu_count() or 4)
print(f"=== Día de clase n.º {DIA} · {MIN_ESTUDIO:g} minutos ===")

# ---------- 1) Material del día ----------
wiki, titulos = datos.wikipedia_al_azar(CONF.get("articulos_por_dia", 500), cache_dir=CEREBRO) if not os.environ.get("TEXTO_PRUEBA") else (open(os.environ["TEXTO_PRUEBA"], encoding="utf-8").read().split("\n\n"), [])
todas = [o for t in wiki for o in datos.oraciones(t)]
random.shuffle(todas)
examen_or = todas[:1500]            # estas no se estudian: son para el examen (Iara no las vio nunca)
estudio_or = todas[1500:] if len(todas) > 3000 else todas[len(todas) // 4:]
identidad = datos.quien_soy()
practica = datos.practica_de_hoy()
santi = datos.correcciones_de_santi()
charlas = datos.charlas_de_usuarios()
if not estudio_or:                       # sin Wikipedia ni guardado: estudia lo suyo para no caerse
    estudio_or = [o for t in identidad + santi + practica + charlas for o in datos.oraciones(t)] or identidad + santi + practica + charlas
    examen_or = examen_or or estudio_or[: max(1, len(estudio_or) // 4)]
    print("⚠️ Hoy no hubo material de Wikipedia: Iara estudia solo lo suyo")
if not estudio_or:
    sys.exit("No hay nada para estudiar hoy (Wikipedia no contestó y no hay material guardado).")
print(f"Oraciones: {len(estudio_or)} para estudiar, {len(examen_or)} para el examen · identidad {len(identidad)} · práctica {len(practica)} · correcciones {len(santi)}")

# ---------- 2) El diccionario de tokens (se crea el primer día y no cambia más) ----------
tok_arch = os.path.join(CEREBRO, "tokens.json")
if not os.path.exists(tok_arch):
    tk = Tokenizer(models.BPE())
    tk.pre_tokenizer = pre_tokenizers.ByteLevel(add_prefix_space=False); tk.decoder = decoders.ByteLevel()
    tk.train_from_iterator(estudio_or + identidad * 20, trainers.BpeTrainer(vocab_size=8000, min_frequency=2, special_tokens=["<|fin|>"],
                           initial_alphabet=pre_tokenizers.ByteLevel.alphabet()))
    tk.save(tok_arch); print("Diccionario de tokens creado")
tok = Tokenizer.from_file(tok_arch)
FIN = tok.token_to_id("<|fin|>")

# ---------- 3) El cerebro ----------
ruta = os.path.join(CEREBRO, "iara.pt")
if os.path.exists(ruta):
    est = torch.load(ruta, map_location="cpu", weights_only=False)
    modelo = IaraGPT(**est["cfg"]); modelo.load_state_dict(est["pesos"]); paso = est["paso"]
    opt = torch.optim.AdamW(modelo.parameters(), lr=3e-4, weight_decay=0.1, betas=(0.9, 0.95))
    try: opt.load_state_dict(est["opt"])
    except Exception: pass
    print(f"Cerebro cargado: {modelo.parametros():,} números, {paso:,} pasos de estudio")
else:
    modelo = IaraGPT(vocab=8000, **CONF.get("modelo", {})); paso = 0
    opt = torch.optim.AdamW(modelo.parameters(), lr=3e-4, weight_decay=0.1, betas=(0.9, 0.95))
    print(f"Cerebro nuevo: {modelo.parametros():,} números")
CTX = modelo.cfg["contexto"]

# ---------- 4) Armar la clase según el plan (el foco son los temas de gramática más flojos) ----------
foco = PLAN.get("foco", {})          # ej: {"verbos": 0.3, "concordancia": 0.2}
grupos = {t: [o for o in estudio_or if rx.search(o)] for t, rx in datos.TEMAS.items()}
def elegir_texto():
    r = random.random()
    if santi and r < 0.06: return random.choice(santi)                 # lo que corrigió Santi: lo más importante
    if identidad and r < 0.10: return random.choice(identidad)         # quién es ella
    if practica and r < 0.18: return random.choice(practica)           # cómo responde
    if charlas and r < 0.24: return random.choice(charlas)             # charlas de los usuarios (y lo que le enseñaron)
    acum = 0.24
    for t, peso in foco.items():                                        # temas flojos de gramática
        acum += peso * 0.5
        if r < acum and grupos.get(t): return " ".join(random.choice(grupos[t]) for _ in range(3))
    return " ".join(random.choice(estudio_or) for _ in range(4))         # lectura general
def lote(n=32):
    X = []
    while len(X) < n:
        ids = tok.encode(elegir_texto()).ids + [FIN]
        if len(ids) < 8: continue
        if len(ids) < CTX + 1: ids = ids + tok.encode(elegir_texto()).ids + [FIN]
        ids = (ids * 3)[: CTX + 1] if len(ids) < CTX + 1 else ids
        i = random.randint(0, len(ids) - CTX - 1); X.append(ids[i: i + CTX + 1])
    t = torch.tensor(X); return t[:, :-1], t[:, 1:]
def tasa(p):   # arranca suave, sube, y después baja de a poco hasta un mínimo
    if p < 400: return 6e-4 * (p + 1) / 400
    return max(1e-4, 6e-4 * 0.5 * (1 + math.cos(math.pi * min(1, (p - 400) / 60000))))

# ---------- 5) ¡A estudiar! ----------
reserva = float(os.environ.get("RESERVA_MIN", 7))    # minutos que se guardan para el examen y la libreta
fin_estudio = T0 + max(1, MIN_ESTUDIO - reserva) * 60
modelo.train(); perdidas = []; pasos_hoy = 0; tokens_hoy = 0
while time.time() < fin_estudio:
    for g in opt.param_groups: g["lr"] = tasa(paso)
    x, y = lote(32)
    _, perdida = modelo(x, y)
    opt.zero_grad(set_to_none=True); perdida.backward()
    torch.nn.utils.clip_grad_norm_(modelo.parameters(), 1.0); opt.step()
    paso += 1; pasos_hoy += 1; tokens_hoy += x.numel(); perdidas.append(perdida.item())
    if pasos_hoy % 100 == 0: print(f"  paso {paso:,} · error {sum(perdidas[-100:]) / 100:.3f} · {int((time.time() - T0) / 60)} min")
print(f"Estudió {pasos_hoy:,} pasos ({tokens_hoy:,} tokens)")

# ---------- 6) Examen ----------
notas = evaluar.examen_gramatica(modelo, tok, examen_or, list(datos.TEMAS), por_tema=CONF.get("preguntas_examen", 120), semilla=DIA)
promedio = round(sum(n["nota"] for n in notas.values()) / len(notas))
comienzos = ["La ciudad de", "El avión", "Hola, soy Iara y", "En el año", "Los animales", "Mi tarea es", "Pregunta: ¿Quién sos?\nIara:"]
muestras = []
for c in comienzos:
    ids = torch.tensor([tok.encode(c).ids])
    out = modelo.escribir(ids, n=36, fin=FIN)[0].tolist()
    muestras.append(tok.decode([i for i in out if i != FIN]).strip())
lt = evaluar.revisar_languagetool(muestras[:5]) if not os.environ.get("TEXTO_PRUEBA") else None
error_medio = round(sum(perdidas[-200:]) / max(1, len(perdidas[-200:])), 3) if perdidas else None
print("Notas:", {t: n["nota"] for t, n in notas.items()}, "promedio", promedio)

# ---------- 7) El corrector arma el plan de mañana ----------
flojos = sorted(notas.items(), key=lambda x: x[1]["nota"])
foco_nuevo = {}
for t, n in flojos[:3]:
    if n["nota"] < 90: foco_nuevo[t] = round(min(0.4, (90 - n["nota"]) / 100 + 0.1), 2)
consejos = []
for t, peso in foco_nuevo.items(): consejos.append(f"Mañana estudia más «{t}» (nota {notas[t]['nota']}).")
if lt and lt["errores_cada_100"] > 15: consejos.append("Escribe con muchos errores todavía: más lectura de oraciones bien escritas.")
if promedio >= 92 and DIA >= 14: consejos.append("¡Ya escribe muy bien! Se puede bajar el tiempo de estudio en escuela/config.json.")
json.dump({"dia": DIA, "foco": foco_nuevo, "consejos": consejos, "fecha": datetime.date.today().isoformat()}, open(PLAN_P, "w", encoding="utf-8"), ensure_ascii=False, indent=1)

# ---------- 8) Libreta e historial ----------
libreta = {"dia": DIA, "fecha": datetime.datetime.now(datetime.timezone.utc).isoformat(), "minutos": round((time.time() - T0) / 60), "pasos_totales": paso, "pasos_hoy": pasos_hoy,
           "tokens_hoy": tokens_hoy, "error": error_medio, "notas": notas, "promedio": promedio, "languagetool": lt, "muestras": muestras,
           "plan_manana": consejos or ["Seguir leyendo y practicando 📚"], "parametros": modelo.parametros(),
           "material": {"wikipedia": len(wiki), "oraciones": len(estudio_or), "identidad": len(identidad), "practica": len(practica), "correcciones_santi": len(santi), "charlas": len(charlas)}}
json.dump(libreta, open(os.path.join(datos.ESC, "libreta.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
hp = os.path.join(datos.ESC, "historial.json")
hist = json.load(open(hp, encoding="utf-8")) if os.path.exists(hp) else []
hist.append({"dia": DIA, "fecha": libreta["fecha"][:10], "promedio": promedio, "error": error_medio, "notas": {t: n["nota"] for t, n in notas.items()},
             "lt": lt["errores_cada_100"] if lt else None, "muestra": muestras[1][:140]})
json.dump(hist[-365:], open(hp, "w", encoding="utf-8"), ensure_ascii=False, indent=1)

# ---------- 9) Guardar el cerebro (para mañana y para usarlo en Iara) ----------
torch.save({"cfg": modelo.cfg, "pesos": modelo.state_dict(), "opt": opt.state_dict(), "paso": paso}, ruta)
mitad = {k: v.half() for k, v in modelo.state_dict().items() if k != "salida.weight"}
torch.save({"cfg": modelo.cfg, "pesos": mitad}, os.path.join(CEREBRO, "iara-liviano.pt"))
print(f"Listo en {round((time.time() - T0) / 60, 1)} min. Promedio {promedio}/100")
