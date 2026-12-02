#!/usr/bin/env python3
"""Génère app/src/main/resources/dtc_generic.txt : codes génériques SAE J2012 titrés en fr / en / de / ru / es.

  git clone https://github.com/Wal33D/dtc-database   # commit 04c43d7 (16/02/2026)
  python3 tools/dtc/generic/gen_generic.py dtc-database/data/dtc_codes.db

Source des descriptions anglaises : Wal33D/dtc-database (licence MIT, voir LICENSE-dtc-database).
Seuls les codes génériques sont gardés (P0 / P2 / P34-P39, B0 / B3, C0 / C3, U0 / U3) et ceux de dtc_p0.txt sont exclus.
Ligne : CODE|Système|Gravité|fr|en|de|ru|es. Les titres sont assemblés depuis le glossaire écrit à la main :
g_s*.txt (éléments) et g_mods.txt (calculateurs), une ligne « anglais‖fr‖de‖ru‖es », # = lettre ou numéro repris
de l'original (#1, #2… pour en changer l'ordre)."""
import sys, re, glob, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from load import generic
from parse import parse

HERE = os.path.dirname(os.path.abspath(__file__))
L = 4  # fr de ru es

def gloss(files):
    d = {}
    for f in sorted(files):
        for line in open(f, encoding="utf-8"):
            line = line.rstrip("\n")
            if "‖" not in line: continue
            p = line.split("‖")
            assert len(p) == 5, (f, line)
            d[p[0]] = p[1:]
    return d

STEMS = gloss(glob.glob(HERE + "/g_s*.txt"))
MODS = gloss([HERE + "/g_mods.txt"])

# État sans « Circuit » : fr de ru es
ST = {
 "Range/Performance": ("plage / performances", "Bereich / Funktion", "диапазон / эффективность", "rango / rendimiento"),
 "Intermittent/Erratic": ("intermittent / erratique", "sporadisch / unplausibel", "прерывисто / нестабильно", "intermitente / errático"),
 "Intermittent": ("intermittent", "sporadisch", "прерывисто", "intermitente"),
 "Low": ("valeur basse", "zu niedrig", "низкое значение", "valor bajo"),
 "High": ("valeur haute", "zu hoch", "высокое значение", "valor alto"),
 "Open": ("circuit ouvert", "Stromkreis offen", "обрыв цепи", "circuito abierto"),
 "Short to Ground": ("court-circuit à la masse", "Kurzschluss nach Masse", "замыкание на массу", "cortocircuito a masa"),
 "Short to Battery": ("court-circuit au plus", "Kurzschluss nach Plus", "замыкание на плюс", "cortocircuito a positivo"),
 "Shorted": ("court-circuit", "Kurzschluss", "короткое замыкание", "cortocircuito"),
 "Malfunction": ("défaut", "Fehlfunktion", "неисправность", "avería"),
 "Failure": ("défaillance", "Ausfall", "отказ", "fallo"),
 "Performance": ("performances", "Funktion", "эффективность", "rendimiento"),
 "Erratic": ("erratique", "unplausibel", "нестабильно", "errático"),
 "Low Voltage": ("tension basse", "Spannung niedrig", "низкое напряжение", "tensión baja"),
 "High Voltage": ("tension haute", "Spannung hoch", "высокое напряжение", "tensión alta"),
 "Low Input": ("entrée basse", "Eingang niedrig", "низкий уровень входа", "entrada baja"),
 "High Input": ("entrée haute", "Eingang hoch", "высокий уровень входа", "entrada alta"),
 "No Activity": ("aucune activité", "keine Aktivität", "нет активности", "sin actividad"),
 "No Signal": ("aucun signal", "kein Signal", "нет сигнала", "sin señal"),
 "Performance/Stuck Off": ("performances / blocage à l'arrêt", "Funktion / bleibt aus", "эффективность / не включается", "rendimiento / bloqueo desactivado"),
 "Performance/Stuck On": ("performances / blocage en marche", "Funktion / bleibt an", "эффективность / не выключается", "rendimiento / bloqueo activado"),
 "Stuck Open": ("blocage en position ouverte", "offen blockiert", "заклинивание в открытом положении", "bloqueo en posición abierta"),
 "Stuck Closed": ("blocage en position fermée", "geschlossen blockiert", "заклинивание в закрытом положении", "bloqueo en posición cerrada"),
 "Stuck On": ("blocage en marche", "bleibt eingeschaltet", "не выключается", "bloqueo activado"),
 "Stuck Off": ("blocage à l'arrêt", "bleibt ausgeschaltet", "не включается", "bloqueo desactivado"),
 "Stuck": ("blocage", "blockiert", "заклинивание", "bloqueo"),
 "Stuck/Open": ("blocage / ouvert", "blockiert / offen", "заклинивание / обрыв", "bloqueo / abierto"),
 "Not Learned": ("non appris", "nicht angelernt", "не обучено", "no aprendido"),
 "Missing Calibration": ("étalonnage manquant", "Kalibrierung fehlt", "отсутствует калибровка", "falta calibración"),
 "Performance/Too Low": ("performances / trop bas", "Funktion / zu niedrig", "эффективность / слишком низко", "rendimiento / demasiado bajo"),
 "Performance/Too High": ("performances / trop haut", "Funktion / zu hoch", "эффективность / слишком высоко", "rendimiento / demasiado alto"),
 "Performance/Too Slow": ("performances / trop lent", "Funktion / zu langsam", "эффективность / слишком медленно", "rendimiento / demasiado lento"),
 "Small Leak": ("petite fuite", "kleines Leck", "малая утечка", "fuga pequeña"),
 "High to Low": ("passage de haut à bas", "Wechsel von hoch nach niedrig", "переход с высокого на низкий", "paso de alto a bajo"),
 "Low to High": ("passage de bas à haut", "Wechsel von niedrig nach hoch", "переход с низкого на высокий", "paso de bajo a alto"),
 "Out Of Range": ("hors plage", "außerhalb des Bereichs", "вне диапазона", "fuera de rango"),
 "Over Temperature": ("surchauffe", "Übertemperatur", "перегрев", "sobretemperatura"),
 "Deterioration": ("détérioration", "Verschleiß", "износ", "deterioro"),
 "Leak": ("fuite", "Leck", "утечка", "fuga"),
 "Exceeded Learning Limit": ("limite d'apprentissage dépassée", "Lerngrenze überschritten", "превышен предел обучения", "límite de aprendizaje superado"),
 "Too Low": ("trop bas", "zu niedrig", "слишком низко", "demasiado bajo"),
 "Too High": ("trop haut", "zu hoch", "слишком высоко", "demasiado alto"),
 "Slow Response": ("réponse lente", "langsame Reaktion", "медленный отклик", "respuesta lenta"),
 "Mechanical": ("défaut mécanique", "mechanischer Fehler", "механическая неисправность", "fallo mecánico"),
 "Range": ("plage", "Bereich", "диапазон", "rango"),
 "Not Plausible": ("non plausible", "nicht plausibel", "неправдоподобно", "no plausible"),
}
ST["Out of Range"] = ST["Out Of Range"]
# Avec « Circuit » (sans sous-circuit) : formulations déjà utilisées par dtc_p0 / strings.tsv.
CIRC = {
 None: ("défaut de circuit", "Stromkreisfehler", "неисправность цепи", "avería de circuito"),
 "Low": ("signal bas", "Signal niedrig", "низкий сигнал", "señal baja"),
 "High": ("signal haut", "Signal hoch", "высокий сигнал", "señal alta"),
 "Intermittent": ("signal intermittent", "Signal sporadisch", "прерывистый сигнал", "señal intermitente"),
 "Intermittent/Erratic": ("signal intermittent / erratique", "Signal sporadisch / unplausibel", "прерывистый / нестабильный сигнал", "señal intermitente / errática"),
 "Open": ("défaut de circuit / circuit ouvert", "Stromkreisfehler / Stromkreis offen", "неисправность / обрыв цепи", "avería de circuito / circuito abierto"),
 "Range/Performance": ("plage / performances du circuit", "Bereich / Funktion des Stromkreises", "диапазон / эффективность цепи", "rango / rendimiento del circuito"),
 "Erratic": ("signal erratique", "Signal unplausibel", "нестабильный сигнал", "señal errática"),
 "Malfunction": ("défaut de circuit", "Stromkreisfehler", "неисправность цепи", "avería de circuito"),
 "Failure": ("défaut de circuit", "Stromkreisfehler", "неисправность цепи", "avería de circuito"),
 "Performance": ("performances du circuit", "Funktion des Stromkreises", "эффективность цепи", "rendimiento del circuito"),
}
# Sous-circuit : nom (fr, de, ru nominatif, es), ru au génitif/prépositionnel
SUB = {
 "Control": ("circuit de commande", "Ansteuerkreis", "цепь управления", "circuito de control", "цепи управления"),
 "Supply Voltage": ("circuit d'alimentation", "Versorgungskreis", "цепь питания", "circuito de alimentación", "цепи питания"),
 "Sense": ("circuit de mesure", "Messkreis", "измерительная цепь", "circuito de medición", "измерительной цепи"),
 "Feedback": ("circuit de retour", "Rückmeldekreis", "цепь обратной связи", "circuito de retroalimentación", "цепи обратной связи"),
}

def cond(p):
    st, mod, cid = p.get("state"), p.get("mod"), p.get("cid")
    if mod:
        f, de, ru, es, rug = SUB[mod]
        if cid: f, de, ru, es, rug = f + " " + cid, de + " " + cid, ru + " " + cid, es + " " + cid, rug + " " + cid
        if st in (None, "Malfunction", "Failure"):
            return ("défaut du " + f, "Fehler im " + de, "неисправность " + rug, "avería del " + es)
        if st == "Low": return (f + " bas", de + " niedrig", "низкий уровень в " + rug, es + " bajo")
        if st == "High": return (f + " haut", de + " hoch", "высокий уровень в " + rug, es + " alto")
        if st == "Open": return (f + " ouvert", de + " offen", "обрыв " + rug, es + " abierto")
        s = ST[st]
        return (f"{s[0]} ({f})", f"{s[1]} ({de})", f"{s[2]} ({ru})", f"{s[3]} ({es})")
    if p.get("circ"):
        s = CIRC.get(st) or ST[st]
        if cid: s = (f"{s[0]} (circuit {cid})", f"{s[1]} (Kreis {cid})", f"{s[2]} (цепь {cid})", f"{s[3]} (circuito {cid})")
        return s
    if st: return ST[st]
    return None

def fill(t, vals, where):
    if re.search(r"#\d", t):
        r = re.sub(r"#(\d)", lambda m: vals[int(m.group(1)) - 1], t)
        if "#" in r or len(set(re.findall(r"#(\d)", t))) != len(vals): raise ValueError(f"{where}: « {t} » / {vals}")
        return r
    n = t.count("#")
    if n != len(vals): raise ValueError(f"{where}: {n} # pour {vals} dans « {t} »")
    it = iter(vals)
    return re.sub("#", lambda m: next(it), t)

def extras(p, src):
    o2 = re.search(r"O2|HO2S|Oxygen|A/F Sensor|Air[ /]Fuel Ratio Sensor|Lambda", src, re.I) is not None
    out = []
    if p.get("cyl"): out.append(("cylindre " + p["cyl"], "Zylinder " + p["cyl"], "цилиндр " + p["cyl"], "cilindro " + p["cyl"]))
    t = p.get("tail")
    if t:
        m = re.fullmatch(r"(?:Bank (\d+))?\s*(?:Sensor (\d+))?", t)
        b, s = m.group(1), m.group(2)
        parts = []
        if b: parts.append(("banc " + b, "Bank " + b, "ряд " + b, "banco " + b))
        if s: parts.append((("sonde " if o2 else "capteur ") + s, ("Sonde " if o2 else "Sensor ") + s, "датчик " + s, ("sonda " if o2 else "sensor ") + s))
        out += parts
    if p.get("cold"): out.append(("démarrage à froid", "Kaltstart", "холодный пуск", "arranque en frío"))
    return out

PRE = {
 "Lost Communication With": ("Perte de communication avec {}", "Keine Kommunikation mit {}", "Потеря связи: {}", "Pérdida de comunicación con {}"),
 "Invalid Data Received From": ("Données invalides reçues de {}", "Ungültige Daten von {}", "Неверные данные: {}", "Datos no válidos recibidos de {}"),
 "Software Incompatibility With": ("Incompatibilité logicielle avec {}", "Software inkompatibel mit {}", "Несовместимость ПО: {}", "Incompatibilidad de software con {}"),
 "Control Module Communication With": ("Communication du calculateur avec {}", "Steuergerätekommunikation mit {}", "Связь блока управления: {}", "Comunicación del módulo de control con {}"),
}
def contract(fr, de, es):
    fr = re.sub(r"\bde le\b", "du", fr); fr = re.sub(r"\bde les\b", "des", fr)
    de = re.sub(r"\bvon dem\b", "vom", de)
    es = re.sub(r"\bde el\b", "del", es)
    return fr, de, es

def title(code, src):
    p = parse(src)
    ex = extras(p, p["src"])
    if p.get("pre"):
        m = MODS[p["stem"]]
        x = [fill(m[i], p["ids"], code) for i in range(L)]
        t = [PRE[p["pre"]][i].format(x[i]) for i in range(L)]
        t[0], t[1], t[3] = contract(t[0], t[1], t[3])
        c = None
    else:
        s = STEMS[p["stem"]]
        t = [fill(s[i], p["ids"], code) for i in range(L)]
        c = cond(p)
    if ex:
        t = [t[i] + " (" + ", ".join(e[i] for e in ex) + ")" for i in range(L)]
    if c:
        t = [t[i] + (", " if " : " in t[i] or ": " in t[i] else (" : " if i == 0 else ": ")) + c[i] for i in range(L)]
    t = [x[0].upper() + x[1:] for x in t]
    return t

# --- Système et gravité (d'après le titre anglais) ---
SYS = [
 ("Network", r"^U"),
 ("Body", r"^[BC]"),
 ("Timing", r"cylinder \d+ (?:deactivation|intake valve|exhaust valve)"),
 ("Boost", r"turbo|supercharg|boost|wastegate|charge air"),
 ("Exhaust", r"catalyst|\bO2\b|HO2S|oxygen|\bEGR\b|exhaust gas recirc|NOx|particulate|\bDPF\b|reductant|\bSCR\b|exhaust|secondary air|A/F sensor|air fuel ratio sensor|diesel oxidation"),
 ("Evap", r"\bEVAP|evaporative|purge|vapor|canister|fuel tank pressure|leak detection|fuel tank vacuum|vacuum in tank"),
 ("Ignition", r"misfire|ignition|\bcoil|spark|glow plug|knock"),
 ("Timing", r"camshaft|crankshaft|timing|valve lift|\bcam\b|valvetrain|\bVVT|eccentric shaft|cylinder \d+ (?:deactivation|intake valve|exhaust valve)"),
 ("Transmission", r"transmission|\bgear|shift|clutch|torque converter|transfer case|output shaft|input shaft|turbine speed|PRNDL|\bTCM\b|\bTCC\b|differential|drive ?line|axle"),
 ("Cooling", r"coolant|thermostat|radiator|cooling fan|cooling system|\bfan\b|oil temp"),
 ("Fuel", r"fuel|injector|injection|\brail|lean|rich|lift pump"),
 ("Intake", r"throttle|intake|idle|air flow|\bMAF\b|\bMAP\b|manifold|pedal|\bIAC\b|barometric|air filter|swirl|tumble|runner"),
 ("Electrical", r"battery|voltage|generator|alternator|hybrid|starter|relay|charging|inverter|motor|\bDC/DC|high voltage|isolation|ground"),
 ("Ecu", r"control module|\bECM\b|\bPCM\b|processor|memory|calibration|software|\bVIN\b|vehicle identification|internal"),
 ("Body", r"A/C|air condition|cruise|lamp|\blight|horn|seat|window|mirror"),
]
def system(code, en):
    for name, rx in SYS:
        if rx.startswith("^"):
            if re.match(rx, code): return name
        elif re.search(rx, en, re.I):
            return name
    return "Sensors"

CRIT = r"misfire|airbag|restraint|pretensioner|deploy|inflatable|brake (?:pressure|fluid|system)|hydraulic|oil pressure|overheat|forced engine shutdown|isolation|overspeed|over temperature condition|fuel leak|stability system|steering|interlock|unintended|unexpected|thermal runaway"
LOW = r"lamp|indicator|\blight|seat (?:heater|position|memory)|mirror|window|door|horn|audible|display|memory position|cluster|radio|infotainment|telematics|\bclock"
def severity(code, en):
    if re.search(CRIT, en, re.I): return "C"
    if re.search(LOW, en, re.I) or re.search(r"Intermittent", en) and code[0] != "U": return "L"
    return "M"

def keep(code):
    if code[0] == "P": return code[1] in "023" and not (code[1] == "3" and code[2] in "0123")
    return code[1] in "03"

ROOT = os.path.abspath(os.path.join(HERE, "../../.."))

def main(db):
    out = ROOT + "/app/src/main/resources/dtc_generic.txt"
    g = generic(db)
    old = set(l.split("|")[0] for l in open(ROOT + "/app/src/main/resources/dtc_p0.txt", encoding="utf-8"))
    rows, errs = [], 0
    for code, src in sorted(g.items()):
        if code in old or not keep(code): continue
        try:
            t = title(code, src)
        except Exception as e:
            errs += 1; print("ERR", code, src, e, file=sys.stderr); continue
        en = parse(src)["src"]
        en = en[0].upper() + en[1:]
        cols = [code, system(code, en), severity(code, en), t[0], en, t[1], t[2], t[3]]
        assert all("|" not in c and "\n" not in c for c in cols), cols
        rows.append("|".join(cols))
    with open(out, "w", encoding="utf-8") as f:
        f.write("\n".join(rows) + "\n")
    print(len(rows), "codes,", errs, "erreurs", file=sys.stderr)

if __name__ == "__main__":
    if len(sys.argv) != 2: sys.exit(__doc__)
    main(sys.argv[1])
