# Programmeur NFC

Appli web pour écrire, lire, effacer et verrouiller des patchs NFC (NDEF) depuis Chrome sur Android, grâce à Web NFC.

Ouvre la page en HTTPS dans Chrome sur Android, avec le NFC activé.

## JBL Duo (appli Android)

Le dossier `jbl-duo/` contient une appli qui lie une JBL Go 4 et une JBL Go 5 en Auracast quand on touche une puce NFC, lance une playlist Spotify, et arrête tout au contact suivant.
Le protocole Bluetooth LE est non officiel. Une Go complètement éteinte ne peut pas être allumée à distance : l'appli attend qu'on appuie sur son bouton.
APK : https://github.com/kikcreate/nfc-programmeur/releases/download/jbl-duo/JblDuo.apk

## WiZ Bascule (appli Android)

Le dossier `android/` contient une petite appli qui programme un patch NFC pour allumer/éteindre une lampe WiZ en local (UDP, port 38899).
GitHub Actions la compile à chaque modification et publie l'APK ici :
https://github.com/kikcreate/nfc-programmeur/releases/download/wiz-bascule/WizBascule.apk
