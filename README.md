# Programmeur NFC

Appli web pour écrire, lire, effacer et verrouiller des patchs NFC (NDEF) depuis Chrome sur Android, grâce à Web NFC.

Ouvre la page en HTTPS dans Chrome sur Android, avec le NFC activé.

## WiZ Bascule (appli Android)

Le dossier `android/` contient une petite appli qui programme un patch NFC pour allumer/éteindre une lampe WiZ en local (UDP, port 38899).
GitHub Actions la compile à chaque modification et publie l'APK ici :
https://github.com/kikcreate/nfc-programmeur/releases/download/wiz-bascule/WizBascule.apk

## Télécommande TV (appli Android)

Le dossier `telecommande-tv/` contient une télécommande Wi-Fi pour les TV Samsung Tizen (2016 et après), avec des patchs NFC qui allument la TV et ouvrent Netflix, YouTube, etc.
Tout passe par le réseau local : HTTP 8001, WebSocket 8002 et Wake-on-LAN.
APK : https://github.com/kikcreate/nfc-programmeur/releases/download/telecommande-tv/TelecommandeTV.apk
