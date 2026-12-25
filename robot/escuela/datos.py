"""Lo que Iara estudia cada día: Wikipedia en español, quién es ella, su práctica y las correcciones de Santi."""
import gzip, json, os, random, re, time, urllib.error, urllib.parse, urllib.request

UA = {"User-Agent": "IaraEscuela/1.0 (proyecto escolar gratuito; github.com/santidratler/Iara_IA)"}
RAIZ = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ESC = os.path.join(RAIZ, "escuela")

def pedir(url, intentos=5):
    """Pide un JSON. Si el servidor dice 429 (demasiados pedidos), espera lo que pide (Retry-After) y reintenta."""
    for i in range(intentos):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=30) as r: return json.load(r)
        except urllib.error.HTTPError as e:
            if i == intentos - 1: raise
            if e.code == 429:
                try: espera = int(e.headers.get("Retry-After", ""))
                except ValueError: espera = 0
                time.sleep(min(120, max(espera, 15 * (i + 1))))
            else:
                time.sleep(2 + i * 3)
        except Exception:
            if i == intentos - 1: raise
            time.sleep(2 + i * 3)

def wikipedia_al_azar(cuantos=1500, limite_seg=600, cache_dir=None):
    """Artículos al azar de Wikipedia en español (el texto completo, limpio). Cada día son otros.
    Si Wikipedia no contesta (por ejemplo, error 429), usa los artículos guardados de días anteriores
    (cache_dir/wiki.json.gz, que viaja en el release "cerebro"), así la clase nunca se queda sin material."""
    textos, titulos, t0, fallos = [], [], time.time(), 0
    while len(textos) < cuantos and time.time() - t0 < limite_seg and fallos < 8:
        try:
            d = pedir("https://es.wikipedia.org/w/api.php?" + urllib.parse.urlencode({"action": "query", "generator": "random", "grnnamespace": 0, "grnlimit": 20,
                      "prop": "extracts", "explaintext": 1, "exlimit": 20, "exchars": 6000, "format": "json", "maxlag": 5}))
            fallos = 0
        except Exception as e:
            fallos += 1; print("wikipedia:", e); time.sleep(10); continue
        for p in (d.get("query") or {}).get("pages", {}).values():
            t = limpiar(p.get("extract", ""))
            if len(t) > 400:
                textos.append(t); titulos.append(p.get("title", ""))
        time.sleep(1.5)   # sin apurar a Wikipedia
    print(f"Wikipedia: {len(textos)} artículos nuevos")
    if cache_dir:
        arch = os.path.join(cache_dir, "wiki.json.gz")
        viejos = []
        if os.path.exists(arch):
            try: viejos = json.load(gzip.open(arch, "rt", encoding="utf-8"))
            except Exception as e: print("cache wikipedia:", e)
        if len(textos) < cuantos // 3 and viejos:
            faltan = cuantos - len(textos)
            extra = random.sample(viejos, min(faltan, len(viejos)))
            print(f"Wikipedia casi no contestó: uso {len(extra)} artículos guardados de días anteriores")
            textos += [x["t"] for x in extra]; titulos += [x["titulo"] for x in extra]
        nuevos = [{"titulo": a, "t": b} for a, b in zip(titulos, textos)]
        vistos, junta = set(), []
        for x in nuevos + viejos:                       # guarda hasta 4000 artículos, los más nuevos primero
            if x["titulo"] in vistos: continue
            vistos.add(x["titulo"]); junta.append(x)
        try: json.dump(junta[:4000], gzip.open(arch, "wt", encoding="utf-8"), ensure_ascii=False)
        except Exception as e: print("cache wikipedia:", e)
    return textos, titulos

def limpiar(t):
    t = re.sub(r"\n=+ (Referencias|Enlaces externos|Bibliografía|Véase también|Notas).*", "", t, flags=re.S)
    t = re.sub(r"\n=+[^=\n]+=+\n", "\n", t)
    t = re.sub(r"\([^()]{0,80}\)", "", t)        # paréntesis cortos (fechas, pronunciaciones)
    t = re.sub(r"[ \t]+", " ", t)
    return re.sub(r"\n{2,}", "\n", t).strip()

def oraciones(t):
    return [o.strip() for o in re.split(r"(?<=[.!?])\s+(?=[A-ZÁÉÍÓÚÑ¿¡])", t) if 25 <= len(o.strip()) <= 300]

# Para enfocar la clase: qué oraciones tienen cada tema de gramática
TEMAS = {
    "concordancia": re.compile(r"\b(el|la|los|las|un|una|unos|unas)\s+\w+\s+\w+(o|a|os|as)\b", re.I),
    "numero": re.compile(r"\b(los|las|unos|unas)\s+\w+s\b", re.I),
    "verbos": re.compile(r"\b\w{3,}(aron|ieron|aba|aban|ía|ían|ará|erá|irá|ó)\b"),
    "tildes": re.compile(r"[áéíóú]"),
    "orden": re.compile(r"\w+ \w+ \w+ \w+ \w+ \w+"),
    "signos": re.compile(r"[,;:]"),
}

def quien_soy():
    """El texto que escribió Santi. Se estudia tal cual y en primera persona (cambiando 'Sos' por 'Soy', etc.)."""
    p = os.path.join(ESC, "quien-soy.txt")
    if not os.path.exists(p): return []
    lineas = [l.strip() for l in open(p, encoding="utf-8") if l.strip() and not l.startswith("#")]
    yo = []
    for l in lineas:
        y = l
        for a, b in [(r"\bSos\b", "Soy"), (r"\bsos\b", "soy"), (r"\bTu tarea\b", "Mi tarea"), (r"\btu tarea\b", "mi tarea"), (r"\bTenés\b", "Tengo"), (r"\btenés\b", "tengo"),
                     (r"\bTe llamás\b", "Me llamo"), (r"\bte llamás\b", "me llamo"), (r"\bTu\b", "Mi"), (r"\btu\b", "mi"), (r"\bpodés\b", "puedo"), (r"\bPodés\b", "Puedo")]:
            y = re.sub(a, b, y)
        yo.append(y)
    return lineas + yo + [f"Pregunta: ¿Quién sos?\nIara: {y}" for y in yo]

def practica_de_hoy():
    p = os.path.join(ESC, "practica", "ultimo.json")
    if not os.path.exists(p): return []
    try: items = json.load(open(p, encoding="utf-8")).get("items", [])
    except Exception: return []
    return [f"Pregunta: {x['pregunta']}\nIara: {x['respuesta'][:600]}" for x in items if x.get("respuesta") and not x.get("error")]

def correcciones_de_santi():
    """Lo que Santi corrigió en el monitor (Firestore). Es lo más importante: se estudia muchas veces."""
    sa = os.environ.get("FIREBASE_SA")
    if not sa: return []
    try:
        import firebase_admin
        from firebase_admin import credentials, firestore
        if not firebase_admin._apps: firebase_admin.initialize_app(credentials.Certificate(json.loads(sa)))
        db = firestore.client()
        docs = db.collection("escuela").document("datos").collection("correcciones").stream()
        out = []
        for d in docs:
            x = d.to_dict()
            if x.get("correccion"): out.append(f"Pregunta: {x.get('pregunta','')}\nIara: {x['correccion']}")
            elif x.get("voto") == 1 and x.get("respuesta"): out.append(f"Pregunta: {x.get('pregunta','')}\nIara: {x['respuesta'][:600]}")
        print(f"Correcciones de Santi: {len(out)}")
        return out
    except Exception as e:
        print("correcciones:", e); return []


def charlas_de_usuarios(dias_guardado=180):
    """Charlas que los usuarios aceptaron compartir (anónimas, sin nombre ni mail).
    Las que tienen más de 6 meses se BORRAN, como promete el video de Iara."""
    sa = os.environ.get("FIREBASE_SA")
    if not sa: return []
    try:
        import firebase_admin, datetime
        from firebase_admin import credentials, firestore
        if not firebase_admin._apps: firebase_admin.initialize_app(credentials.Certificate(json.loads(sa)))
        db = firestore.client()
        col = db.collection("escuela").document("datos").collection("charlas")
        limite = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=dias_guardado)
        borradas = 0
        for d in col.where("fecha", "<", limite).limit(2000).stream():
            d.reference.delete(); borradas += 1
        out = []
        for d in col.order_by("fecha", direction=firestore.Query.DESCENDING).limit(8000).stream():
            x = d.to_dict(); q, a = (x.get("pregunta") or "").strip(), (x.get("respuesta") or "").strip()
            if len(q) < 2 or len(a) < 2: continue
            out.append(f"Pregunta: {q}\nIara: {a[:600]}")
        print(f"Charlas de usuarios: {len(out)} (borradas por tener más de {dias_guardado} días: {borradas})")
        return out
    except Exception as e:
        print("charlas:", e); return []
