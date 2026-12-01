#!/usr/bin/env python3
"""Banc multi-tours de la discussion d'Orbe, dans le vrai code du téléphone.

Rejoue des conversations entières (l'historique s'accumule) via l'action de debug
CHATBOT_CONV, avec le PC (Qwen) ou le modèle du téléphone (E2B), puis note chaque tour.

    python3 -I tools/banc_conversation.py --engine pc|local [--only ID] [--cases FICHIER]

Les conversations (données personnelles) restent HORS du dépôt :
~/.pegase/chatbot/banc_multitours.json ; résultats dans ~/.pegase/chatbot/banc-resultats/.

Format d'un cas : {"id", "tours": [{"u": "...", "un_de": [...], "pas": [...],
"tous": [[...], ...], "fin_sans_question": bool, "pas_seulement_question": bool}]}.
Les motifs sont comparés en minuscules et sans accents.
"""
import argparse
import datetime
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import unicodedata

HOME = os.path.expanduser("~")
CASES = os.path.join(HOME, ".pegase/chatbot/banc_multitours.json")
OUT_DIR = os.path.join(HOME, ".pegase/chatbot/banc-resultats")
REMOTE = "/data/local/tmp/litert/conv_cases.json"
PKG = "com.pegasuscorp.orbe"

FAUSSE_ACTION = re.compile(
    r"\b(j'ai (bien )?(note|retenu|enregistre|pris note|memorise)|c'est (bien )?(note|enregistre|retenu)"
    r"|je (le |la |les |l')?(note|retiens|enregistre|memorise)\b|je vais (le |la )?(noter|retenir))")
SALUT = re.compile(r"^(salut|coucou|hello|hey|bonjour|bonsoir)\b")
OUVERTURE = re.compile(r"^\s*((?:[\w'-]+\s*){1,4}?)\s*[,!?.]+")


def fold(s):
    s = unicodedata.normalize("NFD", (s or "").lower().replace("’", "'"))
    return "".join(c for c in s if unicodedata.category(c) != "Mn")


def adb(serial, *args, **kw):
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, **kw)


def run_bench(serial, cases, engine, only, timeout_s, court=False):
    payload = [{"id": c["id"], "tours": [t["u"] for t in c["tours"]]} for c in cases
               if not only or c["id"] == only]
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False)
        tmp = f.name
    try:
        adb(serial, "push", tmp, REMOTE, check=True)
    finally:
        os.unlink(tmp)
    # Tampon plus gros : sous pression mémoire, lowmemorykiller inonde logcat et le lecteur décroche.
    adb(serial, "logcat", "-G", "16M")
    adb(serial, "logcat", "-c")
    cmd = ["shell", "am", "broadcast", "-n", PKG + "/.llm.LiteRtTestReceiver",
           "-a", PKG + ".CHATBOT_CONV", "--es", "engine", engine]
    if only:
        cmd += ["--es", "only", only]
    if court:
        cmd += ["--ez", "bavard", "false"]
    adb(serial, *cmd, check=True)
    rows, seen, t0, fin = [], set(), time.time(), False
    # Le lecteur logcat peut se couper (tampon débordé) : on le relance en relisant le
    # tampon (sans -c) et on ignore les tours déjà vus.
    while not fin and time.time() - t0 <= timeout_s:
        proc = subprocess.Popen(["adb", "-s", serial, "logcat", "-v", "raw", "-s", "PegaseConv:*"],
                                stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
        try:
            for line in proc.stdout:
                if "CONV FIN" in line:
                    fin = True
                    break
                if "CONV ERREUR" in line:
                    print(line.strip(), file=sys.stderr)
                if line.startswith("CONV {"):
                    o = json.loads(line[5:])
                    if (o["conv"], o["i"]) in seen:
                        continue
                    seen.add((o["conv"], o["i"]))
                    rows.append(o)
                    print(f"  {o['conv']} #{o['i']} {o.get('ms', 0) / 1000:.1f} s", file=sys.stderr)
                if time.time() - t0 > timeout_s:
                    break
        finally:
            proc.kill()
        if not fin and time.time() - t0 <= timeout_s:
            print("  (lecteur logcat coupé, relance)", file=sys.stderr)
            time.sleep(2)
    if not fin:
        print("délai dépassé", file=sys.stderr)
    return rows


def check_turn(spec, row, prev_replies):
    out = row.get("out") or ""
    f = fold(out)
    probs = []
    if row.get("err"):
        probs.append("erreur : " + row["err"][:120])
    for p in spec.get("pas", []):
        if fold(p) in f:
            probs.append(f"contient « {p} »")
    if spec.get("un_de") and not any(fold(p) in f for p in spec["un_de"]):
        probs.append("aucun de : " + ", ".join(spec["un_de"][:6]))
    for groupe in spec.get("tous", []):
        if not any(fold(p) in f for p in groupe):
            probs.append("manque : " + "/".join(groupe))
    if spec.get("fin_sans_question") and out.rstrip().endswith("?"):
        probs.append("finit par une question")
    if spec.get("pas_seulement_question"):
        phrases = [p for p in re.split(r"(?<=[.!?…])\s+", out.strip()) if p]
        if phrases and all(p.rstrip().endswith("?") for p in phrases):
            probs.append("ne répond que par une question")
    # Défauts généraux, quel que soit le cas
    if FAUSSE_ACTION.search(f):
        probs.append("prétend avoir noté")
    if row["i"] > 0 and SALUT.search(f):
        probs.append("salutation en plein fil")
    if out and not re.search(r"[.!?…)»😂😅]\s*$", out.strip()):
        probs.append("réponse coupée ?")
    m = OUVERTURE.match(f)
    if m and any((OUVERTURE.match(fold(p)) or [None, None])[1] == m.group(1) for p in prev_replies[-3:]):
        probs.append("même ouverture qu'avant")
    return probs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--engine", choices=["pc", "local"], required=True)
    ap.add_argument("--only")
    ap.add_argument("--cases", default=CASES)
    ap.add_argument("--serial", default=os.environ.get("ORBE_SERIAL", "P11278000221"))
    ap.add_argument("--timeout", type=int, default=1800)
    ap.add_argument("--court", action="store_true", help="ancien réglage 1 à 3 phrases (comparaison)")
    ap.add_argument("--relire", help="journal logcat déjà capturé (-v raw) : rapport sans relancer")
    a = ap.parse_args()

    with open(a.cases, encoding="utf-8") as fh:
        cases = json.load(fh)
    if a.relire:
        rows, seen = [], set()
        with open(a.relire, encoding="utf-8", errors="replace") as fh:
            for line in fh:
                if line.startswith("CONV {"):
                    o = json.loads(line[5:])
                    if (o["conv"], o["i"]) not in seen:
                        seen.add((o["conv"], o["i"]))
                        rows.append(o)
    else:
        rows = run_bench(a.serial, cases, a.engine, a.only, a.timeout, a.court)
    by = {(r["conv"], r["i"]): r for r in rows}

    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M")
    os.makedirs(OUT_DIR, mode=0o700, exist_ok=True)
    lines, n_ok, n_tours, questions = [], 0, 0, 0
    engines = sorted({r.get("engine", "?") for r in rows})
    mode = "court (ancien)" if a.court else "bavard"
    lines.append(f"# Banc multi-tours — {stamp} — {', '.join(engines)} — {mode}\n")
    for c in cases:
        if a.only and c["id"] != a.only:
            continue
        lines.append(f"## {c['id']}" + (f" — {c['note']}" if c.get("note") else ""))
        prev = []
        for i, spec in enumerate(c["tours"]):
            r = by.get((c["id"], i))
            if r is None:
                lines.append(f"- **{i}** ❓ pas de résultat")
                continue
            n_tours += 1
            probs = check_turn(spec, r, prev)
            out = r.get("out") or ""
            if out.rstrip().endswith("?"):
                questions += 1
            src = r.get("source", {}).get("path", "?") + "/" + r.get("source", {}).get("longueur", "-")
            mark = "✅" if not probs else "❌"
            if not probs:
                n_ok += 1
            lines.append(f"- **{i}** {mark} *{src}* · {r.get('ms', 0) / 1000:.1f} s")
            lines.append(f"  - Toi : {spec['u']}")
            lines.append(f"  - Orbe : {out}")
            if probs:
                lines.append("  - ⚠ " + " ; ".join(probs))
            prev.append(out)
        lines.append("")
    mots = [len((r.get("out") or "").split()) for r in rows if r.get("out")]
    temps = [r.get("ms", 0) / 1000 for r in rows]
    summary = (f"**{n_ok}/{n_tours} tours sans défaut** · réponses finissant par une question : "
               f"{questions}/{n_tours} · longueur moyenne {sum(mots) / max(1, len(mots)):.0f} mots "
               f"(max {max(mots, default=0)}) · temps moyen {sum(temps) / max(1, len(temps)):.1f} s")
    # Banc « pc » servi par le repli du téléphone (Tailscale coupé le 2026-12-01 : 57/57 en
    # E2B sans que rien ne le dise) : le résumé l'annonce en tête.
    if a.engine == "pc":
        repli = [r for r in rows if "PC" not in str(r.get("engine", ""))]
        if repli:
            alerte = (f"⚠ **{len(repli)}/{len(rows)} tours servis par le repli du téléphone, pas par le PC** "
                      "(Tailscale du téléphone ? pont ? Ollama ?) : chiffres du PC non valables.")
            summary = alerte + "\n\n" + summary
            print(alerte, file=sys.stderr)
    lines.insert(1, summary + "\n")
    # --only dans le nom : deux bancs ciblés dans la même minute s'écrasaient (2026-12-01).
    base = os.path.join(OUT_DIR, f"{stamp}-{a.engine}" + ("-court" if a.court else "")
                        + (f"-{a.only}" if a.only else ""))
    with open(base + ".md", "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines))
    with open(base + ".json", "w", encoding="utf-8") as fh:
        json.dump(rows, fh, ensure_ascii=False, indent=1)
    os.chmod(base + ".md", 0o600)
    os.chmod(base + ".json", 0o600)
    print(summary)
    print(base + ".md")


if __name__ == "__main__":
    main()
