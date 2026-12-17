"""Los exámenes de Iara: elegir la oración bien escrita entre dos, y escribir oraciones que revisa LanguageTool."""
import json, random, re, time, urllib.parse, urllib.request

SIN_TILDE = str.maketrans("áéíóú", "aeiou")
CAMBIO_GENERO = {"el": "la", "la": "el", "los": "las", "las": "los", "un": "una", "una": "un", "unos": "unas", "unas": "unos", "este": "esta", "esta": "este"}
CAMBIO_NUMERO = {"los": "el", "las": "la", "unos": "un", "unas": "una"}

def estropear(o, tema, rnd):
    """Le mete un error de un tipo a una oración correcta. Devuelve None si no se puede."""
    p = o.split(" ")
    if tema == "concordancia":
        i = [k for k, w in enumerate(p) if w.lower() in CAMBIO_GENERO]
        if not i: return None
        k = rnd.choice(i); w = p[k]; n = CAMBIO_GENERO[w.lower()]; p[k] = n.capitalize() if w[0].isupper() else n
    elif tema == "numero":
        i = [k for k, w in enumerate(p) if w.lower() in CAMBIO_NUMERO]
        if not i: return None
        k = rnd.choice(i); w = p[k]; n = CAMBIO_NUMERO[w.lower()]; p[k] = n.capitalize() if w[0].isupper() else n
    elif tema == "verbos":
        i = [k for k, w in enumerate(p) if re.fullmatch(r"\w{4,}(aron|ieron|aban|ían|an|en)", w)]
        if not i: return None
        k = rnd.choice(i); w = p[k]
        p[k] = re.sub(r"(aron)$", "ó", w) if w.endswith("aron") else re.sub(r"(ieron)$", "ió", w) if w.endswith("ieron") else w[:-1]
    elif tema == "tildes":
        i = [k for k, w in enumerate(p) if re.search(r"[áéíóú]", w)]
        if not i: return None
        k = rnd.choice(i); p[k] = p[k].translate(SIN_TILDE)
    elif tema == "orden":
        if len(p) < 6: return None
        k = rnd.randrange(1, len(p) - 2); p[k], p[k + 1] = p[k + 1], p[k]
    elif tema == "signos":
        i = [k for k, w in enumerate(p[:-1]) if w.endswith(",")]   # la coma se corre a un lugar equivocado (mismo largo)
        if not i: return None
        k = rnd.choice(i); p[k] = p[k][:-1]; p[k + 1] = p[k + 1] + ","
    r = " ".join(p)
    return r if r != o else None

def examen_gramatica(modelo, tok, oraciones, temas, por_tema=150, semilla=0):
    rnd = random.Random(semilla); notas = {}
    for tema in temas:
        bien = total = 0; ejemplos = []
        for o in rnd.sample(oraciones, min(len(oraciones), por_tema * 4)):
            m = estropear(o, tema, rnd)
            if not m: continue
            a, b = tok.encode(o).ids, tok.encode(m).ids
            if len(a) > 120 or len(b) > 120: continue
            ok = modelo.logprob(a) > modelo.logprob(b)
            bien += ok; total += 1
            if not ok and len(ejemplos) < 2: ejemplos.append({"bien": o, "eligio": m})
            if total >= por_tema: break
        notas[tema] = {"nota": round(100 * bien / max(1, total)), "preguntas": total, "fallos": ejemplos}
    return notas

def revisar_languagetool(textos):
    """Corrector gramatical gratuito (LanguageTool). Cuenta errores por cada 100 palabras."""
    errores, palabras, tipos = 0, 0, {}
    for t in textos:
        palabras += len(t.split())
        try:
            datos = urllib.parse.urlencode({"text": t, "language": "es"}).encode()
            req = urllib.request.Request("https://api.languagetool.org/v2/check", data=datos, headers={"User-Agent": "IaraEscuela/1.0"})
            with urllib.request.urlopen(req, timeout=20) as r: res = json.load(r)
            for m in res.get("matches", []):
                errores += 1; c = m.get("rule", {}).get("category", {}).get("name", "Otro"); tipos[c] = tipos.get(c, 0) + 1
            time.sleep(3.2)   # el servicio gratis permite unas 20 revisiones por minuto
        except Exception as e:
            print("languagetool:", e); return None
    return {"errores_cada_100": round(100 * errores / max(1, palabras), 1), "tipos": dict(sorted(tipos.items(), key=lambda x: -x[1])[:6])}
