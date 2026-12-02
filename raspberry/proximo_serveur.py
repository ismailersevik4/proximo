#!/usr/bin/env python3
"""
Serveur de quartier Proximo pour Raspberry Pi (3 B+ et plus récents).

- Sert la Bibliothèque du quartier à tous les téléphones connectés au Wi-Fi du Raspberry
  (même ceux qui n'ont pas Proximo, et les iPhone) : films, séries, musique, revues, livres, cours.
- Les fichiers sont rangés dans un dossier (une clé USB ou un disque dur de préférence), un sous-dossier par
  catégorie : Films, Series, Musique, Revues, Livres, Cours, Autres. On peut aussi les envoyer depuis un téléphone
  avec la page d'administration (adresse du serveur + « ?admin », code demandé).
- Sous-titres : un fichier .srt / .vtt / .ass portant le même nom que la vidéo (ex. « Film.mp4 » et « Film.fr.srt »).
- Vignettes : une image du même nom (« Film.jpg »), sinon créée automatiquement avec ffmpeg s'il est installé.
- Portail captif : toute adresse demandée renvoie la page de la Bibliothèque (les téléphones l'ouvrent tout seuls
  en se connectant au Wi-Fi, si le DNS du point d'accès renvoie tout vers le Raspberry : voir installer.sh).

Aucune dépendance : seulement Python 3 (déjà présent sur Raspberry Pi OS).
Conçu et développé par Ismail Ersevik — Proximo.
"""
import hashlib
import json
import mimetypes
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DOSSIER = os.environ.get("PROXIMO_BIBLIO", "/srv/proximo/bibliotheque")
# Cartes hors ligne pour l'appli CoMaps (remplies par cartes.py) : maps/<série>/<version>/<carte>.mwm et meta/maps.json.
CARTES = os.environ.get("PROXIMO_CARTES", "/srv/proximo/cartes")
PORT = int(os.environ.get("PROXIMO_PORT", "80"))
NOM = os.environ.get("PROXIMO_NOM", "Serveur de quartier Proximo")
FICHIER_CODE = os.environ.get("PROXIMO_CODE_FICHIER", "/etc/proximo/code-admin")
ICI = os.path.dirname(os.path.abspath(__file__))
PAGE = os.path.join(ICI, "web", "index.html")

CATS = {"films": "film", "film": "film", "series": "serie", "séries": "serie", "serie": "serie", "musique": "musique",
        "revues": "revue", "revue": "revue", "livres": "livre", "livre": "livre", "cours": "cours", "applis": "appli", "appli": "appli", "autres": "autre"}
DOSSIERS_CAT = {"film": "Films", "serie": "Series", "musique": "Musique", "revue": "Revues", "livre": "Livres", "cours": "Cours", "appli": "Applis", "autre": "Autres"}
EXT_ST = {".srt", ".vtt", ".ass", ".ssa", ".sub"}
EXT_IMG = {".jpg", ".jpeg", ".png", ".webp"}
mimetypes.add_type("video/x-matroska", ".mkv")
mimetypes.add_type("video/mp4", ".m4v")
mimetypes.add_type("audio/flac", ".flac")
mimetypes.add_type("audio/ogg", ".opus")
mimetypes.add_type("application/epub+zip", ".epub")
mimetypes.add_type("text/vtt", ".vtt")

catalogue = {"items": [], "par_id": {}, "st": {}}
verrou = threading.Lock()


def code_admin():
    try:
        with open(FICHIER_CODE, encoding="utf-8") as f:
            return f.read().strip()
    except OSError:
        return ""


def ident(chemin_relatif):
    return hashlib.sha256(chemin_relatif.encode("utf-8")).hexdigest()[:24]


def langue_de(nom_st, base):
    """« Film.fr.srt » -> « fr » ; « Film.srt » -> « Sous-titres »."""
    reste = nom_st[len(base):].strip(" ._-")
    reste = os.path.splitext(reste)[0].strip(" ._-")
    noms = {"fr": "Français", "fre": "Français", "fra": "Français", "tr": "Türkçe", "tur": "Türkçe", "en": "English", "eng": "English", "ar": "العربية", "ara": "العربية"}
    return noms.get(reste.lower(), reste or "Sous-titres")


def vignettes_dir():
    d = os.path.join(DOSSIER, ".vignettes")
    os.makedirs(d, exist_ok=True)
    return d


def faire_vignette(chemin, id_):
    """Image de la vidéo à 20 s (ou au début), si ffmpeg est installé. Rend le chemin de l'image ou None."""
    sortie = os.path.join(vignettes_dir(), id_ + ".jpg")
    if os.path.exists(sortie):
        return sortie if os.path.getsize(sortie) > 0 else None
    if not shutil.which("ffmpeg"):
        return None
    for t in ("20", "1"):
        try:
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-ss", t, "-i", chemin, "-frames:v", "1", "-vf", "scale=320:-2", sortie],
                           timeout=60, check=False, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except Exception:
            pass
        if os.path.exists(sortie) and os.path.getsize(sortie) > 0:
            return sortie
    open(sortie, "wb").close()  # fichier vide : ne pas réessayer à chaque passage
    return None


def scanner(vignettes=True):
    """Relit le dossier de la Bibliothèque (toutes les minutes, et après un envoi ou une suppression)."""
    items, par_id, st = [], {}, {}
    os.makedirs(DOSSIER, exist_ok=True)
    for racine, dossiers, fichiers in os.walk(DOSSIER):
        dossiers[:] = [d for d in dossiers if not d.startswith(".")]
        rel_dossier = os.path.relpath(racine, DOSSIER)
        premier = rel_dossier.split(os.sep)[0].lower() if rel_dossier != "." else ""
        cat = CATS.get(premier, "autre")
        noms = sorted(f for f in fichiers if not f.startswith("."))
        bases_media = {}
        for f in noms:
            ext = os.path.splitext(f)[1].lower()
            if ext in EXT_ST or ext in EXT_IMG or f.endswith(".part"):
                continue
            chemin = os.path.join(racine, f)
            rel = os.path.relpath(chemin, DOSSIER)
            id_ = ident(rel)
            mime = mimetypes.guess_type(f)[0] or "application/octet-stream"
            base = os.path.splitext(f)[0]
            img = next((os.path.join(racine, base + e) for e in (".jpg", ".jpeg", ".png", ".webp") if os.path.exists(os.path.join(racine, base + e))), None)
            try:
                st_ = os.stat(chemin)
            except OSError:
                continue
            it = {"id": id_, "titre": base.replace("_", " ").replace(".", " ").strip(), "cat": cat, "taille": st_.st_size, "mime": mime,
                  "auteur": "", "date": int(st_.st_mtime * 1000), "desc": "", "st": [], "_chemin": chemin, "_img": img}
            items.append(it)
            par_id[id_] = it
            bases_media[base] = it
        for f in noms:
            ext = os.path.splitext(f)[1].lower()
            if ext not in EXT_ST:
                continue
            # Sous-titres rattachés à la vidéo dont le nom est le début du leur.
            cible = max((b for b in bases_media if f.startswith(b)), key=len, default=None)
            if cible is None:
                continue
            chemin = os.path.join(racine, f)
            sid = ident(os.path.relpath(chemin, DOSSIER))
            st[sid] = chemin
            bases_media[cible]["st"].append({"id": sid, "langue": langue_de(f, cible)})
    items.sort(key=lambda i: -i["date"])
    with verrou:
        catalogue["items"], catalogue["par_id"], catalogue["st"] = items, par_id, st
    # Vignettes des vidéos créées en arrière-plan (ffmpeg peut être lent sur un Raspberry).
    if not vignettes:
        return
    for it in items:
        if it["_img"] is None and it["mime"].startswith("video/"):
            p = faire_vignette(it["_chemin"], it["id"])
            if p:
                it["_img"] = p


def boucle_scan():
    while True:
        try:
            scanner()
        except Exception as e:
            print("scan :", e, file=sys.stderr)
        time.sleep(60)


def srt_vers_vtt(octets):
    """SRT (ou VTT) en WebVTT UTF-8 pour le lecteur du navigateur. Les fichiers en Windows-1252/1254 sont convertis."""
    try:
        texte = octets.decode("utf-8-sig")
    except UnicodeDecodeError:
        turc = sum(octets.count(bytes([b])) for b in (0xFD, 0xF0, 0xFE, 0xDD, 0xD0, 0xDE))
        texte = octets.decode("cp1254" if turc * 400 > len(octets) else "cp1252", errors="replace")
    texte = texte.replace("\r\n", "\n").replace("\r", "\n")
    if texte.lstrip().startswith("WEBVTT"):
        return texte.encode("utf-8")
    texte = re.sub(r"(\d{2}:\d{2}:\d{2}),(\d{3})", r"\1.\2", texte)
    return ("WEBVTT\n\n" + texte).encode("utf-8")


def public(it):
    return {k: v for k, v in it.items() if not k.startswith("_")} | {"vignette": it.get("_img") is not None}


class Gestion(BaseHTTPRequestHandler):
    server_version = "Proximo"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def envoyer(self, code, corps=b"", type_="text/plain; charset=utf-8", entetes=None, fermer=False):
        if fermer:
            # Corps de la requête pas lu (envoi refusé) : la connexion est fermée, sinon il serait pris pour la requête suivante.
            self.close_connection = True
        self.send_response(code)
        self.send_header("Content-Type", type_)
        self.send_header("Content-Length", str(len(corps)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (entetes or {}).items():
            self.send_header(k, v)
        if fermer:
            self.send_header("Connection", "close")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(corps)

    def json(self, obj, code=200):
        self.envoyer(code, json.dumps(obj, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")

    def admin_ok(self):
        c = code_admin()
        return bool(c) and self.headers.get("X-Code", "") == c

    def page(self):
        try:
            with open(PAGE, "rb") as f:
                self.envoyer(200, f.read(), "text/html; charset=utf-8")
        except OSError:
            self.envoyer(500, "Page introuvable : vérifie le dossier web/".encode("utf-8"))

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        u = urllib.parse.urlsplit(self.path)
        chemin = urllib.parse.unquote(u.path)
        q = urllib.parse.parse_qs(u.query)
        with verrou:
            par_id, st, items = catalogue["par_id"], catalogue["st"], catalogue["items"]
        # CoMaps réglé sur ce serveur vient y chercher la liste des versions, puis ses cartes (avec reprise).
        if chemin == "/meta/maps.json" or chemin.startswith("/maps/"):
            racine = os.path.realpath(CARTES)
            cible = os.path.realpath(os.path.join(racine, chemin.lstrip("/")))
            if not cible.startswith(racine + os.sep) or not os.path.isfile(cible) or cible.endswith(".part"):
                return self.envoyer(404)
            return self.fichier(cible, "application/json" if cible.endswith(".json") else "application/octet-stream", None)
        if chemin == "/api/info":
            return self.json({"nom": NOM, "type": "raspberry", "fichiers": len(items), "admin": bool(code_admin()), "pages": False})
        if chemin == "/api/catalogue":
            return self.json({"items": [public(i) for i in items]})
        m = re.fullmatch(r"/v/([0-9a-f]{24})", chemin)
        if m:
            it = par_id.get(m.group(1))
            if not it or not it.get("_img"):
                return self.envoyer(404)
            return self.fichier(it["_img"], mimetypes.guess_type(it["_img"])[0] or "image/jpeg", None)
        m = re.fullmatch(r"/s/([0-9a-f]{24})\.vtt", chemin)
        if m:
            p = st.get(m.group(1))
            if not p:
                return self.envoyer(404)
            try:
                with open(p, "rb") as f:
                    return self.envoyer(200, srt_vers_vtt(f.read(3_000_000)), "text/vtt; charset=utf-8")
            except OSError:
                return self.envoyer(404)
        m = re.fullmatch(r"/f/([0-9a-f]{24})", chemin)
        if m:
            it = par_id.get(m.group(1))
            if not it:
                return self.envoyer(404)
            nom = os.path.basename(it["_chemin"]) if "dl" in q else None
            return self.fichier(it["_chemin"], it["mime"], nom)
        # Tout le reste (y compris les tests de « portail captif » des téléphones) : la page de la Bibliothèque.
        return self.page()

    def fichier(self, chemin, mime, telechargement):
        """Envoi d'un fichier avec prise en charge des plages (Range) : lecture et avance rapide dans les vidéos."""
        try:
            taille = os.path.getsize(chemin)
            f = open(chemin, "rb")
        except OSError:
            return self.envoyer(404)
        with f:
            debut, fin, partiel = 0, taille - 1, False
            r = self.headers.get("Range")
            m = re.fullmatch(r"bytes=(\d*)-(\d*)", (r or "").split(",")[0].strip())
            if m and (m.group(1) or m.group(2)):
                partiel = True
                if m.group(1):
                    debut = int(m.group(1))
                    if m.group(2):
                        fin = min(taille - 1, int(m.group(2)))
                else:
                    debut = max(0, taille - int(m.group(2)))
                if debut >= taille or debut > fin:
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{taille}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
            longueur = fin - debut + 1
            self.send_response(206 if partiel else 200)
            self.send_header("Content-Type", mime)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(longueur))
            if partiel:
                self.send_header("Content-Range", f"bytes {debut}-{fin}/{taille}")
            if telechargement:
                self.send_header("Content-Disposition", "attachment; filename*=UTF-8''" + urllib.parse.quote(telechargement))
            self.end_headers()
            if self.command == "HEAD":
                return
            f.seek(debut)
            reste = longueur
            try:
                while reste > 0:
                    bloc = f.read(min(262_144, reste))
                    if not bloc:
                        break
                    self.wfile.write(bloc)
                    reste -= len(bloc)
            except (BrokenPipeError, ConnectionResetError):
                pass

    def do_PUT(self):
        """Envoi d'un fichier depuis la page d'administration (le corps de la requête est le fichier)."""
        u = urllib.parse.urlsplit(self.path)
        if u.path != "/api/envoi":
            return self.envoyer(404, fermer=True)
        if not self.admin_ok():
            return self.envoyer(403, "Code administrateur incorrect".encode("utf-8"), fermer=True)
        q = urllib.parse.parse_qs(u.query)
        cat = q.get("cat", ["autre"])[0]
        nom = os.path.basename(q.get("nom", ["fichier"])[0]).replace("/", "_").replace("\\", "_").strip() or "fichier"
        if nom.startswith("."):
            nom = "_" + nom
        dossier = os.path.join(DOSSIER, DOSSIERS_CAT.get(cat, "Autres"))
        os.makedirs(dossier, exist_ok=True)
        cible = os.path.join(dossier, nom)
        base, ext = os.path.splitext(cible)
        n = 2
        while os.path.exists(cible):
            cible = f"{base} ({n}){ext}"
            n += 1
        try:
            longueur = int(self.headers.get("Content-Length", "-1"))
        except ValueError:
            longueur = -1
        if longueur < 0:
            return self.envoyer(411, fermer=True)
        libre = shutil.disk_usage(dossier).free
        if longueur > libre - 200_000_000:
            return self.envoyer(507, "Plus assez de place sur le disque".encode("utf-8"), fermer=True)
        temp = cible + ".part"
        try:
            with open(temp, "wb") as f:
                reste = longueur
                while reste > 0:
                    bloc = self.rfile.read(min(262_144, reste))
                    if not bloc:
                        raise IOError("envoi interrompu")
                    f.write(bloc)
                    reste -= len(bloc)
            os.replace(temp, cible)
        except Exception:
            try:
                os.remove(temp)
            except OSError:
                pass
            return self.envoyer(500, "Envoi interrompu".encode("utf-8"), fermer=True)
        threading.Thread(target=scanner, daemon=True).start()
        return self.envoyer(200, b"ok")

    def do_DELETE(self):
        m = re.fullmatch(r"/api/fichier/([0-9a-f]{24})", urllib.parse.urlsplit(self.path).path)
        if not m:
            return self.envoyer(404)
        if not self.admin_ok():
            return self.envoyer(403)
        with verrou:
            it = catalogue["par_id"].get(m.group(1))
        if not it:
            return self.envoyer(404)
        try:
            os.remove(it["_chemin"])
            for s in it["st"]:
                p = catalogue["st"].get(s["id"])
                if p:
                    os.remove(p)
        except OSError:
            pass
        scanner(vignettes=False)
        return self.envoyer(200, b"ok")


def main():
    os.makedirs(DOSSIER, exist_ok=True)
    scanner(vignettes=False)  # la liste tout de suite ; les vignettes se font ensuite, sans retarder le démarrage
    threading.Thread(target=boucle_scan, daemon=True).start()
    serveur = ThreadingHTTPServer(("0.0.0.0", PORT), Gestion)
    serveur.daemon_threads = True
    print(f"Proximo : Bibliothèque « {DOSSIER} » servie sur le port {PORT}")
    serveur.serve_forever()


if __name__ == "__main__":
    main()
