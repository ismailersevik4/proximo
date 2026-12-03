# Serveur de quartier Proximo pour Raspberry Pi

Le Raspberry Pi crée le Wi-Fi **« Proximo-Quartier »**. Tout téléphone qui s'y connecte (Android, iPhone, même sans Proximo) voit la **Bibliothèque du quartier** dans son navigateur : films et musique en lecture directe, revues et livres, téléchargement des fichiers. Pas besoin d'Internet.

## Ce qu'il faut

- Un **Raspberry Pi 3 B+** (ou plus récent) avec **Raspberry Pi OS « Bookworm »** (à installer avec Raspberry Pi Imager).
- Une **clé USB ou un disque dur** pour les fichiers (conseillé : la carte SD est petite et s'use).
- Une alimentation (prise, batterie externe ou panneau solaire avec batterie : environ 5 V 2,5 A).
- Pour l'installation seulement : un câble réseau vers ta box (le Wi-Fi du Raspberry servira au quartier).

## Installer

1. Copie le dossier `raspberry` sur le Raspberry (clé USB, ou `git clone https://github.com/ismailersevik4/proximo`).
2. Branche le disque. Repère son dossier (souvent `/media/<nom>/<disque>`).
3. Dans le dossier `raspberry` :
   ```
   sudo bash installer.sh /media/<nom>/<disque>/bibliotheque
   ```
4. Le script affiche à la fin le **code administrateur**. Note-le.

## Ajouter des fichiers

- **Depuis un téléphone** : connecte-toi au Wi-Fi « Proximo-Quartier », ouvre `http://10.42.0.1/?admin`, tape le code, choisis la catégorie et les fichiers, « Envoyer ».
- **Ou directement sur le disque** : un dossier par catégorie (`Films`, `Series`, `Musique`, `Revues`, `Livres`, `Cours`, `Autres`). La liste se met à jour toute seule chaque minute.
- **Sous-titres** : même nom que la vidéo, avec la langue : `Mon film.mp4` + `Mon film.fr.srt` (ou `.tr.srt`). Le navigateur les propose dans le lecteur.
- **Vignettes** : une image `Mon film.jpg` à côté de la vidéo, sinon elle est faite automatiquement (ffmpeg).

## Distribuer les cartes avec les rues (appli CoMaps)

CoMaps est une appli de cartes gratuite qui marche sans Internet (la jumelle d'Organic Maps). Elle peut prendre ses cartes sur ce serveur au lieu d'Internet.

1. Tant qu'il y a Internet, sur le Raspberry :
   ```
   sudo python3 /opt/proximo/cartes.py liste France_Rhone
   sudo python3 /opt/proximo/cartes.py prendre France_Rhone-Alpes_Rhone France_Rhone-Alpes_Loire
   ```
   `prendre France` télécharge toute la France (92 cartes, 5,5 Go). Une commande coupée se relance : elle reprend où elle s'était arrêtée. `etat` montre ce qui est là, `maj` met à jour.
2. Sur chaque téléphone, dans CoMaps : Paramètres → Avancé → « Serveur de cartes personnalisées » → l'adresse du serveur (par exemple `http://10.42.0.1`), puis télécharger la région comme d'habitude.

À savoir : une version de CoMaps n'accepte que les cartes de sa « série » (la plus récente dont la date est avant celle de la version de CoMaps, écrite en bas de CoMaps → Paramètres). `cartes.py series` montre les séries ; `--serie 2026.06.28` en choisit une autre que la plus récente. Le plus simple est de déposer aussi l'APK de CoMaps dans le dossier `Applis` : tout le monde aura la même version.

## Bon à savoir

- Les navigateurs lisent les **MP4 (H.264 + AAC)**, le MP3 et le WebM. Pour un MKV ou un AVI, la page propose de le télécharger et de l'ouvrir avec VLC (ou avec Proximo, qui a le lecteur VLC). Le plus simple : mettre les films en MP4.
- Portée : celle du Wi-Fi du Raspberry (une maison, une cour). Un Raspberry Pi 3 B+ sert sans problème quelques personnes en même temps.
- Partage seulement ce que tu as le droit de partager.
- Commandes utiles : `sudo systemctl status proximo` (état), `sudo systemctl restart proximo` (relancer), `sudo cat /etc/proximo/code-admin` (code).
- Mise à jour : recopie le dossier `raspberry` à jour et relance `sudo bash installer.sh <même dossier>` (le code administrateur est gardé).

Proximo — conçu et développé par Ismail Ersevik.
