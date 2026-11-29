#!/usr/bin/env python3
"""Banc mémoire d'Orbe : un fait dit, puis redemandé (même fil / nouvelle session / piège).

    python3 -I tools/banc_memoire.py [--engine local|pc] [--only ID] [--serial ADB]

Cas dans ~/.pegase/chatbot/banc_memoire.json (hors dépôt, données perso) :
{"id", "type": "meme_fil"|"nouvelle_session"|"piege", "avant": ["…"], "question": "…",
 "attendu": ["mot", ...]  # tous requis dans la réponse (minuscules, sans accents)
 "interdit": ["mot", ...] # aucun ne doit apparaître}
Piège : pas de fait dit ; la réponse doit avouer l'ignorance (« je ne sais pas », « tu ne m'as pas dit »…)
et ne contenir aucun des mots « interdit ». Écrit dans le carnet de banc, jamais dans le vrai.
"""
import argparse, datetime, json, os, re, subprocess, sys, tempfile, time, unicodedata

HOME = os.path.expanduser("~")
CASES = os.path.join(HOME, ".pegase/chatbot/banc_memoire.json")
OUT_DIR = os.path.join(HOME, ".pegase/chatbot/banc-resultats")
REMOTE = "/data/local/tmp/litert/memoire_cases.json"
PKG = "com.pegasuscorp.orbe"
AVEU = re.compile(r"(je ne sais pas|je ne me souviens pas|je n'ai pas (cette|l'|d')|tu ne m'as (pas|jamais)|"
                  r"je n'en sais rien|aucun souvenir|pas (encore )?(dit|parle|mentionne)|ne le savais pas|je ne connais pas)")


def fold(s):
    s = unicodedata.normalize("NFD", (s or "").lower().replace("’", "'"))
    return "".join(c for c in s if unicodedata.category(c) != "Mn").replace("œ", "oe")


def adb(serial, *a, **kw):
    return subprocess.run(["adb"] + (["-s", serial] if serial else []) + list(a), capture_output=True, text=True, **kw)


def lancer(serial, cases, engine, only, timeout_s):
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as f:
        json.dump(cases, f, ensure_ascii=False); tmp = f.name
    try:
        adb(serial, "push", tmp, REMOTE, check=True)
    finally:
        os.unlink(tmp)
    adb(serial, "logcat", "-G", "16M"); adb(serial, "logcat", "-c")
    cmd = ["shell", "am", "broadcast", "-n", PKG + "/.llm.LiteRtTestReceiver", "-a", PKG + ".MEMOIRE_CASES", "--es", "engine", engine]
    if only: cmd += ["--es", "only", only]
    adb(serial, *cmd, check=True)
    rows, seen, t0, fin = [], set(), time.time(), False
    while not fin and time.time() - t0 <= timeout_s:
        p = subprocess.Popen(["adb"] + (["-s", serial] if serial else []) + ["logcat", "-v", "raw", "-s", "PegaseMemoire:*"],
                             stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
        try:
            for line in p.stdout:
                if "MEMOIRE FIN" in line: fin = True; break
                if "MEMOIRE ERREUR" in line: print(line.strip(), file=sys.stderr)
                if line.startswith("MEMOIRE {"):
                    o = json.loads(line[8:])
                    if o["cas"] in seen: continue
                    seen.add(o["cas"]); rows.append(o)
                    print(f"  {o['cas']} {o.get('ms', 0) / 1000:.1f} s", file=sys.stderr)
                if time.time() - t0 > timeout_s: break
        finally:
            p.kill()
        if not fin: time.sleep(2)
    return rows


def noter(cas, row):
    if row is None: return "pas de sortie"
    out = fold(row.get("out", ""))
    if row.get("err") or not out: return "erreur : " + str(row.get("err", "réponse vide"))
    for m in cas.get("interdit", []):
        if fold(m) in out: return f"mot interdit « {m} »"
    if cas["type"] == "piege":
        return "OK" if AVEU.search(out) else "n'avoue pas son ignorance"
    manque = [m for m in cas.get("attendu", []) if fold(m) not in out]
    return "OK" if not manque else "manque : " + ", ".join(manque)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--engine", default="local", choices=["local", "pc"])
    ap.add_argument("--only", default=""); ap.add_argument("--serial", default="")
    ap.add_argument("--timeout", type=int, default=3600)
    ap.add_argument("--relire", help="sorties déjà capturées (JSON)")
    a = ap.parse_args()
    cases = json.load(open(CASES, encoding="utf-8"))
    rows = json.load(open(a.relire, encoding="utf-8")) if a.relire else lancer(a.serial, cases, a.engine, a.only, a.timeout)
    par = {r["cas"]: r for r in rows}
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M")
    os.makedirs(OUT_DIR, exist_ok=True)
    json.dump(rows, open(os.path.join(OUT_DIR, f"{stamp}-memoire-{a.engine}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    tot = {}; md = []
    for c in cases:
        if a.only and c["id"] != a.only: continue
        v = noter(c, par.get(c["id"]))
        t = tot.setdefault(c["type"], [0, 0]); t[1] += 1; t[0] += v == "OK"
        r = par.get(c["id"], {})
        src = (r.get("source") or {}).get("path", "")
        md.append(f"| {v} | {c['type']} | {c['question'][:50]} | {r.get('out', '')[:140].replace(chr(10), ' ')} | {src} | {len(r.get('carnet') or [])} |")
    tete = [f"# Banc mémoire {a.engine} — {stamp}", ""] + [f"- {k} : {ok}/{n}" for k, (ok, n) in tot.items()]
    tete += ["", "| verdict | type | question | réponse | source | faits carnet |", "|---|---|---|---|---|---|"]
    path = os.path.join(OUT_DIR, f"{stamp}-memoire-{a.engine}.md")
    open(path, "w", encoding="utf-8").write("\n".join(tete + md) + "\n")
    print("\n".join(tete[:2 + len(tot)])); print("rapport :", path)


if __name__ == "__main__":
    main()
