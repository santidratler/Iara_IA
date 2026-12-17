"""Lo que Iara estudia cada día: Wikipedia en español, quién es ella, su práctica y las correcciones de Santi."""
import json, os, random, re, time, urllib.parse, urllib.request

UA = {"User-Agent": "IaraEscuela/1.0 (proyecto escolar gratuito; github.com/santidratler/Iara_IA)"}
RAIZ = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ESC = os.path.join(RAIZ, "escuela")

def pedir(url, intentos=3):
    for i in range(intentos):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=30) as r: return json.load(r)
        except Exception as e:
            if i == intentos - 1: raise
            time.sleep(2 + i * 3)

def wikipedia_al_azar(cuantos=1500, limite_seg=420):
    """Artículos al azar de Wikipedia en español (el texto completo, limpio). Cada día son otros."""
    textos, titulos, t0 = [], [], time.time()
    while len(textos) < cuantos and time.time() - t0 < limite_seg:
        try:
            d = pedir("https://es.wikipedia.org/w/api.php?" + urllib.parse.urlencode({"action": "query", "generator": "random", "grnnamespace": 0, "grnlimit": 20,
                      "prop": "extracts", "explaintext": 1, "exlimit": 20, "exchars": 6000, "format": "json"}))
        except Exception as e:
            print("wikipedia:", e); time.sleep(5); continue
        for p in (d.get("query") or {}).get("pages", {}).values():
            t = limpiar(p.get("extract", ""))
            if len(t) > 400:
                textos.append(t); titulos.append(p.get("title", ""))
        time.sleep(0.4)   # sin apurar a Wikipedia
    print(f"Wikipedia: {len(textos)} artículos")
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
