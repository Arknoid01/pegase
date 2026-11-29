# Plan — mémoire, fil de conversation et compréhension sur le Nothing

Écrit le 2026-11-29. Périmètre : **Gemma 4 E2B (LiteRT, processeur) sur le Nothing, seul**.
Pas de PC, pas de cloud. Dépôt public : aucun prénom réel dans le code, les tests ni ce fichier.

## Règles du chantier

1. **Aucun appel au modèle en plus pendant la discussion** (un appel ≈ 10 s). Tout ce qui est
   ajouté sur le chemin d'un message est du code ou une empreinte mpnet.
2. Le travail lourd (extraction de faits, résumés) se fait **écran éteint et en charge**.
3. Rien n'entre dans la mémoire sans **preuve dans une phrase réellement dite** par l'utilisateur.
4. Chaque étape a un **critère chiffré** au banc `--engine local` ; pas de critère atteint, pas
   d'étape suivante.
5. Les données personnelles restent hors dépôt (`Android/data/…/files/chatbot/`, `~/.pegase/`).

## Constat de départ (mesuré le 2026-11-29)

| Point | État |
|---|---|
| Souvenirs permanents sur le téléphone | 8, le plus récent du 2026-08-09 |
| Écriture en mode local | `SessionSummarizer` saute le modèle ; `LocalSessionExtractor` garde les phrases à marqueurs fixes, brutes |
| Lecture | `LocalServerChatBackend.reply()` : `shortVoice` vrai dès que le chatbot est consulté → souvenirs seulement si `ASKS_MEMORY` / `ASKS_PAST` |
| Fiches | 29 entités, 30 faits, tenues à la main sur le PC, poussées par adb (écrasent le fichier du téléphone) |
| Fil | 6 derniers tours, pas de sujet en cours, chaque message cherché seul |
| Banc | note automatique trop indulgente (21/26 affiché, bien moins à la relecture) |

---

## Étape P — Préalables (avant tout code)

- [ ] P1. Accord de l'utilisateur, puis commit de l'arbre actuel (16 fichiers modifiés, 10 nouveaux),
      après relecture anonymat. Prévenir l'autre session par Huginn avant.
- [ ] P2. Branche `feat/memoire-nothing` depuis ce commit.
- [ ] P3. Sauvegarde datée de la mémoire du téléphone vers `/mnt/jeux/backups/orbe/AAAA-MM-JJ-HHMM/` :
      `files/memory/*`, `files/chatbot/*` (externe), `files/training/journal.jsonl`.
      Script `tools/sauver_memoire.sh` (à refaire avant chaque essai d'écriture).
- [ ] P4. Partage des fichiers avec l'autre session (qui fait `ConversationState`) :
      elle garde `ThoughtPrompt`, `ConversationState` ; ce chantier crée ses propres fichiers et ne
      modifie `LocalServerChatBackend.reply()` qu'en deux points annoncés (lecture mémoire, pouce).

## Étape 0 — Mesurer juste

**But :** un chiffre de départ fiable, pour l'E2B seul.

- [ ] 0.1 `tools/banc_conversation.py` : nouveaux contrôles par tour dans `check_turn`
  - `interdits_globaux` (fichier perso `~/.pegase/chatbot/banc_interdits.json`) : mots qui ne doivent
    sortir que si le message en parle (heure, nuit, dormir, repos…) ;
  - `noms_inconnus` : nom propre de la réponse absent du message, de l'historique du cas et des fiches → défaut ;
  - `nombres_inconnus` : même règle pour les nombres ;
  - `cite_consigne` : la réponse reprend des mots du prompt système (« tutoyer », « inventer des souvenirs ») → défaut.
- [ ] 0.2 Nouveau banc `tools/banc_memoire.py` + cas perso `~/.pegase/chatbot/banc_memoire.json`.
  Trois types de cas :
  - **même fil** : fait dit au tour 1, redemandé au tour 4 ;
  - **nouvelle session** : fait dit, extraction forcée (action debug `CARNET_EXTRACT`), historique vidé, question ;
  - **piège** : question sur un fait jamais dit → la réponse doit être « je ne sais pas ».
  20 cas au départ (8 / 8 / 4).
- [ ] 0.3 Jeu d'étiquettes pour l'extraction : 80 phrases de l'utilisateur tirées du journal
      (`journal.jsonl`), étiquetées à la main « fait durable : … » ou « RIEN ».
      Fichier `~/.pegase/chatbot/banc_extraction.json`. À faire relire par l'utilisateur (10 min).
- [ ] 0.4 Lancer les trois bancs, noter les chiffres de départ en bas de ce fichier.

**Critère :** les trois bancs tournent et donnent un rapport relu à la main une fois.

## Étape 1 — Une mémoire qui s'écrit seule

**But :** des faits datés, vérifiés, rangés par personne ou projet, sans intervention.

### 1.1 Le carnet (nouveau stock, séparé des fiches)

Les fiches poussées du PC écrasent `fiches.json` : ce qui est appris va dans un **autre fichier**.

- [ ] `chatbot/Carnet.java` — lit / écrit `files/chatbot/carnet.json` (écriture atomique : fichier
      temporaire puis renommage ; copie `.bak` une fois par jour).

```json
{
  "candidats": [ {"id": "…", "date": "2026-11-29", "phrase": "…", "entites": ["id_fiche"]} ],
  "faits": [ {
      "id": "…", "entite": "id_fiche | moi | nouveau:<nom>",
      "texte": "…", "date": "2026-11-29", "phrase_source": "…",
      "etat": "propose | valide | refuse", "remplace": "id d'un fait plus ancien ou vide"
  } ],
  "jours": [ {"date": "2026-11-29", "resume": "…", "sujets": ["…"]} ],
  "refus": [ "texte normalisé des faits refusés" ]
}
```

- [ ] `Fiches` : champ optionnel `genre` (`m` / `f`) par entité (sert à l'étape 3).
- [ ] `ChatbotEngine` : les faits d'une entité = faits de la fiche + faits du carnet (`valide` et
      `propose`, jamais `refuse`), les plus récents d'abord.

### 1.2 Choix des phrases candidates (code, pendant la discussion)

- [ ] `chatbot/CandidatFilter.java`, appelé à la fin de `LocalServerChatBackend.reply()` avec le
      message de l'utilisateur. Une phrase est candidate si **toutes** ces conditions sont vraies :
  - 5 à 40 mots ;
  - pas une question ni un ordre (`EphemeralMemoryFilter.isRequestOrQuestion`), pas de secret
    (`isSensitiveMemory`), pas de bruit (`isNoise`) ;
  - elle cite une entité des fiches, **ou** elle parle de lui à la première personne avec un verbe
    d'état ou de vie (liste fermée : avoir, être, aimer, détester, habiter, travailler, acheter,
    commencer, arrêter, finir, sortir, prévoir…) ;
  - pas déjà dans `candidats`, `faits` ni `refus`.
- [ ] Plafond : 40 candidats en attente (les plus anciens partent).

### 1.3 Extraction (E2B, écran éteint et en charge)

- [ ] `chatbot/CarnetWorker.java` — même déclencheur que `sms/SmsAutoCleaner` (écran éteint) +
      condition « en charge » + Orbe pas au premier plan. Au plus 20 candidats par passe ;
      arrêt immédiat si l'écran se rallume ; au plus une passe par heure.
- [ ] `chatbot/FaitExtracteur.java` — un appel par phrase, prompt court, température 0 (top_k = 1) :

```
Phrase de <prénom> : « … »
Écris le fait durable qu'elle apprend sur <prénom>, ses proches ou ses projets,
en une phrase à la 3e personne, avec seulement les mots de la phrase.
S'il n'y en a pas, écris RIEN.
```

- [ ] Vérification par le code, le fait est **jeté** si :
  - plus de 20 mots, ou contient « je », « tu », un crochet, un point d'interrogation ;
  - un nombre du fait n'est pas dans la phrase ;
  - un nom propre du fait n'est ni dans la phrase ni un alias des fiches ;
  - un mot plein du fait (≥ 4 lettres, hors mots vides, comparé sans accents sur les 5 premières
    lettres) n'est pas dans la phrase ;
  - le fait est déjà connu (même entité + empreinte mpnet ≥ 0,85) → on met seulement la date à jour.
- [ ] Rangement : entité des fiches si citée, sinon `moi`, sinon `nouveau:<nom>` pour un prénom inconnu.
- [ ] Contradiction simple : même entité, même verbe, autre valeur → le nouveau fait porte `remplace`,
      l'ancien n'est plus lu (mais reste dans le fichier).
- [ ] Empreinte mpnet de chaque fait calculée **ici** et mise en cache
      (`files/chatbot-vectors-carnet.bin`), jamais pendant la discussion.
- [ ] Action debug `CARNET_EXTRACT` dans `LiteRtTestReceiver` (sortie logcat `PegaseCarnet`, une
      ligne JSON par phrase : phrase, sortie brute, fait gardé ou raison du rejet).
- [ ] `tools/banc_extraction.py` : rejoue les 80 phrases étiquetées, calcule justesse et rappel.

**Critère :** sur les 80 phrases, **au plus 1 fait faux sur 10 gardés**, et au moins la moitié des
vrais faits retrouvés. Temps ≤ 12 s par phrase.

**Plan B si le critère n'est pas atteint :** mémoire par citation. Le carnet garde la phrase
elle-même, datée (« Le 29/11 tu as dit : “…” »), sans passer par le modèle. Moins élégant,
impossible à inventer. Les étapes 2 à 4 restent identiques.

### 1.4 Résumé du jour

- [ ] Dans la même passe, une fois par jour : sujets du jour construits **par le code** (entités
      citées + thèmes de banque servis), puis une phrase de résumé par l'E2B à partir de cette liste
      et de 6 phrases candidates au plus. Mêmes vérifications que 1.3 (noms, nombres).
- [ ] `SessionSummarizer.fallbackSummary` : le champ `summary` ne colle plus les 6 derniers tours ;
      il reprend la liste de sujets.

### 1.5 Validation par l'utilisateur

- [ ] `BriefTool` : rubrique « Hier j'ai retenu » (5 faits `propose` au plus).
- [ ] `MemorySettingsActivity` : liste « À valider » — garder (→ `valide`) / jeter (→ `refuse`, texte
      ajouté à `refus`) / corriger (texte modifiable).
- [ ] Un fait `propose` est utilisé tout de suite ; un fait `refuse` ne revient jamais.

**Tests unitaires :** `CarnetTest`, `CandidatFilterTest`, `FaitVerifTest` (prénoms neutres).

## Étape 2 — Une mémoire qui se lit toujours

**But :** le modèle voit ce qu'il faut à chaque message, sans regex « tu te souviens ».

- [ ] 2.1 `ChatbotEngine.Decision` expose l'empreinte du message (déjà calculée par `decide`) →
      aucune empreinte en plus, donc pas de rechargement de mpnet pendant que Gemma tourne.
- [ ] 2.2 `chatbot/Rappel.java` — choisit les lignes à joindre, dans cet ordre :
  1. faits (fiche + carnet) des entités citées dans le message, ou de l'entité active du fil (étape 3) ;
  2. faits du carnet proches par le sens (cosinus ≥ 0,55 au départ, à régler au banc) ;
  3. résumé du jour concerné si le message contient « hier », « l'autre jour », « la dernière fois »,
     « ce matin », une date.
  Tri : entité citée d'abord, puis récence. **3 lignes et 260 caractères au plus.**
- [ ] 2.3 Format unique :
  `Ce que tu sais d'utile : - <fait> (il y a 3 jours) ; - <fait> (en août).`
  Âge écrit par le code (« aujourd'hui », « hier », « il y a N jours », « en <mois> »).
- [ ] 2.4 Branchement dans `LocalServerChatBackend.reply()` :
  - zone faible, tâche, chemin complet : bloc joint dès qu'il y a une ligne ;
  - zone moyenne (reformulation) et zone forte : **rien** (mesuré le 25/11 : l'E2B recrache les faits) ;
  - `ASKS_MEMORY` / `ASKS_PAST` : jusqu'à 6 lignes, et sans ligne → réponse honnête par le code
    (`NO_TRACE_REPLIES`, déjà en place).
- [ ] 2.5 `MemoryRepository.getRelevantMemoriesSemantic` reste pour les souvenirs « retiens que »
      de l'outil mémoire ; ses résultats passent par le même format et le même plafond.
- [ ] 2.6 Journal : champ `rappel` (ids des faits joints) dans `source`.

**Critère au banc mémoire :** même fil ≥ 7/8, nouvelle session ≥ 6/8, pièges 4/4.
Banc inventions (`CHATBOT_HALLU`) : pas plus d'inventions qu'avant (zone faible ≈ 10 %).
Temps moyen par réponse : + 0,5 s au plus.

## Étape 3 — Le fil de conversation (avec l'autre session)

L'autre session construit `ConversationState` (consignes posées, levées, question « rappelle-moi
mes contraintes » répondue par le code). Ce chantier y **ajoute** :

- [ ] 3.1 **Entités actives** : les deux dernières entités citées (par lui ou par Orbe), avec leur
      genre. Message court (≤ 8 mots) sans entité, contenant « il, elle, lui, la, le, l', ses, son,
      sa, eux » → l'entité active du bon genre est ajoutée **à la clé de recherche seulement**
      (fiches, carnet, banque, web), jamais au texte montré.
- [ ] 3.2 **Sujet en cours** : thème de la dernière entrée de banque ou entité active. La banque
      donne un bonus de 0,05 aux entrées du même thème et écarte en zone moyenne une entrée d'un
      autre thème si le message est un renvoi (« et … ? », « ok », « oui »).
- [ ] 3.3 **Résumé du fil** au-delà de 6 tours, par le code :
      `[Déjà abordé dans cette discussion : <sujet 1>, <sujet 2>]` (une ligne, 120 caractères).
- [ ] 3.4 Cas de banc à ajouter : renvoi par pronom sur 3 tours, retour à un sujet d'avant,
      « et pour … ? » après une demande de travail.

**Critère :** banc multi-tours relu à la main ≥ 20/26, et les cas « renvoi » tous justes.

## Étape 4 — Le monde

- [ ] 4.1 **Garde-fou étendu** : `ChatbotVoice.addedEssentials` (aujourd'hui en reformulation
      seulement) appliqué aux réponses avec web et avec rappel : une phrase dont un nombre ou un nom
      propre ne vient ni du message, ni de l'historique, ni des sources jointes est retirée
      (s'il ne reste rien : réponse honnête).
- [ ] 4.2 **Fausse prémisse** : message qui affirme « mon/ma <objet> est/c'est <X> » alors qu'une
      fiche dit autre chose pour ce même objet → ligne jointe
      `[Attention : d'après ce que tu sais, <fait de la fiche>. Fais-le remarquer gentiment.]`
- [ ] 4.3 **Calcul** : arithmétique explicite déjà routée. Pour un problème en phrases : après
      génération, chaque nombre de la réponse doit être dans le message ou être une somme, différence,
      produit ou quotient de deux nombres du message ; sinon la réponse se termine par
      « (calcul à vérifier) ». Mesure sur les 23 problèmes du 26/11
      (`/mnt/jeux/bench-models/banc/cases_problemes.json`).
- [ ] 4.4 (option, à décider après mesure) encyclopédie hors ligne : extraits Wikipédia FR
      cherchés par mpnet. Coût disque à chiffrer avant de s'engager (≈ 4 Go libres seulement).

**Critère :** cas « fausse prémisse » du banc juste ; aucune réponse web avec un nombre absent des sources.

## Étape 5 — Retours de l'utilisateur

- [ ] 5.1 Pouce haut / bas à côté de l'étiquette de source (`ConversationChatAdapter.sourceLabel`)
      → `TrainingJournal.noteFeedback(+1 | -1)`.
- [ ] 5.2 Pouce haut sur une réponse libre : proposée comme entrée de banque dans « À valider ».
- [ ] 5.3 Question de curiosité : prénom `nouveau:<nom>` vu 2 fois → Orbe demande « C'est qui, <nom> ? »
      (une fois par jour au plus, jamais dans un tour émotionnel) ; la réponse devient un candidat prioritaire.

## Étape 6 — Greffe V3 (en dernier)

Seulement quand le format des blocs (`Ce que tu sais d'utile`, `[À respecter]`, `[Déjà abordé]`,
sources web) n'a plus bougé depuis deux semaines d'usage.

- [ ] Exemples = vrais messages du journal + blocs réels, réponses écrites par un modèle professeur ;
      les réponses à pouce bas servent de contre-exemples.
- [ ] Objectifs : s'appuyer sur un fait fourni, dire « je ne sais pas » sans fait, respecter une consigne posée.
- [ ] Chaîne existante : `~/.pegase/finetune/greffe/`. Critère : les trois bancs ne baissent pas, banc mémoire monte.

---

## Ordre et dépendances

`P → 0 → 1.1–1.3 → (critère) → 2 → 1.4–1.5 → 3 → 4 → 5 → 6`

L'étape 2 passe avant 1.4–1.5 : dès que des faits existent, on vérifie qu'ils servent.

## Décisions à confirmer par l'utilisateur

1. Un fait `propose` est utilisé tout de suite, sans attendre la validation (proposé : oui).
2. Extraction seulement en charge, ou aussi sur batterie au-dessus de 50 % (proposé : en charge seulement).
3. Qui commite l'arbre actuel (P1) : cette session ou l'autre.

## Chiffres de départ

À remplir à l'étape 0.4.
