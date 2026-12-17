"""Arma las preguntas de práctica del día: las que escribió Santi + las que Iara se inventa con moldes."""
import json, os, random, sys, urllib.parse
from datos import ESC, pedir

CIUDADES = ["Ushuaia", "Río Grande", "Tolhuin", "Buenos Aires", "Córdoba", "Rosario", "Mendoza", "Bariloche", "Salta", "Mar del Plata", "El Calafate",
            "Madrid", "Londres", "París", "Tokio", "Nueva York", "Santiago de Chile", "Montevideo", "Lima", "Roma", "Sídney", "Ciudad de México"]
MOLDES_FIJOS = ["¿Quién sos?", "¿Qué podés hacer?", "Contame un chiste", "¿Cómo estás?", "Dato curioso", "dólar hoy", "resumen del día",
                "¿Cuándo es el próximo feriado?", "¿Qué hora es?", "Hola, ¿todo bien?"]

def temas_de_wikipedia(n):
    try:
        d = pedir("https://es.wikipedia.org/w/api.php?" + urllib.parse.urlencode({"action": "query", "list": "random", "rnnamespace": 0, "rnlimit": 40, "format": "json"}))
        t = [x["title"] for x in d["query"]["random"] if len(x["title"]) < 40 and not any(c.isdigit() for c in x["title"]) and "(" not in x["title"]]
        return t[:n]
    except Exception as e:
        print("temas:", e); return []

def de_santi():
    p = os.path.join(ESC, "preguntas.txt")
    if not os.path.exists(p): return []
    return [l.strip() for l in open(p, encoding="utf-8") if l.strip() and not l.lstrip().startswith("#")]

def armar(total=30, semilla=None):
    rnd = random.Random(semilla)
    propias = de_santi(); rnd.shuffle(propias)
    lista = propias[: total // 3]
    temas = temas_de_wikipedia(total)
    moldes = []
    for t in temas[: total // 3]: moldes.append(rnd.choice(["¿Qué es {}?", "Contame sobre {}", "¿Qué sabés de {}?", "Hablame de {}"]).format(t))
    for _ in range(3): moldes.append(rnd.choice(["¿Cómo está el clima en {}?", "clima en {}", "¿Qué temperatura hace en {}?"]).format(rnd.choice(CIUDADES)))
    a, b = rnd.randint(2, 999), rnd.randint(2, 99)
    moldes += [f"¿Cuánto es {a} por {b}?", f"escribí {rnd.randint(1000, 9999999):,} pesos en letras".replace(",", "."), f"{rnd.randint(1, 300)} nudos a km/h"]
    moldes += rnd.sample(MOLDES_FIJOS, 4)
    rnd.shuffle(moldes)
    lista += moldes[: total - len(lista)]
    return lista

if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "preguntas-de-hoy.json"
    n = int(json.load(open(os.path.join(ESC, "config.json"))).get("preguntas_por_dia", 30)) if os.path.exists(os.path.join(ESC, "config.json")) else 30
    l = armar(n); json.dump(l, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1); print(f"{len(l)} preguntas para hoy")
