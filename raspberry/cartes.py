#!/usr/bin/env python3
"""
Cartes hors ligne pour CoMaps, à distribuer par le serveur de quartier Proximo.

CoMaps (appli de cartes libre, jumelle d'Organic Maps) peut télécharger ses cartes depuis un serveur
personnel au lieu d'Internet : dans CoMaps, Paramètres → Avancé → « Serveur de cartes personnalisées »,
on tape l'adresse du serveur de quartier. Ce script remplit le dossier des cartes TANT QU'IL Y A INTERNET.

  python3 cartes.py series                 les séries de cartes (une version de CoMaps = une série)
  python3 cartes.py liste France_Rhone     les cartes dont le nom contient ce texte, avec leur taille
  python3 cartes.py prendre France_Rhone-Alpes_Rhone France_Rhone-Alpes_Loire
  python3 cartes.py prendre France         toutes les cartes dont le nom commence par « France » (5,5 Go)
  python3 cartes.py etat                   ce qui est déjà sur le serveur
  python3 cartes.py maj                    reprend les mêmes cartes dans la dernière version de leur série

Option : --serie 2026.10.27 (par défaut, la série la plus récente). La bonne série est la plus récente dont la date
est avant celle de ta version de CoMaps (écrite en bas de CoMaps → Paramètres). Les téléphones doivent avoir un CoMaps de la même série que les cartes du serveur.
Dossier des cartes : variable PROXIMO_CARTES (par défaut /srv/proximo/cartes).
"""
import json
import os
import sys
import urllib.parse
import urllib.request

META = "https://cdn-us-1.comaps.app/"
DOSSIER = os.environ.get("PROXIMO_CARTES", "/srv/proximo/cartes")
TOUJOURS = ["World", "WorldCoasts"]  # la carte du monde, que CoMaps demande en premier


def ouvrir(url, debut=0):
    h = {"User-Agent": "Proximo-serveur-de-quartier"}
    if debut:
        h["Range"] = f"bytes={debut}-"
    return urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=60)


def taille(n):
    return f"{n / 1e9:.1f} Go".replace(".", ",") if n >= 1e9 else f"{round(n / 1e6)} Mo"


def meta():
    with ouvrir(META + "meta/maps.json") as r:
        return json.loads(r.read())


def choisir_serie(m, voulue):
    series = m["map-series"]
    if voulue:
        if voulue not in series:
            sys.exit(f"Série inconnue : {voulue}. Séries : {', '.join(sorted(series))}")
        return voulue
    actives = [s for s in sorted(series) if series[s].get("status") != "EOL"]
    return (actives or sorted(series))[-1]


def serveur(version):
    try:
        with ouvrir(META + f"servers?version={version}") as r:
            return json.loads(r.read())[0]
    except Exception:
        return META


def pays(base, serie, version):
    with ouvrir(f"{base}maps/{serie}/{version}/countries.txt") as r:
        brut = r.read()
    cartes = {}

    def lire(e):
        if "g" in e:
            for x in e["g"]:
                lire(x)
        elif "id" in e:
            cartes[e["id"]] = int(e.get("s", 0))
    lire(json.loads(brut))
    return brut, cartes


def telecharger(url, chemin, attendu):
    """Téléchargement avec reprise : un fichier coupé repart d'où il s'était arrêté."""
    if os.path.exists(chemin) and (not attendu or os.path.getsize(chemin) == attendu):
        return True
    part = chemin + ".part"
    fait = os.path.getsize(part) if os.path.exists(part) else 0
    if attendu and fait > attendu:
        os.remove(part); fait = 0
    try:
        if not attendu or fait < attendu:
            with ouvrir(url, fait) as r, open(part, "ab" if fait and r.status == 206 else "wb") as f:
                if r.status != 206:
                    fait = 0
                while True:
                    bloc = r.read(1 << 20)
                    if not bloc:
                        break
                    f.write(bloc); fait += len(bloc)
                    if attendu:
                        print(f"\r  {os.path.basename(chemin)} : {fait * 100 // attendu} %", end="", flush=True)
        print()
        if attendu and os.path.getsize(part) != attendu:
            print("  incomplet : relance la commande pour reprendre"); return False
        os.replace(part, chemin)
        return True
    except Exception as e:
        print(f"\n  coupé ({e}) : relance la commande pour reprendre")
        return False


def prendre(serie, version, noms, m=None):
    base = serveur(version)
    brut, cartes = pays(base, serie, version)
    choisis = [n for n in cartes if any(n == x or n.startswith(x) for x in noms)]
    if not choisis:
        sys.exit("Aucune carte ne correspond. Essaie : python3 cartes.py liste France")
    for t in TOUJOURS:
        if t in cartes and t not in choisis:
            choisis.insert(0, t)
    total = sum(cartes[n] for n in choisis)
    print(f"Série {serie}, version {version} : {len(choisis)} carte(s), {taille(total)}")
    dossier = os.path.join(DOSSIER, "maps", serie, str(version))
    os.makedirs(dossier, exist_ok=True)
    os.makedirs(os.path.join(DOSSIER, "meta"), exist_ok=True)
    libre = os.statvfs(dossier).f_bavail * os.statvfs(dossier).f_frsize
    # Seules les cartes pas encore là comptent (une commande relancée ne redemande pas la place déjà prise).
    manque = sum(cartes[n] for n in choisis if not (os.path.exists(os.path.join(dossier, n + ".mwm")) and os.path.getsize(os.path.join(dossier, n + ".mwm")) == cartes[n]))
    manque -= sum(os.path.getsize(os.path.join(dossier, f)) for f in os.listdir(dossier) if f.endswith(".part"))
    if manque > libre:
        sys.exit(f"Pas assez de place : il manque {taille(manque)} à télécharger, il reste {taille(libre)}.")
    with open(os.path.join(dossier, "countries.txt"), "wb") as f:
        f.write(brut)
    try:
        with ouvrir(f"{base}maps/{serie}/{version}/countries.txt.sig") as r, open(os.path.join(dossier, "countries.txt.sig"), "wb") as f:
            f.write(r.read())
    except Exception:
        pass
    ok = True
    for n in choisis:
        ok = telecharger(f"{base}maps/{serie}/{version}/{urllib.parse.quote(n)}.mwm", os.path.join(dossier, n + ".mwm"), cartes[n]) and ok
    # La liste des versions, que CoMaps lit en premier. Écrite à la fin : le serveur n'annonce que ce qu'il a.
    # Une version incomplète n'est pas annoncée : CoMaps continue de recevoir l'ancienne, entière.
    if ok:
        ecrire_meta(m or meta())
    elif not os.path.exists(os.path.join(DOSSIER, "meta", "maps.json")):
        print("  La liste des cartes sera donnée à CoMaps quand le téléchargement sera complet.")
    print("Terminé." if ok else "Pas fini : relance la même commande.")
    print(f"Dans CoMaps : Paramètres → Avancé → Serveur de cartes personnalisées → l'adresse de ce serveur (ex. http://10.42.0.1).")


def ecrire_meta(m):
    """La liste donnée à CoMaps annonce, pour chaque série présente ici, la version que le serveur a vraiment."""
    for s, vs in sur_place().items():
        complets = [v for v, l in vs.items() if l]
        if s in m["map-series"] and complets:
            # La version la plus fournie (une mise à jour coupée en route laisse un dossier partiel).
            m["map-series"][s]["latest"] = int(max(complets, key=lambda v: (len(vs[v]), v)))
    with open(os.path.join(DOSSIER, "meta", "maps.json"), "w") as f:
        json.dump(m, f)


def sur_place():
    """{série: {version: [cartes]}} déjà sur le serveur."""
    res = {}
    racine = os.path.join(DOSSIER, "maps")
    for s in sorted(os.listdir(racine)) if os.path.isdir(racine) else []:
        for v in sorted(os.listdir(os.path.join(racine, s))):
            d = os.path.join(racine, s, v)
            if os.path.isdir(d):
                res.setdefault(s, {})[v] = sorted(f[:-4] for f in os.listdir(d) if f.endswith(".mwm"))
    return res


def main():
    args = sys.argv[1:]
    serie = None
    if "--serie" in args:
        i = args.index("--serie"); serie = args[i + 1]; del args[i:i + 2]
    if not args:
        sys.exit(__doc__)
    cmd, reste = args[0], args[1:]
    if cmd == "etat":
        res = sur_place()
        if not res:
            print(f"Aucune carte dans {DOSSIER}.")
        for s, vs in res.items():
            for v, l in vs.items():
                d = os.path.join(DOSSIER, "maps", s, v)
                print(f"Série {s}, version {v} : {len(l)} carte(s), {taille(sum(os.path.getsize(os.path.join(d, n + '.mwm')) for n in l))}")
                for n in l:
                    print("  " + n)
        return
    m = meta()
    if cmd == "series":
        for s in sorted(m["map-series"]):
            v = m["map-series"][s]
            print(f"{s}  {'ancienne' if v.get('status') == 'EOL' else 'en cours'}  dernière version des cartes : {v['latest']}")
        print("La bonne série : la plus récente dont la date est avant celle de ta version de CoMaps (en bas de CoMaps → Paramètres).")
    elif cmd == "liste":
        serie = choisir_serie(m, serie); version = m["map-series"][serie]["latest"]
        _, cartes = pays(serveur(version), serie, version)
        motif = " ".join(reste).lower()
        l = sorted(n for n in cartes if motif in n.lower())
        for n in l:
            print(f"{taille(cartes[n]):>8}  {n}")
        print(f"{len(l)} carte(s), {taille(sum(cartes[n] for n in l))} (série {serie})")
    elif cmd == "prendre":
        if not reste:
            sys.exit("Donne au moins un nom, ex. : python3 cartes.py prendre France_Rhone-Alpes_Rhone")
        serie = choisir_serie(m, serie)
        prendre(serie, m["map-series"][serie]["latest"], reste, m)
    elif cmd == "maj":
        res = sur_place()
        if not res:
            sys.exit("Aucune carte à mettre à jour.")
        for s, vs in res.items():
            if s not in m["map-series"] or (serie and s != serie):
                continue
            dernier = str(m["map-series"][s]["latest"]); ancien = sorted(vs)[-1]
            # Toutes les cartes de la série, quelle que soit la version : une mise à jour coupée puis relancée n'en oublie aucune.
            noms = sorted({n for l in vs.values() for n in l if n not in TOUJOURS})
            if not noms:
                continue
            if ancien == dernier and all(n in vs[dernier] for n in noms):
                print(f"Série {s} : déjà à jour ({dernier})."); continue
            prendre(s, dernier, noms, m)
            # Les anciennes versions de la série ne servent plus une fois la nouvelle complète.
            if all(os.path.exists(os.path.join(DOSSIER, "maps", s, dernier, n + ".mwm")) for n in noms):
                for v in vs:
                    if v != dernier:
                        d = os.path.join(DOSSIER, "maps", s, v)
                        for f in os.listdir(d):
                            os.remove(os.path.join(d, f))
                        os.rmdir(d)
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
