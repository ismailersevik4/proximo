# Proximo

Messagerie Android **sans Internet** : les téléphones se parlent directement en Bluetooth basse consommation et en Wi-Fi direct (Wi-Fi Aware), et chaque téléphone relaie les messages des autres (réseau maillé).

Conçu et développé par **Ismail Ersevik**.

## Ce que fait l'appli (version 1.22.0, APK 54)

- **Radar** : les téléphones Proximo à portée, avec distance approximative, ceux déjà en contact et les inconnus (« ? »).
- **Contacts** : ajout depuis le radar, par QR code ou par code `PRX-XXXX-XXXX` (l'ajout se fait dès que les deux téléphones sont à portée).
- **Messages privés chiffrés** de bout en bout (X25519 + AES-GCM, signés Ed25519), statuts « En attente → Relayé par… → Reçu ».
- **Identité prouvée** (à partir de la 1.5.0) : à chaque liaison, les deux téléphones prouvent qui ils sont (question au hasard signée) ; tous les messages, SOS compris, sont signés de façon vérifiable par n'importe qui, la signature dit à qui le message est destiné, et les accusés « Reçu » sont signés par le destinataire. Une version plus ancienne ne peut plus échanger de messages avec une 1.5.0 : elle reçoit seulement l'offre de mise à jour.
- **Photos** (compressées), **talkie-walkie** (vocal, lu automatiquement à l'arrivée), **position**, **SOS** prioritaire à tout le monde.
- **Wizz** dans les discussions privées : le téléphone du contact sonne et vibre, même en silencieux (un wizz toutes les 30 s au plus ; un wizz arrivé plus de 10 min après s'affiche sans sonner).
- **Bloquer un contact** : plus rien de lui n'arrive (messages, appels, wizz, demandes) ; déblocage depuis Contacts.
- **Position** : coordonnées, distance et direction affichées sous une position ou un SOS reçu (sans carte ni Internet).
- **SOS prioritaire** : il passe devant tout ce qui attend d'être envoyé. « Appel manqué » noté dans la discussion. « Renvoyer » sur un message en échec.
- **Inventaire** : à l'ouverture d'une liaison, les téléphones se disent ce qu'ils ont déjà pour ne pas se le renvoyer.
- **Répondre** à un message précis, **réactions** (👍 ❤️ 😂 😮 🙏), accusé **« Lu »** en discussion privée (désactivable), brouillon gardé par discussion.
- **Sauvegarder son compte** (1.18.0) : un fichier fermé par un mot de passe (scrypt + AES-256-GCM) avec l'identité, les contacts, les groupes, les réglages, la page et, au choix, les discussions ; « J'ai déjà un compte » au premier démarrage pour le récupérer.
- **Changer de téléphone par QR code** (1.18.0) : tout passe directement d'un téléphone à l'autre, chiffré, sans Internet ; l'ancien s'arrête dès que le nouveau a tout.
- **Fichiers joints** 📎 (1.18.0) dans les discussions privées et les groupes : PDF, musique, zip, vidéos sans limite de durée. Jusqu'à 0,9 Mo, le fichier voyage dans le message (relais compris) ; au-delà, ses morceaux chiffrés sont demandés à un membre de la discussion à portée, avec reprise. **GIF animés** et **panneau d'emojis**.
- **Gros fichiers portés par les voisins** (1.19.0) : quand le destinataire est loin, un fichier de discussion de plus de 0,9 Mo est confié en Wi-Fi à des porteurs (50 passages, 50 porteurs, 8 jours, sans taille maximum fixée). Ils ne reçoivent que des morceaux chiffrés et vérifiables, sans la clé, le nom ni le destinataire. Place prêtée : 5 Go au moins, 2 Go toujours laissés libres, jamais sous 30 % de batterie (sauf branché). Un reçu du destinataire les fait effacer.
- **Récupération automatique** des fichiers des discussions (1.19.0) : jamais, 25 Mo, 200 Mo (par défaut) ou toujours. Plus de limite de 8 Go par fichier.
- **« Je vais bien »** (1.19.0) : termine son propre SOS partout où il est arrivé ; la sirène s'arrête, et ne sonne plus chez ceux qui reçoivent le SOS après.
- **Jusqu'à 50 relais** (1.18.1 ; 7 avant) pour les textes, groupes, « Tout le monde », SOS, photos, vocaux et petits fichiers. La sirène d'un SOS sonne jusqu'à 24 h après son envoi, avec son âge dans la notification.
- **Test de liaison** vers un contact : chemin emprunté (direct ou via combien de relais) et temps d'aller-retour.
- **Relais fixe** : un téléphone laissé branché relaie à portée maximale, sans sonner ni notifier.
- **Bluetooth seul** : indiqué dans la discussion ; photos et vocaux plus légers quand il n'y a pas de Wi-Fi direct.
- **Petit Wi-Fi à plusieurs** (1.22.0) : jusqu'à 8 téléphones dans le même petit Wi-Fi (contacts en version 1.22 ; le nombre réel dépend du téléphone qui le crée). Celui qui le crée, le « centre », est de préférence sur secteur ou mieux chargé ; presque à plat, il passe la main ; s'il disparaît, les autres se retrouvent. Les membres se relient aussi directement entre eux. Il reste ouvert tant qu'une discussion avec l'un d'eux est à l'écran. Les téléphones qui ont le Wi-Fi Aware peuvent y venir aussi.
- **Relais sans Bluetooth** (1.22.0) : un téléphone ouvre ou rejoint un petit Wi-Fi aussi pour les messages qu'il porte pour les autres, et peut passer d'un groupe à l'autre pour les livrer.
- **Supprimer plusieurs messages** (1.22.0) : appui long sur une bulle → « Sélectionner plusieurs ».
- **Se retrouver sans Bluetooth** (1.21.0) : deux contacts qui se sont déjà reliés gardent chacun la clé de rendez-vous de l'autre (envoyée chiffrée et signée). Bluetooth éteint ou bloqué, le téléphone ouvre un petit Wi-Fi dont le nom et le mot de passe viennent de cette clé, et ses contacts le reconnaissent et le rejoignent sans rien accepter ; l'identité est prouvée avant tout échange. La première rencontre demande toujours le Bluetooth (ou un Wi-Fi commun). Ouvert en continu quand quelque chose attend ou juste après la coupure, sinon par moments. Version 1.21.0 des deux côtés, Android 10 et plus, Wi-Fi allumé ; localisation allumée pour aller plus vite (sans elle, recherche directe, plus lente).
- **Galerie Proximo** (1.20.1) : photos, vidéos et GIF des discussions, dans le Profil et dans chaque discussion, sans copie ; filtres, tri par taille, sélection multiple. **Enregistrer sur le téléphone** : dans la galerie (album « Proximo ») ou dans un dossier choisi, un ou plusieurs à la fois. Enregistrement automatique au choix (éteint au départ ; photos et/ou vidéos des contacts et groupes ; 25, 100, 200 Mo ou sans limite ; s'arrête sous 2 Go libres).
- **Envoi à plusieurs** (1.20.1) : photos, vidéos et fichiers choisis d'un coup, avec contrôle avant l'envoi. Avertissement avant d'effacer une discussion dont un gros fichier n'a pas encore été récupéré.
- **Wi-Fi d'abord** (1.20.0) : le Bluetooth sert à se trouver et aux petits messages ; dès qu'il y a du lourd pour un voisin (photos, liste de la Bibliothèque, fichiers, plus de 30 Ko en tout), le Wi-Fi de secours s'ouvre tout seul, sans box, et se ferme quand il ne sert plus. Le Bluetooth commence sans attendre et garde tout si le Wi-Fi ne s'ouvre pas. Android 10 et plus, Wi-Fi allumé.
- **Wi-Fi commun** (1.19.1) : deux téléphones sur le même Wi-Fi (box même sans Internet, partage de connexion, Wi-Fi du quartier) se trouvent et se parlent par lui, même Bluetooth éteint : demandes de contact, messages, Bibliothèque, appels, fichiers. Identité prouvée comme sur les autres réseaux. Ne marche pas si la box isole ses appareils (Wi-Fi « invité ») : les autres réseaux prennent alors le relais.
- **Première rencontre plus rapide** (1.19.1) : en Bluetooth, les demandes de contact et la liste de la Bibliothèque passent avant les photos et les gros fichiers ; un échange de liste perdu est redemandé en quelques secondes. Bandeau « Bluetooth éteint » avec un bouton pour l'activer.
- **Wi-Fi de secours** (1.17.0) : quand deux téléphones ne sont reliés qu'en Bluetooth (l'un des deux n'a pas le Wi-Fi Aware), Proximo ouvre tout seul un petit Wi-Fi entre eux pour un appel, une vidéo, un fichier de la Bibliothèque de plus de 1 Mo ou une mise à jour, puis le ferme quand il ne sert plus. Rien à accepter : le nom et le mot de passe, nouveaux à chaque fois, passent chiffrés par le Bluetooth. Android 10 et plus, Wi-Fi allumé, version 1.17.1 des deux côtés (journal des essais dans les réglages) ; appels et vidéos entre contacts seulement ; désactivable dans les réglages.
- **Groupes modifiables** : le créateur ajoute ou retire des membres (le retrait change la clé du groupe).
- **Groupes** (clé de groupe partagée) et canal **« Tout le monde »** (public, à portée).
- **Appels vocaux** (bêta) chiffrés de bout en bout, en Wi-Fi direct, en direct ou via un voisin relais (2 sauts).
- **Vidéos courtes** (15 s, 3,5 Mo max), uniquement par le Wi-Fi : en message dans « Tout le monde », en fichier joint (donc portée par les voisins) en privé et en groupe.
- **Messages en attente** : ce qui ne peut pas partir est gardé et part dès qu'un voisin apparaît.
- **Jeux** (Profil → Jeux, ou menu d'une discussion, 1.11.0) : morpion, puissance 4 et tavla (backgammon) à deux avec un contact, quiz (6 thèmes, 10 questions chronométrées, classement) avec un contact ou un groupe. Chaque coup part comme un message privé ou de groupe (chiffré, relayé, accusé) : on joue à portée ou à distance au rythme des passages. Coups numérotés et vérifiés avec les règles ; dés du tavla équitables sans arbitre (engagement puis révélation des secrets des deux joueurs). Règles testées (`app/src/test`).
- **Jeux du salon** (1.12.0) : échecs, dames (10 × 10), bataille navale et pendu ; petits chevaux, memory, okey, cartes de couleurs, belote (à 4), loup-garou (4 à 10, le téléphone fait le meneur) et dessin à faire deviner. À deux avec un contact, à plusieurs dans un groupe : celui qui lance ouvre un salon, les autres rejoignent, il lance la partie. Dés et cartes viennent d'un tirage commun (chaque téléphone apporte une part de hasard, engagée d'avance) ; grilles de bataille navale et mot du pendu sont scellés au départ et vérifiés à la fin. Limite connue : aux jeux de cartes, l'appli connaît l'ordre du paquet et cache seulement le jeu des autres à l'écran.
- **Quartier** (onglet Quartier, 1.13.0) : petites annonces (je donne, je cherche, j'échange, je vends, coup de main) avec photo et date de fin ; carte partagée (eau, nourriture, soins, abri, courant, rendez-vous, danger) posée à sa position, affichée en plan sans fond de carte avec distance et direction, et ouverte d'un bouton sur la vraie carte hors ligne d'Organic Maps si l'appli est installée (1.13.1) ; annuaire des compétences (une fiche par personne). Fiches signées qui circulent comme les Pages, même modération, effacées partout à leur date de fin.
- **Applis dans la Bibliothèque** (1.13.2) : un fichier .apk (Organic Maps par exemple) est rangé dans la catégorie « Applis » et s'installe d'un bouton, après un avertissement et la confirmation d'Android.
- **Retirer un fichier partagé** (1.14.3) : supprimer son propre fichier le retire aussi de la Bibliothèque des autres (retrait signé par l'auteur) ; les fichiers supprimés avec une version plus ancienne sont nettoyés au démarrage.
- **Revue complète** (1.15.0) : onglet « Quartier » en bas (annonces, carte, compétences, pages) à la place de « Tout le monde », qui reste en tête des Discussions ; la Bibliothèque ne garde que les fichiers ; SOS sur le Radar. Corrections : votes de sondage arrivés avant le sondage, sirène, salon des jeux, choix des cartes, serveur, fichier repassé en privé.
- **Suite de la revue** (1.16.0) : un fichier retiré par son auteur reste chez ceux qui l'ont déjà, qui le partagent alors sous leur nom (1.16.1) ; jeux : resynchronisation après un message perdu, joueur absent écarté par l'hôte, chrono du dessin ; sondages : le vote le plus récent gagne ; réglage « Sirène des SOS », volume des alarmes toujours remis ; modérateur renvoyé sans effet ; message clair si l'horloge du téléphone est fausse ; cartes annoncées seulement quand elles sont complètes.
- **Serveur de quartier** (1.13.4) : la page du navigateur a un onglet « Quartier » en lecture seule (annonces, points de la carte, compétences) sur le serveur Android, et la catégorie « Applis » partout.
- **Cartes avec les rues** (1.14.0) : le serveur de quartier (téléphone Android ou Raspberry) distribue les cartes hors ligne de l'appli CoMaps, jumelle libre d'Organic Maps. Il les télécharge une fois avec Internet (Serveur de quartier → 4, ou `cartes.py` sur le Raspberry) ; dans CoMaps, Paramètres → Avancé → « Serveur de cartes personnalisées » → l'adresse du serveur. CoMaps doit être de la même série que les cartes. Dans Quartier → Carte, deux boutons ouvrent les points dans Organic Maps ou dans CoMaps. Un bouton du serveur télécharge aussi l'appli CoMaps officielle et la range dans la Bibliothèque, catégorie Applis (1.14.1).
- **Sondages** (menu d'une discussion, 1.13.0) : une question, 2 à 6 réponses ; un vote est une réaction chiffre sur le message, donc lisible aussi sur une version plus ancienne.
- **SOS** (1.13.0) : bouton aussi dans l'écran Discussions ; sirène de 15 s au volume des alarmes chez ceux qui le reçoivent (une par personne toutes les 2 minutes, coupée dès qu'on ouvre Proximo).
- **Pages du quartier** (Bibliothèque → Pages, 1.10.0) : comme les Skyblog d'avant, chacun a sa page (Services, Troc et dons, Infos du quartier, Associations, Boutiques, Blogs) avec photo de couverture, présentation, lieu et contact, y publie des articles (jusqu'à 3 photos), les autres commentent et s'abonnent (notification à chaque nouvel article). Annuaire par catégorie, recherche, fil des derniers articles. Tout est signé par son auteur et circule de voisin en voisin ; une modification remplace l'ancienne version partout ; signalements et modération comme la Bibliothèque. Visibles aussi sur le serveur de quartier.
- **Serveur de quartier** (Profil, 1.9.0) : ce téléphone montre la Bibliothèque comme un site web à tous ceux qui sont sur son Wi-Fi (qu'il peut créer lui-même), même sans Proximo et même sur iPhone : lecture des films et de la musique dans le navigateur, sous-titres, téléchargements. Seuls les fichiers « Tout le monde » entièrement sur le téléphone sont visibles. Il peut récupérer tout seul les fichiers partagés par les voisins. Même page que le serveur Raspberry Pi (dossier `raspberry/`).
- **Partager Proximo** (Profil, 1.8.1) : envoie l'appli installée à un téléphone qui ne l'a pas encore (Quick Share, Bluetooth classique…).
- **Mises à jour** depuis l'appli : par Internet (Releases GitHub) ou **de téléphone à téléphone** par Wi-Fi direct, avec secours Bluetooth (lent, reprise automatique).
- **Suppression** de messages et effacement de discussions (sur le téléphone seulement) ; les messages en transit sont gardés par les relais 14 jours (petits messages), 8 jours (photos, vidéos, vocaux longs, petits fichiers), plafond 300 Mo ; 30 jours chez l'expéditeur. Date complète et mention « reçu le… » pour les messages arrivés en retard, fiche détail au toucher.
- **Photos de profil** échangées entre téléphones, **notification vivante** (téléphones à portée, messages en attente).
- **Bibliothèque** (1.7.0) : l'« Internet du quartier » sans Internet. Chacun ajoute ses fichiers (films, séries, musique, revues, livres, cours) pour tout le monde, pour ses contacts ou pour lui seul ; le catalogue passe de voisin en voisin, même en Bluetooth. Le fichier reste chez ceux qui l'ont : on le récupère par morceaux vérifiés chez les voisins à portée, en Wi-Fi direct (aussi en Bluetooth jusqu'à 15 Mo, par petites tranches pour laisser passer les messages), avec reprise et plusieurs sources à la fois. Doublons réunis, place réservée réglable (10 Go par défaut).
- **Lecteur VLC** (1.8.0) : le moteur de VLC (libVLC, licence LGPL 2.1) lit tous les formats (MKV, AVI, MP4, AC3, DTS…), même pendant la réception (un petit serveur local, sur le téléphone seulement, attend les morceaux qui manquent). Plein écran sans barre d'état ni barre de navigation (1.8.2), bouton pour passer à l'horizontale, pistes audio, format de l'image, avance/recul de 10 s.
- **Sous-titres** : pistes de la vidéo, fichiers ajoutés depuis le téléphone (SRT, ASS, SSA, VTT, SUB, ou un .zip de site de sous-titres), remis en UTF-8 (accents et lettres turques corrects), recherche sur Internet, décalage ±0,5 s, et partage des sous-titres avec la vidéo pour les voisins.
- **Modération de la Bibliothèque** : signalements ; le super admin (clé unique, importée sur son téléphone par un appui long sur « Version installée » dans les réglages) nomme et retire des modérateurs ; lui et eux masquent un fichier (les copies reçues sont effacées partout) ou bloquent un auteur pour tout le réseau. Toutes les décisions sont signées et circulent comme le reste.
- Modes **Normal / Priorité portée / Priorité batterie** (en batterie, le téléphone peut dormir quand personne n'est à portée).

Android 8 et plus. Interface en français.

## Serveur Raspberry Pi

Le dossier `raspberry/` contient le serveur de quartier pour Raspberry Pi 3 B+ et plus récents (Python, sans dépendance) et son script d'installation : Wi-Fi « Proximo-Quartier », page qui s'ouvre toute seule, envoi de fichiers depuis un téléphone avec un code administrateur. Voir `raspberry/LISEZMOI.md`. La page web est la même que celle du téléphone (`app/src/main/assets/web/index.html`, copiée dans `raspberry/web/`).

## Installer

Télécharger `Proximo.apk` dans [Releases](https://github.com/ismailersevik4/proximo/releases/tag/android), l'ouvrir sur le téléphone et accepter l'installation. Ensuite, l'appli propose elle-même les nouvelles versions.

## Compilation

GitHub Actions compile et signe l'APK à chaque modification (`.github/workflows/apk.yml`). La clé de signature est dans `signing/proximo.jks.enc`, chiffrée ; seul le secret `ANDROID_KEYSTORE_PASS` permet de l'ouvrir.

Pour une nouvelle version : augmenter `appVersionCode` (+1) et `appVersionName` dans `app/build.gradle.kts`.

## Organisation du code

- `core/` : identité et clés, chiffrement, base de données, réglages.
- `mesh/` : trames, Bluetooth (`BleTransport`), Wi-Fi Aware (`AwareTransport`), Wi-Fi de secours (`P2pTransport`), relais et file d'attente (`MeshCore`), service de premier plan.
- `msg/` : messagerie (contacts, groupes, messages, notifications).
- `call/` : appels vocaux directs.
- `update/` : mises à jour (Internet et voisin à voisin).
- `library/` : Bibliothèque (fiches signées, catalogue, transferts par morceaux, modération, base `library.db`).
- `ui/` : écrans Jetpack Compose.
