import sqlite3, re, os
def generic(path):
    """Codes génériques (anglais) de data/dtc_codes.db de Wal33D/dtc-database : code -> description."""
    db=sqlite3.connect(path)
    rows=db.execute("select code, description from dtc_definitions where is_generic=1 and locale='en'").fetchall()
    out={}
    for c,d in rows:
        c=c.strip().upper(); d=re.sub(r"\s+"," ",(d or "")).strip()
        if not re.fullmatch(r"[PBCU][0-3][0-9A-F]{3}",c): continue
        if not d or re.fullmatch(r"[PBCU][0-9A-F]{4}",d) or re.search(r"manufacturer controlled|iso/sae reserved|reserved by",d,re.I): continue
        out.setdefault(c,d)
    return out
