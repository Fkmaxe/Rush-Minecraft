# Validation — corrections des 8 et 9 décembre 2026

La référence actuelle est [rush-rules.md](rush-rules.md). Les comptes rendus plus anciens ci-dessous décrivent les profils testés à leur date, dont certaines règles ont depuis été remplacées.

## Anti-triche — 20 décembre 2026

Il agit en deux temps, sans sanction automatique (README, section « Anti-triche ») :
- refus silencieux des poses, casses et allumages de TNT qu’aucun client ne peut faire : hors de portée (plus de 5 blocs des yeux), à travers un bloc opaque ou sur une face cachée ;
- mesures et alertes au staff : anti-KB, portée des coups, coups sans bras, CPS, pont sans viser, vol et refus répétés. Une alerte suit le chemin d’un `/report` (route `POST /cheat`, table `reports`, notes du joueur), au plus une par minute pour un même joueur et un même contrôle.

Code local uniquement : ni la VM ni le réseau local habituel n’ont été touchés.

Vérifié :
- `python3 -m unittest discover -s tests` : 82 tests OK. Nouveaux tests :
  - règles géométriques (`tests/java/CheatRulesCheck.java`) ;
  - une alerte au plus par minute, sans sanction (`test_moderation.py`) ;
  - route `/cheat` : 200, 400 pour un contrôle inconnu, un UUID invalide ou un joueur manquant, 401 sans le jeton de l’instance (`test_http.py`).
- La marche des lignes de vue, avec son raccourci, donne exactement le même résultat qu’un calcul de référence, sur 20 000 segments aléatoires dans un monde plein à 40 %.
- Coût : 20 000 contrôles dans un monde plein à 30 %, avec 15 positions d’yeux :
  - 18,8 µs en moyenne. Le pire cas mesuré, 1,7 ms, vient de la compilation JIT ;
  - cases examinées : 613 en moyenne, 4 328 au 99e centile, 7 804 au pire.
- `scripts/smoke_legacy.py` (réseau isolé, deux clients 1.9.4) : **PASS** à toutes les étapes. Dans la nouvelle étape :
  - acceptés : une pose légitime et un pont de 10 blocs posés en regardant le ciel ;
  - refusés : une pose à 5,5 blocs, une pose sous la plateforme vue d’en haut, une pose et une casse de TNT derrière un mur ;
  - plus grand déplacement en un tick dans le sens du recul : 1,7 à 1,9 fois la vitesse du recul pour le client qui le suit, 0,007 à 0,02 pour celui qui l’ignore (seuil 0,6) ;
  - coups portés à 4,5 blocs : mesurés à 4,1 blocs des yeux à la hitbox (seuil 3,3) ;
  - les 7 alertes ont visé le compte tricheur, sont arrivées dans le chat du modérateur et sont enregistrées dans `reports`. Le compte qui joue normalement n’a eu ni refus ni alerte ;
  - plus tard dans la partie, la TNT allumée au lit adverse, les poses et les coups sont passés sans autre refus ;
  - coût sur la partie (118 s, 2 joueurs) : 80 ms de CPU au total, 1,3 ms pour le pire appel.

Constaté : CraftBukkit 1.9.4 ignore déjà, sans aucun événement, une pose dont le coin du bloc est à plus de 6 blocs des yeux. Le premier essai du smoke test visait un coin à 6,1 blocs : rien n’est arrivé au plugin. Le scénario vise maintenant un bloc à 5,5 blocs.

Limites :
- les bots n’ont pas de physique. Le comportement de vrais clients (1.9 à 1.21, ping variable, pont rapide accroupi) reste à observer en partie, avec `anticheat_summary` et `scripts/analyze_logs.py` ;
- ni la vitesse de déplacement ni le timer ne sont contrôlés ;
- les seuils sont provisoires. Un drag click dépasse le seuil de 30 CPS ; ce n’est qu’une alerte ;
- non déployé sur la VM.

## La 1.9.4 devient le réseau principal de la VM — 14 décembre 2026, 23 h 36

Elle a repris la place de l’ancien réseau :
- dossier `/opt/rush`, service et commande `rush`, utilisateur `rush` ;
- ports d’origine : 25565 pour les joueurs, 25566 pour le lobby, 8787 pour l’API, parties à partir de 25600 ;
- au plus 7 parties, comme avant, et mode en ligne ;
- base copiée de la 1.21 (même schéma, code de la base identique sur les deux branches) : 6 joueurs, 23 parties, 10 lignes de statistiques, 6 sanctions dont un avertissement en cours, 1 ami. Les fiches de parties de `runtime/history` ont aussi été copiées.

L’ancien réseau 1.21 est gardé tel quel dans `/opt/rush-1.21-sauvegarde`, éteint et sans service ni commande. `RESTAURER.txt` y décrit le retour en arrière ; l’unité systemd et la commande d’origine sont dans `restauration/`. Dans `/home/debian`, `rush-server.tar.gz` est désormais le paquet 1.9.4, que `maj-rush.sh` installe ; l’archive 1.21 s’appelle `rush-server-1.21.tar.gz`. Le service, la commande et l’utilisateur `rush194` de l’installation côte à côte ont été retirés.

Vérifié :
- avant l’arrêt, aucune partie en cours et aucun joueur connecté. Coupure d’environ 15 s ;
- le proxy écoute sur 0.0.0.0:25565 en mode en ligne, et le lobby (MC 1.9.4) sur 25566. Rien n’écoute plus sur 25594, 25595 ni 8794 ;
- le jar du lobby est le jar empaqueté, et la console du lobby n’a aucune erreur ;
- `rush deploy-test --mode 1v1` : **PASS** (Paper 1.9.4, protocole 110) ;
- depuis le poste local, 192.168.1.112:25565 répond au ping et 25594 refuse la connexion ;
- la sauvegarde a la même empreinte que l’ancien `/opt/rush` arrêté : 1 630 fichiers, 413 Mo. La map `mdt` de la 1.21 n’avait pas changé depuis sa copie du déploiement.

## Réseau 1.9.4 sur la VM, à côté de `/opt/rush` — 14 décembre 2026

`install.sh` prend une option `--name` : le service systemd et la commande d’administration prennent ce nom, et le pare-feu ouvre le `proxy_port` configuré. Sans elle, l’installeur réécrivait toujours le service `rush` et la commande `rush` : une deuxième installation aurait détourné celle en place. `package.sh` transmet ses options à Maven, pour empaqueter hors ligne (`-o`).

Installé sur la VM (192.168.1.112) :
- dossier `/opt/rush-194`, utilisateur système `rush194`, service et commande `rush194` ;
- ports : 25594 pour les joueurs, 25595 pour le lobby, 8794 pour l’API, parties à partir de 25700. Au plus 2 parties, car la RAM est partagée avec `/opt/rush`. Mode en ligne ;
- maps `mdt` et `classic` copiées de `/opt/rush`. `mdt` a été convertie au premier démarrage (8 668 blocs, 96 entités de bloc, 48 chunks), l’original est gardé dans `world.modern` ;
- comptes admin copiés de la base de `/opt/rush` : FK_Crokmoo, FK_Maxe (deux UUID) et _Yosu_.

Vérifié :
- téléchargements vérifiés par SHA-256 : Paper 1.9.4-775, Temurin 8u514-b01, Velocity 3.4.0-563, BungeeGuard, ViaVersion et ViaBackwards 5.12.2 ;
- le jar du lobby est le jar empaqueté, `spigot.yml` a les rayons de fusion de la 1.21, et la console du lobby n’a aucune erreur ;
- `rush194 deploy-test --mode 1v1` : **PASS** (Paper 1.9.4, protocole 110) ;
- 192.168.1.112:25594 répond au ping depuis le poste local ;
- `/opt/rush` est intact : son service est resté actif, et les empreintes sont les mêmes avant et après pour `/usr/local/bin/rush`, `rush.service`, le jar Rush, `runtime/settings.json` et `install.sh`.

## Objets de fin de partie du joueur tué par le dernier coup (version 1.21) — 14 décembre 2026

Symptôme, toujours présent après le correctif des objets fantômes du 13 décembre : en fin de partie, un joueur n’a rien dans sa barre, pas même le lit « Retour au spawn », et doit se reconnecter pour l’avoir. C’est le joueur dont la mort termine la partie.

Cause : `finish()` s’exécute pendant l’événement de cette mort, et `afterGame` s’appliquait aussi au joueur en train de mourir.
- `afterGame` lui remettait toute sa vie. Or le serveur refuse la réapparition d’un joueur qui a de la vie. La demande du client, envoyée aussitôt à cause de `DO_IMMEDIATE_RESPAWN`, était donc ignorée.
- L’événement terminé, le serveur vidait son inventaire (`setKeepInventory(false)`), lit compris. Le renvoi d’inventaire du 13 décembre envoyait donc un inventaire déjà vide.

Le code de Paper 1.21.11 le confirme sur les deux points :
- `ServerPlayer.die` vide l’inventaire après `PlayerDeathEvent` ;
- `handleClientCommand` ignore la réapparition tant que la vie est au-dessus de 0.

Correctif : `finish()` saute les joueurs morts. Leur réapparition leur donne l’état d’après-partie, par le gestionnaire `respawn`, qui le fait déjà quand la partie est finie.

Vérifié :
- compilation Maven et 75 tests Python OK ; dans le jar, `finish()` teste `isDead` avant `afterGame` ;
- sur la branche `portage-1.9.4`, le même correctif passe la partie de bout en bout de `smoke_legacy.py` (commit `4bef1a1`). Sans lui, le joueur tué par le dernier coup ne réapparaissait pas, gardait 20 PV et n’avait rien dans sa barre.

**Non testé en jeu sur main** : `smoke_network.py` demande Node et mineflayer, absents ici. Pour le confirmer, finir une partie en tuant le dernier adversaire : il doit réapparaître au milieu de la carte avec le lit en main.

## Portage complet en Minecraft 1.9.4 (branche `portage-1.9.4`) — 14 décembre 2026

Tous les serveurs Paper passent en 1.9.4 (build 775, protocole 110). Ils tournent sous un JRE Temurin 8 épinglé (`artifacts/jre8`). Velocity reste sous Java 21, avec ViaVersion pour les clients plus récents. Un client 1.9.4 joue désormais sans aucune traduction de protocole.

Changements :
- le plugin est compilé en Java 8 contre l’API et le serveur 1.9.4 (`v1_9_R2`, jar patché par paperclip via `scripts/patch_paper.py`). Les fichiers de configuration gardent les noms modernes, traduits par `Mat` ;
- les maps sont au format 1.9 (`region` seul, lumière et hauteurs calculées). Au démarrage, l’orchestrateur convertit automatiquement les mondes 1.21 et garde l’original dans `world.modern`. L’éditeur enregistre des mondes 1.9 ;
- dans l’orchestrateur : `server.properties` et `spigot.yml` au format 1.9, ping en protocole 110, Java 8 pour Paper (`java_legacy`).

Corrections trouvées par la partie de bout en bout :
- Paper 1.9.4 refuse l’option `--nogui` et s’arrête aussitôt. Elle est remplacée par `--nojline`, qui donne une console simple lue sur stdin ;
- en 1.9, fermer la boutique jette devant le joueur, parfois dans le vide, le paiement resté dans les cases d’échange et l’objet tenu au curseur (`ContainerMerchant.b`, `Container.b`). Le plugin les remet dans l’inventaire, comme en 1.21, sauf à la mort.

Corrections après les premières parties jouées en 1.9.4 :
- **Les PNJ donnaient de l’expérience.** CraftBukkit 1.9.4 ignore `experienceReward` quand il construit l’offre côté serveur : `rewardExp` reste vrai. Chaque achat faisait donc tomber des orbes au marchand, placé sur le joueur. Le plugin remet `setExperienceReward(false)` sur les offres du marchand.
- **Les objets de deux générateurs voisins fusionnaient en un seul tas.** Spigot 1.9.4 fusionne les objets au sol jusqu’à 2,5 blocs, la 1.21 jusqu’à 0,5, et la map MDT a des générateurs du même type à 2 blocs l’un de l’autre. L’orchestrateur écrit maintenant dans `spigot.yml` les rayons des serveurs 1.21 : 0,5 pour les objets, -1 pour l’expérience.
- **Le joueur tué par le dernier coup n’avait aucun objet en fin de partie.** La partie se termine pendant l’événement de sa mort, et `finish()` lui appliquait déjà l’état d’après-partie, vie remise à 20 comprise. Avec de la vie, il n’était plus mort pour le serveur : la réapparition automatique ne se faisait pas, et sa demande de réapparition était ignorée. Après l’événement, le serveur vidait en plus son inventaire, lit « Retour au spawn » compris. Il fallait se reconnecter pour l’avoir. `finish()` ne touche plus aux joueurs morts : leur réapparition, au tick suivant, leur donne l’état d’après-partie.
- **`scripts/build.sh` remplace les jars de `artifacts/` en une seule étape.** Un réseau en marche les copie à chaque nouvelle partie : une copie progressive pouvait lui en donner un incomplet.

`smoke_legacy.py` vérifie ces trois corrections :
- **Achat :** il ne fait apparaître aucune orbe. Sans la correction, il en faisait apparaître une, et le bot gagnait 10 points d’expérience.
- **Fusion :** 3 boules de slime, dont 2 au même endroit et 1 à 2 blocs, donnent 2 tas.
- **Fin de partie :** juste après le dernier coup, B réapparaît, et les deux joueurs tiennent en main le lit « Retour au spawn », sans se reconnecter. Sans la correction, A avait son lit, mais B ne réapparaissait pas, gardait 20 PV et n’avait rien dans la case du lit.

Vérifié :
- compilation Maven hors ligne ; les classes sont en Java 8 ;
- `python3 -m unittest discover -s tests` : **78 tests OK**, dont la conversion de map (`test_convert_map`) ;
- `python3 scripts/smoke_legacy.py` : **PASS 14/14** avec la map du dépôt, contrôles de l’expérience, de la fusion et de la fin de partie compris. Il fait jouer deux clients 1.9.4 minimaux, écrits en Python, sans Node ;
- le même test avec la map MDT 1.21 de la VM, lancé avant l’ajout de ces trois contrôles : **PASS 14/14**. La map est convertie automatiquement au chargement (8 668 blocs, 96 entités de bloc, 48 chunks).

Le parcours de `smoke_legacy.py` :
- lobby, menu `/rush`, file 1v1, déploiement, transfert ;
- coup de poing : 2,52 de dégâts avec 4 d’armure ; le recul de 0,3 / 0,28 arrive tel quel au client ;
- TNT : amorçage, explosion, propulsion reçue par le client ;
- boutique : le PNJ ouvre le hub, puis le marchand 1.9 « Le Bâtisseur ». Achat de 4 grès pour 1 bronze ; à la fermeture, le paiement restant et l’achat tenu au curseur reviennent dans l’inventaire ;
- les commandes console de `tests_gameplay.py`, dans leur forme 1.9 ;
- réapparition avec lit ;
- lit ennemi : minage refusé, puis lit détruit par une TNT allumée au briquet ;
- fin de partie : B, tué par le dernier coup, réapparaît aussitôt, puis A et B tiennent le lit « Retour au spawn » ; résultat classé, retour au lobby ;
- éditeur, avec un monde 1.9 enregistré, puis `deploy-test`.

Dans les consoles, aucune erreur hors de la fermeture du réseau de test : les clients sont coupés et l’API s’arrête avant le proxy.

`scripts/tests_gameplay.py` a été adapté au serveur 1.9.4 :
- commandes console en syntaxe 1.9 : `effect`, `replaceitem`, `summon Item`, et des étiquettes `scoreboard players tag` à la place des sélecteurs `nbt=` ;
- noms d’événements 1.9 : `CLAY_BRICK`, `IRON_SPADE`.

Chaque forme a été exécutée sur le serveur 1.9.4 par `smoke_legacy.py`. **Le scénario mineflayer, lui, n’a pas été lancé** : ni Node ni mineflayer ne sont installés.

Indépendamment du portage, certaines de ses assertions étaient déjà dépassées sur main :
- une pioche en fer Efficacité III, alors que le kit donne une pioche en pierre depuis `ec7e1a4` ;
- une deuxième manche, alors que les parties sont en BO1 depuis `5c579aa`.

**Non testé** :
- en jeu avec un vrai client : le ressenti du PvP et l’éclairage de la map convertie ;
- les clients 1.10 et plus récents, qui passent par ViaVersion ;
- la VM. Elle n’a pas été touchée : au premier démarrage de cette branche, l’orchestrateur convertira ses maps et gardera les originaux dans `world.modern`.

## Objets fantômes des clients 1.9.4 — 13 décembre 2026

Symptômes signalés en partie avec un client 1.9.4 :
- un objet lâché avec Q reste affiché en main alors qu’il est aussi par terre ;
- en fin de partie, les objets en main ne sont justes qu’après une reconnexion.

Cause : depuis 1.17, `ServerPlayer.drop` retire l’objet de la main puis note que le client le sait déjà (`setRemoteSlot`), sans rien lui envoyer. Le code de Paper 1.21.11 build 132 le confirme. Un client moderne retire l’objet de lui-même. Un client 1.9.4, passé par ViaBackwards 5.12.2, attend l’ordre du serveur et garde un objet fantôme.

Chaque réapparition renvoie tout l’inventaire, ce qui efface les fantômes en cours de partie. En fin de partie, `afterGame` ne fait pas réapparaître le joueur : le serveur n’envoie que les cases qu’il croit modifiées, et les fantômes restent affichés.

Correctif :
- après chaque drop réussi (priorité MONITOR), l’inventaire complet est renvoyé au tick suivant, au plus une fois par tick et par joueur ;
- le même renvoi suit l’installation des objets de fin de partie.

Vérifié : compilation Maven et 75 tests Python OK ; le jar contient le renvoi après un drop et en fin de partie.

**Non testé en jeu** : à confirmer avec un client 1.9.4, en lâchant un objet avec Q puis en finissant une partie sans se reconnecter.

## Commande /shop retirée — 13 décembre 2026

Le hub « Boutique » ne s’ouvre plus que par clic droit sur un PNJ central, avec la même condition qu’avant : être près de sa base. La commande `/shop` disparaît : déclaration, traitement, ligne du README et mention dans le message de début de partie.

Pour ses achats, le test bot de `scripts/tests_gameplay.py` passe désormais par le PNJ central de sa base. Ce test n’a pas été relancé : il faut Node, absent sous WSL.

Vérifié : compilation Maven, 75 tests Python OK. Le jar déclare 21 commandes, sans `shop`.

## TNT reprise de TNTFuncraft — 13 décembre 2026

La physique TNT du plugin TNTFuncraft (Spigot 1.8.8) est reprise, sans son allumage :
- saut dans la direction du regard quand la hitbox touche la zone de la TNT : vitesse = dégâts 1.8 ÷ 15, verticale 1,0 ;
- poussée vanilla jusqu’à 8 blocs, ajoutée à l’élan des autres joueurs ;
- exposition vanilla : les blocs protègent ;
- TNT allumée sans écart ;
- mèche de 4 s en réaction en chaîne ;
- dégâts de TNT ÷ 15, sans dégâts alliés, avec le kill pour celui qui l’a allumée ;
- dégâts de chute ÷ 5.

Les calculs sont isolés dans `TntPhysics`.

Compilation Maven hors ligne réussie. `python3 -m unittest discover -s tests` : **75 tests OK**. Parmi eux, `test_tnt_launch` vérifie :
- la grille d’exposition de 45 points, décalage vanilla compris ;
- les dégâts 1.8 à 1 bloc : 53 sans armure, 44,52 avec 4 points ;
- le saut à 1 bloc avec le kit : 3,44 à l’horizontale, 1,74 à la verticale ;
- la poussée seule à 2,5 blocs : 0,58 et 0,36 ;
- le plafond client de 3,9 par axe.

**Non testé en jeu** : les bots ne tournent pas sous WSL (pas de Node). À vérifier en partie avec des clients 1.9.4 :
- la portée réelle du saut ;
- le saut avec deux TNT ;
- la poussée d’un joueur en vol ;
- la réaction en chaîne à 4 s ;
- les dégâts et les kills attribués.

Déployé le 13 décembre 2026 :
- **en local** : réseau relancé en mode diagnostic. Lobby et partie de test 1v1 **PASS** (`rush-cbd699e7a1b1`), plugin Rush chargé sans erreur.
- **sur la VM**, après contrôle de zéro joueur et zéro partie active. Sauvegarde : `/root/rush-tnt-backup-20261213-210951.tgz`. Service actif et démarrage 1v1 **PASS** (`rush-9f7e94262fd8`). Aucune surcharge `pvp` locale. Plugin installé identique au binaire testé : SHA-256 `3b2bf1946c94ca6a991dab7aa7f84de7edb989bd37c69549b1b7bd64d76add15`.

## Drops groupés aux pieds — 9 décembre 2026

Les objets lâchés à la mort apparaissent à la position exacte des pieds, avec une vitesse initiale nulle, au lieu de la dispersion vanilla. La liste de drops vanilla est vidée pour éviter les doublons. Les trois pièces de cuir gratuites restent exclues ; la protection contre les explosions et l’expiration restent inchangées.

Compilation réussie. `python3 scripts/smoke_network.py --drops-only` : **PASS** avec deux clients 1.9.4. Six piles distinctes observées au point de mort, sans déplacement horizontal après 1,7 seconde ; récupération exacte des 3 TNT, 2 pommes dorées, 7 diamants, 1 plastron, 1 pioche et 20 blocs, sans duplication. Preuves : `.cache/network-51_wyv3s` ; rapport : `runtime/drops-report.json`.

Déployé sur la VM le 9 décembre 2026 après contrôle de zéro joueur et zéro partie active. Sauvegarde : `/root/rush-drops-backup-20261209-115420.tgz`. Service actif et démarrage 4v4 **PASS** (`rush-ad706a12bb4e`). Plugin installé identique au binaire testé : SHA-256 `3871ac1e5cae6dc8cbcafb0ef47b0da0efaa6829f0065e10e8e76ca126ab3762`.

## Corrections du 8 décembre 2026

- Lits intermédiaires détruits définitivement pour la manche, sans capture ni point de réapparition. La survie dépend exclusivement des lits des îles de départ.
- Fenêtres de commerce Minecraft natives pour les quatre métiers et leurs 16 recettes. Les ingrédients sont consommés en récupérant le résultat ; fermer la fenêtre rend les ingrédients non utilisés.
- Objets au sol protégés des explosions et toujours ramassables ; expiration normale conservée.
- Historique : la destruction d’un lit neutre ne l’attribue plus à l’équipe rose.

Compilation réussie avec `bash scripts/build.sh -o` et **69 tests unitaires réussis**. Le banc de test 1.9.4 tient compte du remplissage des ingrédients par le serveur moderne lors de la sélection d’une recette et de l’absence de confirmation de transaction des fenêtres de commerce traduites par ViaVersion. Les inventaires et les événements serveur sont vérifiés après les échanges.

`python3 scripts/smoke_network.py` : **PASS complet**, avec deux clients 1.9.4. Preuves locales : `.cache/network-wrqslf0i` ; rapport : `runtime/smoke-report.json`.

Les 16 recettes ont été échangées réellement, dont le paiement à deux monnaies. La sélection seule ne consomme rien, une ressource manquante bloque le résultat, la fermeture restitue les ingrédients et un inventaire plein bloque le retrait sans consommation. Une pelle au sol exposée à une TNT est ensuite ramassée. Un lit intermédiaire détruit reste absent, ne peut donner deux bonus et ne devient jamais un spawn. Un joueur ayant détruit un lit intermédiaire est éliminé après la perte de ses deux lits de départ, même si d’autres lits neutres restent intacts. Le reset de manche restaure les lits. Le parcours valide aussi classement, historique, partie privée, éditeur, modération et démarrage des modes 1v1/2v2/3v3/4v4.

`python3 scripts/smoke_network.py --rewards-only` : **PASS** après les corrections de lits. Aucun bonus aux deux premiers lits ; 8 TNT réellement ramassées au troisième, puis 8 au quatrième, réparties 4 + 4 aux bases. Vie plafonnée à 14 cœurs. Preuves : `.cache/network-vj6vvs60` ; rapport : `runtime/rewards-report.json`.

### Déploiement VM — 9 décembre 2026

Corrections installées dans `/opt/rush` sur `192.168.1.112`, après vérification de zéro joueur connecté et zéro partie active. Sauvegarde : `/root/rush-corrections-backup-20261209-114640.tgz`. Le plugin, le traitement de l’historique et la documentation ont été remplacés ; réglages et données persistantes conservés.

Service `rush` actif, lobby et proxy prêts. `rush deploy-test --mode 4v4` : **PASS**, instance `rush-1ca2574cc59a`. Le journal de la nouvelle partie confirme les 8 TNT configurées. SHA-256 du plugin installé, identique au binaire testé : `1c0b71acf4dfd84b3ccc5c6eabe0fb02233a33656a2ed45149b35d9d0b2b8fa0`.

Les échanges, lits et explosions ont été exercés avec les clients 1.9.4 sur le réseau isolé ; la VM a été vérifiée par son état de service et le démarrage effectif d’une nouvelle partie.

## Archives — règles du 7 décembre 2026

## Vérifications des nouvelles règles

`python3 scripts/smoke_network.py` : **PASS complet**, y compris historique, partie privée, éditeur avec sauvegarde/reprise, modération et `deploy-test` 1v1/2v2/3v3/4v4. Dossier de preuve local : `.cache/network-p2kiu51a`, rapport : `runtime/smoke-report.json`.

- **Compilation des deux plugins réussie** avec `bash scripts/build.sh -o`.
- **68 tests automatisés réussis** avec `python3 -m unittest discover -s tests -v`. Les tests HTTP utilisent un serveur local ; ils ont été exécutés hors du bac à sable réseau. Les 12 tests gameplay/maps ont aussi été revérifiés après le placement final des PNJ.
- Tests de limites : cœurs 20 → 24 → 28 → 28 points de vie ; diamants aux secondes 180, 480, 780 ; format TNT `1.45s`, indépendant de la locale ; conservation des champs du pont et de l’équipe des générateurs dans l’éditeur ; migration MDT idempotente et préservation des cartes personnalisées.
- Parcours Rush avec **deux clients 1.9.4**, réseau isolé : 20 blocs, pioche Efficacité III, cuir orange/rose sans plastron, Chute amortie III puis II, 16 offres achetées, doubles monnaies et inventaire plein, quatre spécialistes et menu central, drops des armes/plastrons, ramassage automatique, respawn à 5 s, étiquette TNT reçue et supprimée après explosion, absence de feu au briquet, Y=71 autorisé et Y=72 refusé, mort dans le vide avec vie augmentée, plafond de cœurs, ressources 1/15/60 s et premier diamant à 180 s exclusivement aux bases, reset entre manches et victoire 2–0 avec un seul résultat Elo.

Le premier essai a identifié le renommage du Smooth Sandstone 1.9.4 en `CUT_SANDSTONE` sur les versions modernes. Le second a identifié que le filtre anti-mobs annulait la création des supports d’étiquette TNT ; les ArmorStand sont désormais autorisés et le parcours vérifie la réception de leur nom côté client.

Limites : les clients automatisés valident les données et interactions, pas une capture du rendu visuel ni le ressenti des déplacements. La cadence diamant complète jusqu’à 13 minutes est vérifiée par le test déterministe ; le parcours réel vérifie le premier spawn à 3 minutes. La durabilité historique de la pioche et les marqueurs « ! » restent à confirmer. Lors de ce parcours initial, les récompenses de lits étaient encore désactivées ; leur activation ultérieure est décrite ci-dessous.


## Activation des récompenses — 8 TNT

À la demande du propriétaire, `extra_bed_rewards` contient désormais `{"TNT": 8}`. Il s’agit du total pour l’équipe, réparti entre les spawners de bronze des bases (4 + 4 sur MDT), avec repli sur le spawn initial si une carte n’a aucun spawner de bronze associé à l’équipe.

Compilation réussie et **12 tests gameplay/maps réussis**, dont la conservation du total avec 1, 2, 3 ou 10 spawners. `python3 scripts/smoke_network.py --rewards-only` : **PASS** avec deux clients 1.9.4. Aucun bonus aux deux premiers lits ; collecte réelle de 4 TNT à chaque base après le troisième, puis à nouveau après le quatrième ; total de 8 puis 16 TNT ramassées et vie plafonnée à 14 cœurs. Rapport : `runtime/rewards-report.json` ; preuves : `.cache/network-wekrgl4n`.

## Déploiement VM — 7 décembre 2026

Mise à jour installée dans `/opt/rush` sur `192.168.1.112`, après vérification de l’absence de joueurs et de parties actives. Sauvegarde avant remplacement : `/root/rush-backup-20261207-153254.tgz` (lecture root uniquement ; code, configuration et données persistantes, hors instances générées et caches). Les fichiers remplacés restent aussi dans `/root/rush-update-skY79vag/previous`.

Service `rush` actif, lobby et proxy prêts, connexion Minecraft vérifiée depuis la machine de développement sur le port 25565. Tests réels de déploiement **PASS** pour 1v1, 2v2, 3v3 et 4v4. Les journaux de chacune des quatre instances confirment 8 lits présents, **41 PNJ**, **16 offres**, le kit de 20 blocs et le plafond de 4 cœurs supplémentaires. La définition MDT existante correspondait exactement à l’ancien modèle : la migration des PNJ, générateurs et limites a été appliquée sans remplacer le monde ni les données des joueurs. Aucune surcharge locale de gameplay ou de catalogue n’était présente.

Les essais de partie avec les deux clients 1.9.4 ont été effectués sur le réseau local isolé ; sur la VM, les contrôles portent sur le service, la connexion et le démarrage effectif des quatre modes avec les nouvelles règles.

---

## Archives — 24 novembre 2026

## Environnement

macOS ARM64, OpenJDK 25.0.1, Python 3.13.9. Backend Paper 1.21.11 build 132, Velocity 3.4.0 build 563, ViaVersion/ViaBackwards 5.12.2, BungeeGuard 1.4.0. Binaires téléchargés depuis leurs éditeurs et vérifiés par SHA-256. EULA explicitement acceptée par le propriétaire du projet.

## Tests automatisés

`python3 -m unittest discover -s tests -v` : **61 tests réussis** (dont l’annulation idempotente d’une partie déjà réglée et le nettoyage des dossiers de partie sans toucher aux dossiers partagés du lobby).

- Matchmaking des trois modes, groupes conservés, remplissage exact, refus des doubles inscriptions et des groupes trop grands.
- Retrait des joueurs hors ligne, saturation de capacité, requêtes concurrentes, échec d’un processus, conservation de la file et reprise après échec du lancement.
- Invitations d’équipe et d’amitié, consentement de l’invité, restrictions du chef.
- Rôles, refus d’escalade de privilège, authentification HTTP, validation des requêtes.
- Salon privé complet et démarrage réservé au créateur ; absence de points classés.
- Résultats atomiques/idempotents, rejet des statistiques invalides, persistance et annulation des parties interrompues.

`bash scripts/build.sh` : **compilation des deux plugins réussie**. La compilation ne constitue pas à elle seule un test de jeu ; elle est complétée par les tests ci-dessous.

## Déploiements réels par commande (validation initiale du 13 novembre)

Commandes exécutées contre le réseau lancé avec `--diagnostic` :

| Commande | Instance observée | Résultat |
|---|---|---|
| `python3 -m orchestrator.cli deploy-test --mode 1v1` | `rush-337a14af5dc5` | PASS |
| `python3 -m orchestrator.cli deploy-test --mode 2v2` | `rush-5b03217c1858` | PASS |
| `python3 -m orchestrator.cli deploy-test --mode 5v5` | `rush-5ffb615a15e2` | PASS |

Chaque commande a lancé un vrai processus Paper, attendu l’initialisation de Rush, obtenu une réponse de statut Minecraft (`Paper 1.21.11`, protocole 774), puis demandé l’arrêt et la libération de l’instance. Le 1v1 a été revérifié avec la configuration finale. Le dernier contrôle de santé confirme un lobby disponible et zéro partie active ; le proxy et le lobby ont émis leurs marqueurs de disponibilité sans erreur de démarrage.

## Parcours réel avec clients 1.9.4

`python3 scripts/smoke_network.py` : **PASS**, avec deux clients Mineflayer 4.33.0 en protocole 1.9.4 sur un réseau de test séparé. Le dernier parcours complet a validé : connexion, cadence 1.8 (un coup porté pendant l’invulnérabilité est ignoré), réduction d’armure 1.8 (plastron en fer : 3,04 dégâts), commandes amis/équipes, clic dans le menu, file automatique, déploiement, transferts, attaques répétées à dégâts complets, réapparition avec lit intact, achat et refus pour ressources insuffisantes, propulsion TNT sans dégâts directs, protection du lit allié, destruction du lit adverse, élimination, attribution du classement et retour au lobby. Une seconde partie privée a ensuite été déployée, jouée jusqu’à l’abandon d’un participant et terminée sans modifier le classement.

Instances de ce parcours : `rush-944363381dae` (classée) et `rush-cc3993ada2e0` (privée). Les événements enregistrent notamment deux coups à 4 dégâts, une explosion annulée et sa propulsion, puis les résultats des parties.

Le rapport du dernier test se trouve dans `runtime/smoke-report.json` : il donne les vérifications réussies et le dossier contenant les consoles, la base de test et les événements PvP. Ce rapport n’est écrit qu’en cas de succès de tous les contrôles du script.

Les essais ont permis de corriger le descripteur Velocity sous Java 25, le transfert d’identité pour les clients antérieurs à 1.13, la détection du protocole des serveurs dynamiques, l’annulation involontaire du clic gauche sur les lits et les dégâts des TNT sans propriétaire classées comme explosions de bloc par Paper.

## Interfaces, notifications et éditeur de maps

`python3 -m unittest discover -s tests` : **40 tests réussis**, dont les notifications (invitation avec boutons, refus, arrivée et départ d’équipe, présence des amis, invitations rappelées à la connexion, salon privé, variation d’Elo), les profils du TAB, les droits sur les maps, la validation des données envoyées par l’éditeur, l’enregistrement avec relance et position conservée, l’arrêt non propre qui conserve la map précédente, la fermeture d’un éditeur inactif et l’arrêt différé des instances.

`python3 scripts/smoke_network.py` vérifie en plus, avec les clients 1.9.4 : réception des notifications cliquables, menus et boutique par catégories, notification d’Elo en fin de partie, puis création d’une map depuis `classic`, édition (générateur, PNJ), enregistrement réel du monde, réouverture de l’éditeur, sortie, activation et **partie réelle sur la map enregistrée** (lits présents des deux côtés, 9 PNJ). Les fichiers de région enregistrés sont contrôlés : tailles multiples de 4 Kio, sans `playerdata`.

Ces essais ont corrigé deux défauts réels. Le premier : copier le monde d’un serveur en marche produisait des régions tronquées et emportait les données du joueur. L’enregistrement passe maintenant par un arrêt propre. Le second : un serveur qui s’arrête expulsait ses joueurs du réseau avant que le proxy les renvoie au lobby. L’arrêt est maintenant différé de 3 secondes.

Le rendu visuel (couleurs, scoreboard, titres) n’est pas vérifiable par les bots : à contrôler en jeu avec le client 1.9.4.

## Modération

`tests/test_moderation.py` (12 tests) couvre : refus des outils pour les joueurs, bannissement refusé à la connexion et expulsion, limite des modérateurs et protection du staff, expiration des mutes, échappement du texte des joueurs, freeze et alerte de déconnexion, spectateur admis seulement sur sa partie et retiré à la fin, vanish caché aux joueurs, signalements limités, chat staff, historique, mode hors ligne avec console.

Le test de bout en bout vérifie avec les clients 1.9.4 : disparition du TAB en vanish et réapparition, freeze avec commandes bloquées puis dégel, spec d'une vraie partie (le joueur ne voit pas le spectateur), `/invsee`, retour au lobby, mute appliqué (message non diffusé), signalement reçu par le staff, menu staff, bannissement avec expulsion puis reconnexion refusée.

## Historique des parties

`tests/test_history.py` (4 tests) vérifie le fichier d'une partie classée (statut, vainqueur, statistiques, Elo avant et après), la chronologie reconstruite depuis un journal d'événements, les freezes notés dans la partie, conservés en base avec leur durée et rétablis après redémarrage, l'annulation, la partie interrompue par un redémarrage, l'exclusion des tests de déploiement et la recherche par joueur. Le test de bout en bout contrôle le fichier d'une vraie partie classée (chronologie début, mort, lit détruit, fin ; Elo ±16) et celui d'une partie observée par le staff (spectateur, freeze, dégel, auteur).

## Limites à respecter

- Ces tests utilisent une authentification offline sur un proxy de test limité à `127.0.0.1`. Le réseau normal conserve l’authentification Microsoft/Mojang ; aucune connexion avec un compte officiel réel n’a été effectuée ici.
- Les positions et certains objets des bots sont préparés par commandes console. Leur simulation de déplacement est désactivée pour éviter les positions NaN émises par Mineflayer avec cette configuration ancienne. Le PvP serveur est réellement exécuté, mais le ressenti et les trajectoires doivent être vérifiés par des humains avec le client 1.9.4.
- Les modes 2v2 et 5v5 ont été testés dans le domaine et déployés réellement. Aucune partie complète avec quatre ou dix clients simultanés ni aucun test de charge prolongé n’a été réalisé.
- La carte est générée pour l’entraînement. Les maps Funcraft originales et un cahier de règles détaillé n’ont pas été fournis. Le rendu et les règles ne doivent pas être présentés comme une reproduction exacte de Funcraft.
- Les impulsions de sprint et de Recul sont contrôlées côté serveur par les bots ; le ressenti et la distance effectivement parcourue restent à vérifier humainement.
- Les valeurs de knockback, la vitesse d’attaque, les ticks d’invulnérabilité et la propulsion TNT sont des réglages initiaux. Comparer les sensations avec des joueurs connaissant Funcraft avant le tournoi.
- La disponibilité multi-machine, le redémarrage à chaud des parties après un crash brutal du superviseur, l’anti-cheat et le matchmaking par Elo ne sont pas implémentés.

Le socle d’entraînement et ses validations automatisées sont livrés. La fidélité au Rush Funcraft et la capacité de production doivent encore être validées sur le terrain.

## Rush MDT — 25 novembre 2026

`python3 scripts/smoke_network.py` (2 clients 1.9.4, map `mdt`) : **PASS**. Vérifié en jeu : kit coloré, pose sur lit sans sneak, cadence et armure 1.8, réapparition à 5 s sur une base, 18 offres achetables (obsidienne, arc et flèches masqués par les règles par défaut), armures par emplacement, paiements atomiques, équipement conservé à la mort, ramassage d'armure, knockback de sprint 0,38, une perle par vie, 2 TNT allumées maximum par équipe (la 3e refusée), TNT alliée sans effet sur son lit, capture d'un flanc (+2 cœurs, réapparition sur l'île capturée), cadences par île (0,5/4 s, 2,5/15 s, 1,5/8 s), expiration des objets à 60 s, destruction des deux bases adverses, élimination, reset complet entre manches, BO3 gagné 2-0 avec un seul résultat classé, historique, partie privée, éditeur, modération, `deploy-test` 1v1/2v2/3v3/4v4. `python3 -m unittest discover -s tests` : 64 tests réussis.

Déployé sur la VM de test (sauvegarde préalable dans `/root/rush-backup-*.tgz`) : service actif, map `mdt` installée et seule active, `deploy-test --mode 4v4` PASS avec 8 lits trouvés, 9 marchands et 21 offres.

Limites : capture et destruction testées avec des TNT posées par commande puis allumées par un client ; aucune partie MDT complète à 8 joueurs humains. Les prix de la boutique sont une proposition à valider en jeu. Les règles se règlent dans `config/gameplay.json`, pas encore depuis un salon privé.
