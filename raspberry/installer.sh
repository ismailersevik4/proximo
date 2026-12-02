#!/bin/bash
# Installation du serveur de quartier Proximo sur un Raspberry Pi (3 B+ ou plus récent), Raspberry Pi OS « Bookworm » ou plus récent.
#
#   sudo bash installer.sh                       -> Bibliothèque dans /srv/proximo/bibliotheque (carte SD)
#   sudo bash installer.sh /media/disque/biblio  -> Bibliothèque sur une clé USB ou un disque dur (conseillé)
#
# Ce que fait le script :
#   1. copie le programme dans /opt/proximo et le lance à chaque démarrage (service « proximo ») ;
#   2. crée le Wi-Fi « Proximo-Quartier » (ouvert, sans mot de passe) sur le Wi-Fi du Raspberry ;
#   3. fait ouvrir la page de la Bibliothèque toute seule sur les téléphones qui se connectent (portail captif) ;
#   4. crée le code administrateur (pour ajouter ou supprimer des fichiers depuis un téléphone).
#
# Attention : le Wi-Fi du Raspberry sert ensuite au réseau du quartier. Pour l'installation (téléchargements),
# branche le Raspberry à ta box par un câble réseau.
set -e
cd "$(dirname "$0")"
if [ "$EUID" -ne 0 ]; then echo "Lance le script avec sudo : sudo bash installer.sh"; exit 1; fi
if ! command -v nmcli >/dev/null; then
  echo "NetworkManager est absent : il faut Raspberry Pi OS « Bookworm » ou plus récent (à installer avec Raspberry Pi Imager)."; exit 1
fi
BIB="${1:-/srv/proximo/bibliotheque}"
SSID="${PROXIMO_SSID:-Proximo-Quartier}"

echo "== 1/5 Logiciels (ffmpeg pour les vignettes des vidéos)"
apt-get update -qq && apt-get install -y -qq python3 ffmpeg || echo "   ffmpeg pas installé (pas d'Internet ?) : le serveur marche quand même, sans vignettes automatiques."

echo "== 2/5 Programme"
install -d /opt/proximo/web /etc/proximo "$BIB"
for d in Films Series Musique Revues Livres Cours Applis Autres; do install -d "$BIB/$d"; done
install -m 755 proximo_serveur.py /opt/proximo/proximo_serveur.py
install -m 755 cartes.py /opt/proximo/cartes.py
mkdir -p /srv/proximo/cartes
install -m 644 web/index.html /opt/proximo/web/index.html
if [ ! -s /etc/proximo/code-admin ]; then
  tr -dc '0-9' </dev/urandom | head -c 6 > /etc/proximo/code-admin
fi
chmod 600 /etc/proximo/code-admin

echo "== 3/5 Service au démarrage"
cat > /etc/systemd/system/proximo.service <<UNIT
[Unit]
Description=Serveur de quartier Proximo (Bibliothèque)
After=network.target local-fs.target

[Service]
Environment=PROXIMO_BIBLIO=$BIB
Environment=PROXIMO_PORT=80
Environment=PROXIMO_NOM=Serveur de quartier Proximo
ExecStart=/usr/bin/python3 /opt/proximo/proximo_serveur.py
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now proximo

echo "== 4/5 Wi-Fi « $SSID »"
command -v raspi-config >/dev/null && raspi-config nonint do_wifi_country FR || true
rfkill unblock wifi || true
nmcli con delete "$SSID" >/dev/null 2>&1 || true
nmcli con add type wifi ifname wlan0 con-name "$SSID" autoconnect yes ssid "$SSID" \
  802-11-wireless.mode ap 802-11-wireless.band bg ipv4.method shared ipv4.addresses 10.42.0.1/24 ipv6.method disabled
nmcli con modify "$SSID" connection.autoconnect-priority 100

echo "== 5/5 Portail captif (la page s'ouvre toute seule en se connectant)"
install -d /etc/NetworkManager/dnsmasq-shared.d
echo "address=/#/10.42.0.1" > /etc/NetworkManager/dnsmasq-shared.d/proximo.conf
nmcli con up "$SSID" || echo "   Le Wi-Fi démarrera au prochain redémarrage."

echo
echo "C'est prêt."
echo "  Wi-Fi du quartier : $SSID (sans mot de passe)"
echo "  Adresse de la Bibliothèque : http://10.42.0.1  (ou n'importe quelle adresse : elle s'ouvre toute seule)"
echo "  Ajouter des fichiers depuis un téléphone : http://10.42.0.1/?admin"
echo "  Code administrateur : $(cat /etc/proximo/code-admin)   (gardé dans /etc/proximo/code-admin)"
echo "  Dossier des fichiers : $BIB (un sous-dossier par catégorie)"
