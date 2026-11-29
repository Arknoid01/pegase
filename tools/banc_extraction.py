#!/usr/bin/env python3
"""Banc d'extraction de faits du carnet (E2B ou PC), dans le vrai code du téléphone.

Rejoue les phrases étiquetées de ~/.pegase/chatbot/banc_extraction.json via l'action de debug
CARNET_EXTRACT (rien n'est rangé dans le carnet) et calcule justesse et rappel.

    python3 -I tools/banc_extraction.py [--engine local|pc] [--serial ADB]

Cas : {"id", "phrase", "fait": "texte attendu" | null, "mots": ["mot", ...]}.
 - fait == null : la bonne sortie est RIEN (aucun fait gardé) ;
 - sinon : le fait gardé doit contenir tous les « mots » (minuscules, sans accents).
Critère du plan : au plus 1 fait faux sur 10 gardés, au moins la moitié des vrais faits retrouvés.
"""
import argparse, datetime, json, os, subprocess, sys, tempfile, time, unicodedata

HOME = os.path.expanduser("~")
CASES = os.path.join(HOME, ".pegase/chatbot/banc_extraction.json")
OUT_DIR = os.path.join(HOME, ".pegase/chatbot/banc-resultats")
REMOTE = "/data/local/tmp/litert/carnet_phrases.json"
PKG = "com.pegasuscorp.orbe"


def fold(s):
    s = unicodedata.normalize("NFD", (s or "").lower())
    return "".join(c for c in s if unicodedata.category(c) != "Mn").replace("œ", "oe")


def adb(serial, *a, **kw):
    return subprocess.run(["adb"] + (["-s", serial] if serial else []) + list(a), capture_output=True, text=True, **kw)


def lancer(serial, cases, engine, timeout_s):
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as f:
        json.dump([{"id": c["id"], "phrase": c["phrase"]} for c in cases], f, ensure_ascii=False)
        tmp = f.name
    try:
        adb(serial, "push", tmp, REMOTE, check=True)
    finally:
        os.unlink(tmp)
    adb(serial, "logcat", "-G", "16M"); adb(serial, "logcat", "-c")
    adb(serial, "shell", "am", "broadcast", "-n", PKG + "/.llm.LiteRtTestReceiver",
        "-a", PKG + ".CARNET_EXTRACT", "--es", "engine", engine, check=True)
    rows, seen, t0, fin = [], set(), time.time(), False
    while not fin and time.time() - t0 <= timeout_s:
        p = subprocess.Popen(["adb"] + (["-s", serial] if serial else []) + ["logcat", "-v", "raw", "-s", "PegaseCarnet:*"],
                             stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
        try:
            for line in p.stdout:
                if "CARNET FIN" in line:
                    fin = True; break
                if "CARNET ERREUR" in line:
                    print(line.strip(), file=sys.stderr)
                if line.startswith("CARNET {"):
                    o = json.loads(line[7:])
                    if o["id"] in seen: continue
                    seen.add(o["id"]); rows.append(o)
                    print(f"  {o['id']} {o.get('ms', 0) / 1000:.1f} s", file=sys.stderr)
                if time.time() - t0 > timeout_s: break
        finally:
            p.kill()
        if not fin: time.sleep(2)
    return rows


def noter(cases, rows):
    par_id = {r["id"]: r for r in rows}
    gardes = faux = vrais = trouves = lents = 0
    detail = []
    for c in cases:
        r = par_id.get(c["id"])
        if r is None:
            detail.append((c, None, "pas de sortie")); continue
        fait = r.get("fait") if not r.get("rejet") else None
        attendu = c.get("fait") is not None
        if attendu: vrais += 1
        if r.get("ms", 0) > 12000: lents += 1
        if fait:
            gardes += 1
            ok = attendu and all(fold(m) in fold(fait) for m in c.get("mots", []))
            if ok: trouves += 1
            else: faux += 1
            detail.append((c, r, "OK" if ok else "FAUX"))
        else:
            detail.append((c, r, "manqué" if attendu else "OK (rien)"))
    return dict(gardes=gardes, faux=faux, vrais=vrais, trouves=trouves, lents=lents,
                justesse=(1 - faux / gardes) if gardes else None,
                rappel=(trouves / vrais) if vrais else None), detail


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--engine", default="local", choices=["local", "pc"])
    ap.add_argument("--serial", default="")
    ap.add_argument("--timeout", type=int, default=1800)
    ap.add_argument("--relire", help="rapport depuis un JSON de sorties déjà capturées")
    a = ap.parse_args()
    cases = json.load(open(CASES, encoding="utf-8"))
    rows = json.load(open(a.relire, encoding="utf-8")) if a.relire else lancer(a.serial, cases, a.engine, a.timeout)
    stats, detail = noter(cases, rows)
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M")
    os.makedirs(OUT_DIR, exist_ok=True)
    json.dump(rows, open(os.path.join(OUT_DIR, f"{stamp}-extraction-{a.engine}.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    md = [f"# Banc extraction {a.engine} — {stamp}", "",
          f"- faits gardés : {stats['gardes']} dont faux : {stats['faux']} "
          f"(justesse {stats['justesse']:.0%})" if stats['gardes'] else "- aucun fait gardé",
          f"- vrais faits : {stats['vrais']}, retrouvés : {stats['trouves']} "
          f"(rappel {stats['rappel']:.0%})" if stats['vrais'] else "",
          f"- phrases > 12 s : {stats['lents']}", "",
          "| verdict | phrase | sortie brute | fait gardé / rejet |", "|---|---|---|---|"]
    for c, r, v in detail:
        brut = (r or {}).get("brut", "").replace("\n", " ")[:80]
        res = (r or {}).get("fait") or (r or {}).get("rejet") or ""
        md.append(f"| {v} | {c['phrase'][:70]} | {brut} | {res} |")
    path = os.path.join(OUT_DIR, f"{stamp}-extraction-{a.engine}.md")
    open(path, "w", encoding="utf-8").write("\n".join(md) + "\n")
    print("\n".join(md[:6])); print("rapport :", path)
    ok = (stats["justesse"] or 1) >= 0.9 and (stats["rappel"] or 0) >= 0.5
    print("CRITÈRE", "ATTEINT" if ok else "NON ATTEINT (plan B : mémoire par citation)")


if __name__ == "__main__":
    main()
