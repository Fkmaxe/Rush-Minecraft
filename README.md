# Rush Training

Réseau Minecraft Java pour entraîner les joueurs d’un tournoi : lobby, parties Rush déployées à la demande, matchmaking Rush MDT 1v1/2v2/3v3/4v4/5v5, équipes, amis, parties privées et classements persistants.

**Client de référence : Java 1.9.4, comme Funcraft V2.** Le moteur est Paper 1.9.4 (build 775, sous Java 8) : un client 1.9.4 joue sans traduction, avec le PvP et la physique d’origine. Velocity transfère l’identité par BungeeGuard, et ViaVersion y laisse entrer les clients plus récents. Le combat est personnalisé, sans cooldown d’attaque. Ce projet n’utilise ni le code ni les cartes originales de Funcraft : les valeurs PvP et l’arène sont une première base à calibrer en jeu.

## Installation sur une VM Linux

Ubuntu 22.04+/Debian 12+ ou Fedora/RHEL, avec systemd. Sur la machine de développement :

```sh
bash scripts/package.sh                      # → dist/rush-server/ et dist/rush-server.tar.gz
scp dist/rush-server.tar.gz user@vm:~
```

Sur la VM :

```sh
tar xzf rush-server.tar.gz && cd rush-server
sudo ./install.sh                            # demande l’acceptation de l’EULA ; --accept-eula en non interactif
```

Depuis un clone du dépôt, lancer directement `deploy/install.sh` en root (`sudo` n’est pas requis si l’on est déjà root) : le script installe alors un JDK et compile les plugins sur la VM. Après un `git pull`, le relancer pour mettre à jour.

**Deuxième réseau sur la même VM**, par exemple pour essayer une autre version sans toucher à `/opt/rush` :
1. écrire d’autres ports dans `<dossier>/runtime/settings.json` avant l’installation, par exemple `{"proxy_port": 25594, "lobby_port": 25595, "api_port": 8794, "first_match_port": 25700, "max_instances": 2}` ;
2. lancer `./install.sh --accept-eula --dir /opt/rush-194 --user rush194 --name rush194`.

Le service systemd et la commande prennent ce nom (`rush194 status`), et le pare-feu ouvre le `proxy_port` configuré. `max_instances` limite les parties de ce réseau, qui partage la RAM avec le premier.

Le script installe Java 21 pour Velocity et la compilation (dépôt Temurin si la distribution ne le fournit pas), Python et curl ; les serveurs de jeu tournent sous un JRE Temurin 8 épinglé, téléchargé dans `artifacts/jre8` (Linux x86_64 ; ailleurs, `java_legacy` doit désigner un Java 8). Il crée l’utilisateur système `rush`, copie le réseau dans `/opt/rush`, télécharge les serveurs vérifiés par SHA-256, génère les clés, règle `max_instances` selon la RAM, ouvre 25565/TCP si ufw ou firewalld est actif, installe et démarre le service systemd, puis attend que le lobby réponde. Relancer `sudo ./install.sh` avec une nouvelle archive met à jour le code et redémarre le service sans toucher à `runtime/` (base, clés, réglages locaux). Options : `--dir`, `--user`, `--no-service`, `--no-start`.

**Secours si l’authentification Microsoft/Mojang est en panne :** `rush auth offline && rush restart` accepte les comptes non vérifiés, et `rush auth online && rush restart` revient à la normale. En mode hors ligne, n’importe qui peut prendre n’importe quel pseudo. Pour limiter les dégâts, toutes les parties sont non classées (le classement n’est pas touché), l’administration en jeu est désactivée (utiliser la CLI), et le MOTD affiche « HORS LIGNE ». Les comptes hors ligne ont d’autres UUID : leurs amis et équipes ne sont pas ceux des comptes officiels. Revenir en ligne dès que possible.

Administration ensuite avec `rush status`, `rush role <pseudo> admin`, `rush deploy-test --mode 4v4`, `rush logs`, `rush stop|start|restart`.

## Démarrage en développement

Prérequis : Linux x86_64 (ailleurs, régler `java_legacy` sur un Java 8), Java 21+ pour Velocity et Maven, Python 3.11+, `curl`, `tar`. Maven est téléchargé localement si absent. `scripts/build.sh` télécharge d’abord Paper 1.9.4 et le JRE 8 épinglés, puis fabrique le jar serveur patché (`.cache/legacy/patched_1.9.4.jar`, lui aussi épinglé) contre lequel le plugin est compilé en Java 8. Prévoir environ 8 Go de RAM et 4 vCPU pour le lobby, le proxy (512 Mo) et quatre parties à 1 Go de heap chacune (`max_instances`, `memory_mb`), plus le système et la mémoire native ; ajuster au serveur cible après mesure.

```sh
bash scripts/build.sh
python3 scripts/download.py
# À exécuter uniquement après avoir accepté https://www.minecraft.net/eula
python3 -m orchestrator.cli init --accept-eula
python3 -m orchestrator.cli start --diagnostic
```

Connexion Minecraft : `localhost:25565` sur la machine locale, ou l’adresse de l’hôte pour les autres joueurs. Le proxy authentifie les comptes Minecraft Java officiels. Seul le port **25565/TCP** doit être exposé. Les instances et l’API écoutent uniquement sur `127.0.0.1`.

L’EULA a été acceptée pour les essais dans cet espace de travail ; ce choix reste dans `runtime/settings.json`, ignoré par Git. Les clés sont générées par `init` et ne sont pas versionnées.

```sh
python3 -m orchestrator.cli status
python3 -m orchestrator.cli role VotrePseudo admin  # après une première connexion
python3 -m orchestrator.cli stop
```

`start` tourne au premier plan. Sur un serveur permanent, utiliser un gestionnaire de services ; un exemple systemd est fourni dans `docs/rush.service`. L’arrêt termine les processus enfants. Le réseau démarre proprement à nouveau ; les parties interrompues sont annulées sans attribuer de points.

## Fonctionnement

```mermaid
flowchart LR
  C[Clients Java 1.9.4] --> V[Velocity :25565\nViaVersion pour les clients récents]
  V --> L[Lobby Paper]
  V --> G[Instances Rush Paper]
  V <--> A[Orchestrateur Python\nAPI privée]
  L <--> A
  G --> A
  A --> DB[(SQLite)]
  A --> P[Superviseur de processus]
  P --> G
```

Un processus Paper et un monde isolé par partie. Le superviseur limite le nombre d’instances, attend le signal de disponibilité du plugin, réserve les ports jusqu’à l’arrêt effectif et annule les parties dont le processus échoue. Le proxy enregistre les nouveaux serveurs et transfère automatiquement les participants. À la fin, les joueurs reviennent au lobby.

Le matchmaking forme deux équipes de taille exacte en conservant les groupes. Un groupe trop grand est refusé. Les joueurs déconnectés sont retirés des files. La file reste en attente si la capacité est atteinte. Les joueurs solo peuvent compléter une équipe. Il s’agit d’un matchmaking par mode et composition, **sans recherche par Elo**.

## Commandes et menus

`/rush` ou la boussole ouvre le menu : profil (Elo, rang, V/D, K/D), files 1v1/2v2/3v3/4v4/5v5 avec le nombre de joueurs en attente, équipe, amis, classements, parties privées, et maps pour les administrateurs. `/team`, `/friend` et `/private` sans argument ouvrent directement leur menu. Les menus ont un cadre, des icônes, des têtes de joueurs et indiquent l’action de chaque clic (gauche, droit, Maj).

**Interface en jeu.** Au lobby, le TAB affiche le grade (ADMIN, MODO), le pseudo et l’Elo de chaque joueur, avec en-tête et pied de page (joueurs en ligne, parties, file, ton Elo et ton rang). Un scoreboard personnel affiche grade, Elo, rang, victoires/défaites, K/D, équipe et file, et une barre d’action indique le temps de recherche. En partie, le scoreboard montre carte, temps, lits et joueurs en vie par équipe, mort subite et fin. Le TAB est coloré par équipe, avec les kills, les éliminés barrés et ses propres statistiques en pied de page. Des titres et des sons marquent le compte à rebours, le départ, les lits détruits, la mort, la réapparition, l’élimination et la victoire. Le chat affiche le grade et l’Elo au lobby, l’équipe en partie.

**Notifications.** Le proxy les livre partout, au lobby comme en partie : invitations d’équipe, d’ami et de salon avec boutons cliquables **[Accepter] [Refuser] [Rejoindre]**, invitations en attente rappelées à la connexion, amis qui se connectent ou se déconnectent, arrivées et départs dans l’équipe ou le salon, salon complet avec bouton **[Démarrer]**, partie trouvée (mode, carte, coéquipiers), résultat avec variation d’Elo et partie annulée avec sa raison. Ajouter en ami quelqu’un qui t’a déjà demandé accepte directement.

| Commande | Usage |
|---|---|
| `/rush 1v1`, `/rush 2v2`, `/rush 3v3`, `/rush 4v4` | Inscription du joueur ou de l’équipe, par le chef |
| `/rush entrainement` | Entraînement aux sauts TNT, seul ou avec toute son équipe (chef), non classé ; aussi l’icône TNT du menu |
| `/rush leave` | Quitter la file/le salon ou abandonner une partie |
| `/rush status` | Rôle, équipe et état du réseau |
| `/team invite <pseudo>` | Invitation persistante, 5 membres maximum |
| `/team accept <pseudo>`, `/team deny <pseudo>` | Accepter ou refuser l’invitation du chef |
| `/team list`, `/team leave`, `/team kick <pseudo>` | Gérer l’équipe ; le départ du chef la dissout |
| `/friend add <pseudo>`, `/friend accept <pseudo>`, `/friend deny <pseudo>` | Demande d’amitié avec acceptation ou refus explicite |
| `/friend list`, `/friend remove <pseudo>` | Amis, demandes et présence |
| `/private create <mode>` | Créer un salon privé non classé |
| `/private join <code>`, `/private list` | Rejoindre et voir les camps |
| `/private invite <pseudo>` | Envoyer un bouton « Rejoindre » à un joueur connecté |
| `/private start` | Démarrer un salon complet, par son créateur |
| `/leaderboard [global\|1v1\|2v2\|3v3\|4v4]` | Top 10 par Elo puis victoires |
| `/rush admin` | Voir les parties actives, modérateur ou administrateur |
| `/rush admin abort <id>` | Annuler sans résultat, modérateur ou administrateur |
| `/rush admin role <pseudo> <rôle>` | Changer un rôle, administrateur uniquement |
| `/map` (ou menu → Maps) | Liste des maps : éditer, activer/désactiver, supprimer — administrateur |
| `/map create <nom> [classic\|vide\|<map>]` | Créer une map (inactive) depuis un modèle ou une copie |
| `/map edit <nom>` | Ouvrir l’éditeur de la map |
| `/map enable\|disable <nom>`, `/map modes <nom> 1v1,2v2` | Mettre en rotation, choisir les modes |
| `/map delete <nom>` | Supprimer, après confirmation par bouton (classic est protégée) |

Rôles centralisés : `player`, `moderator`, `admin`. L’attribution initiale se fait avec la CLI locale. Les comptes doivent s’être connectés au moins une fois pour être ciblés. Les permissions sont contrôlées côté API, avec les UUID authentifiés du proxy ; elles ne reposent pas sur une valeur envoyée par le client Minecraft.

### Modération (modérateurs et administrateurs)

`/staff` (ou le bouton Staff du menu) ouvre le menu de modération : vanish, parties en cours (regarder, annuler), joueurs connectés avec leurs actions, signalements et chat staff.

| Commande | Usage |
|---|---|
| `/spec <pseudo\|id>` | Rejoindre la partie en spectateur, vanish automatique ; `/rush leave` pour revenir |
| `/vanish` | Invisible des joueurs (monde et TAB) ; le staff se voit entre lui. Le chat public est bloqué en vanish |
| `/freeze <pseudo>` | Geler / dégeler : ni déplacement, ni combat, ni construction, ni commande, invulnérable. Une déconnexion pendant un freeze alerte le staff (bouton « Bannir 7 j ») |
| `/invsee <pseudo>`, `/goto <pseudo>` | Inventaire en lecture seule (armure, vie, ping) et téléportation, sur le même serveur (en spec pendant une partie) |
| `/warn <pseudo> <raison>` | Avertissement affiché au joueur et enregistré |
| `/mute <pseudo> <30m\|2h\|7d\|perm> [raison]`, `/unmute` | Silence sur tous les serveurs |
| `/kick <pseudo> [raison]` | Expulsion du réseau |
| `/ban <pseudo> <durée\|perm> [raison]`, `/unban` | Bannissement vérifié par le proxy à la connexion ; un modérateur est limité à 7 jours |
| `/history <pseudo>` | Historique des sanctions (date, durée, auteur, raison, actif ou levé) |
| `/sc <message>` | Chat privé du staff |
| `/report <pseudo> <raison>` | Pour tous : alerte le staff connecté avec boutons [Spec] [Freeze] [Historique] (1 par minute) |

Seul un administrateur peut sanctionner un membre du staff. Les sanctions et signalements sont en base (`sanctions`, `reports`) et dans `runtime/events.jsonl`. Le texte saisi par les joueurs ne peut pas injecter de mise en forme ni de boutons. En mode hors ligne, les outils en jeu sont désactivés et la console reste disponible : `rush mod ban <pseudo> 7d triche`, `rush mod unban|kick|mute|unmute|warn|history <pseudo> …`.

### Anti-triche

Il agit en deux temps et ne sanctionne jamais seul : un ban reste une décision du staff.

**1. Refus silencieux de l’impossible.** Une pose, une casse ou un allumage de TNT est annulé sans message quand aucun client n’aurait pu le faire :
- bloc à plus de **5 blocs** des yeux (`block_reach`) : un client vanilla atteint 4,5 blocs, la marge couvre la latence ;
- bloc caché derrière un bloc opaque ;
- pose contre une face d’un bloc plein tournée à l’opposé du joueur, par exemple sous un bloc vu d’en haut.

Pour ne jamais refuser un joueur légitime, le contrôle essaie :
- sa position actuelle et celles des 3 derniers ticks ;
- les hauteurs d’yeux debout, accroupi (1.9 à 1.13, puis 1.14 et plus) et à la nage ;
- toute la surface de la face visée.

Un bloc qui vient de changer (posé, cassé, explosé, tombé ou remis en place) n’arrête aucune ligne de vue pendant 2 s : le client ne l’affiche peut-être pas encore. Le serveur renvoie au client le bloc refusé, sans laisser de bloc fantôme. CraftBukkit 1.9.4 ignore déjà, sans aucun événement, une pose dont le coin du bloc est à plus de 6 blocs des yeux.

**2. Mesures et alertes au staff.** Le reste est mesuré pendant la partie :

| Contrôle | Alerte quand… |
|---|---|
| `blocks` | 3 poses ou casses refusées en 30 s |
| `knockback` (anti-KB) | au moins 6 coups reçus en l’air ont été jugés, et les deux tiers des 10 derniers montrent moins de 60 % du recul (`knockback_share`). Seuls comptent les coups encaissés sans sol, toile, eau ni échelle pendant tout le recul : au sol, sauter ou avancer en annule légitimement l’essentiel |
| `reach` | 3 coups sur les 15 derniers portés à plus de 3,3 blocs (`hit_reach`), des yeux à la hitbox, en tenant compte du ping de l’attaquant |
| `noswing` | 3 coups sur les 15 derniers sans mouvement du bras |
| `cps` | au moins 30 clics dans le vide par seconde (`cps_alert`, 0 pour couper) pendant 2 s |
| `aim` (pont assisté) | à partir de 10 blocs posés, 40 % des 20 derniers posés sans regarder la face visée |
| `fly` | 2 s en l’air sans tomber, en se déplaçant, sans saut TNT, coup reçu, téléportation ni échelle |

Une alerte s’affiche au staff connecté comme un `/report` signé « Anti-triche », avec les boutons [Spec] [Freeze] [Historique]. Elle est enregistrée dans `reports` et dans les notes du joueur (`alerte_anticheat`), au plus une fois par minute pour un même joueur et un même contrôle. Le joueur ne voit rien, et l’entraînement TNT n’envoie aucune alerte. Le plugin de partie transmet l’alerte à l’API (`POST /cheat`, avec le jeton de l’instance), y compris en mode hors ligne.

Coût pour le serveur :
- une tâche par tick enregistre la position de chaque joueur ;
- les lignes de vue ne sont tracées qu’au moment d’un clic, une ou deux pour un clic légitime ;
- le travail par joueur est plafonné à 40 000 cases examinées, rechargées de 2 000 par tick. Au-delà, une rafale de clics impossibles est refusée sans calcul ;
- le test de coût (`tests/java/CheatRulesCheck.java`, 20 000 contrôles dans un monde plein à 30 %) mesure 19 µs en moyenne.

Le journal de la partie (`runtime/servers/<id>/plugins/Rush/events-*.jsonl`) reçoit `cheat_refused` et `cheat_alert`. En fin de partie s’y ajoutent :
- `anticheat_summary`, un par joueur : refus, portée maximale, part du recul encaissé, CPS, visée et vols ;
- `anticheat_cost` : temps CPU total et pire appel.

Avec `--diagnostic`, `knockback_judged` détaille aussi chaque recul. `python3 scripts/analyze_logs.py runtime` cumule ces chiffres par joueur. Ils servent à régler les seuils du bloc `anticheat` de `config/settings.json` : `enabled`, `alerts`, `block_reach`, `hit_reach`, `knockback_share`, `cps_alert`.

Limites :
- ni la vitesse de déplacement ni le timer ne sont contrôlés ;
- un clic papillon ou un drag click peut dépasser 30 CPS sans triche : ce n’est qu’une alerte, et le seuil est réglable ;
- les seuils sont provisoires, à confirmer sur de vraies parties.

### Historique des parties

Chaque partie a son fichier JSON lisible dans `runtime/history/<année-mois>/<id>.json` : mode, carte, classée ou non, statut (`en_cours`, `terminee`, `annulee` avec sa raison), début, fin, durée, vainqueur, et pour chaque joueur kills, morts, lits et **Elo avant, après et variation**. Le fichier contient aussi la `chronologie` (début, morts avec le tueur, chute dans le vide et élimination, lits détruits, abandons, mort subite, fin), relevée dans le journal du serveur de jeu à son arrêt. La section `moderation` liste, avec heure et auteur, les actions du staff pendant la partie : spectateurs, **freeze et dégel**, avertissements, mutes, kicks, bans et déconnexions pendant un freeze.

```sh
rush games                      # 20 dernières parties
rush games --player Pseudo      # parties d’un joueur
rush game rush-69ba9218cb62     # fichier complet
```

Une partie coupée par un redémarrage du réseau est marquée `annulee` (`redemarrage_superviseur`). Les tests de déploiement (`deploy-test`) ne sont pas enregistrés. Chaque fichier fait quelques Ko : à inclure dans les sauvegardes et à purger selon la durée de conservation choisie.

Les freezes sont aussi conservés en base avec leur durée (`/history <pseudo>` affiche par exemple « freeze (4 min) » ou « en cours »), et un freeze en cours est rétabli après un redémarrage du réseau.

### Éditeur de maps

`/map edit <nom>` ouvre une instance dédiée, et l’admin y est transféré en créatif. La map y est construite librement. L’étoile du Nether (ou `/map` dans l’éditeur) ouvre le menu d’édition :

- **Lits = îles** : chaque lit définit une île. Regarder un lit puis cliquer « Île », « Spawn orange » ou « Spawn rose » (poser un lit propose aussi ces boutons dans le chat). Une île normale est destructible par les deux équipes. Un spawn prend la position de l’admin comme départ et réapparition de l’équipe ; il n’y a qu’un spawn par équipe, l’ancien redevient une île. Téléportation vers chaque spawn.
- **PNJ boutique** (blocs, armes, armures, équipement, marchand) : à sa position et son orientation, ouverts aux deux équipes. Un clic droit sur un PNJ le sélectionne (surbrillance), puis on peut le déplacer, le supprimer ou changer sa boutique.
- **Île modèle** : **Configurer l’île modèle** (`/map ile`) copie l’île où se trouve l’admin (sinon le spawn orange), blocs et PNJ, dans un monde à part, hors de la map. On y place les PNJ, puis **Appliquer à toutes les îles** (`/map ile appliquer`) les copie sur chaque île de la map, tournés selon l’orientation de son lit, en remplaçant ceux qui s’y trouvaient, et ramène l’admin sur la map. **Revenir sans appliquer** (`/map ile retour`) abandonne. Les blocs posés dans l’île modèle ne sont jamais enregistrés. Un PNJ appartient à l’île du lit le plus proche à moins de 24 blocs ; le mid et les ponts ne sont pas touchés.
- **Générateurs** : un seul type de générateur, posé au-dessus de chaque ender chest (`/map gen enderchests`, aussi lancé après l’île modèle). Il produit bronze, fer et or ; sur une île de spawn, il produit aussi le diamant et reçoit les bonus liés aux lits. Déclarer les lits avant la détection. Ajout manuel (`/map gen`) et suppression du plus proche restent possibles. Les générateurs typés des anciennes cartes (bronze, fer, or, diamant) sont fusionnés au chargement en un générateur par île.
- **Limites** : bordure (taille et centre), hauteur de construction minimale et maximale, hauteur du vide.

Des repères flottants montrent spawns, lits et générateurs, et le scoreboard indique ce qui manque. Rien n’est conservé sans **Enregistrer**. L’éditeur s’arrête alors proprement, l’orchestrateur copie le monde (blocs, entités) une fois tous les fichiers fermés, puis rouvre l’éditeur à l’endroit où l’admin se trouvait (quelques secondes). **Quitter** propose d’enregistrer ou d’abandonner les modifications. Un éditeur sans son admin pendant 10 minutes est fermé sans enregistrer.

Une map ne peut être activée que si elle a ses deux lits de spawn (un seul par équipe) et au moins un générateur. Les parties tirent au hasard une map active pour leur mode, sinon la map intégrée `classic`. Les maps sont dans `runtime/maps/<nom>/` (`map.json` + `world/`), à inclure dans les sauvegardes. Les données des joueurs (inventaire, position) ne sont jamais copiées dans une map. L’édition est désactivée en mode hors ligne.

Les mondes sont au format Minecraft 1.9. Au démarrage, l’orchestrateur convertit une fois les mondes enregistrés par l’ancienne version Paper 1.21 et garde l’original dans `runtime/maps/<nom>/world.modern`. Il calcule aussi la hauteur et l’éclairage, comme Minecraft 1.9. Si un bloc n’a pas d’équivalent connu, la map est désactivée et le journal le nomme : il faut alors compléter la table de `orchestrator/convert_map.py`. Conversion à la main : `python3 -m orchestrator.convert_map <monde> <nouveau dossier>` ; `--stats <monde>` compte les blocs.

Les salons privés placent les participants alternativement orange/rose selon l’ordre d’arrivée. Ils expirent après 30 minutes ou au départ de leur créateur. Une équipe ne peut pas être modifiée pendant une inscription ou une partie.

## Règles livrées (Rush MDT)

La référence complète est dans [docs/rush-rules.md](docs/rush-rules.md), mise à jour avec la liste du 7 décembre et les corrections du 8 décembre 2026.

- **Kit** : 20 grès lisses, pioche pierre Efficacité II, casque/pantalon/bottes cuir orange ou rose. Chute amortie III au premier spawn de la manche, II ensuite. Pioche : 25 utilisations provisoires, à confirmer.
- **Mort** : dans le vide au plus tard à Y=0 (environ 4 s de chute) ; tout tombe sauf les trois pièces de cuir gratuites, éparpillé sur 3×3 blocs. Attente de 5 secondes sur son lit, invisible et immobile, puis réapparition avec le kit, sans conservation de l’équipement acheté. Les objets au sol résistent aux explosions.
- **TNT et feu** : saut TNT repris du plugin TNTFuncraft (dans la direction du regard, plus fort près de la TNT, sans bloc entre les deux et avec peu d’armure), poussée vanilla jusqu’à 8 blocs ajoutée à l’élan, dégâts de TNT ÷15 sans dégâts alliés, mèche de 4 s en réaction en chaîne, TNT allumée sans écart. Compte à rebours flottant au format `1.45s`, briquet réservé à l’allumage des TNT, feu désactivé.
- **Lits** : +2 cœurs permanents par lit pour l’équipe, plafonnés à +4 (14 cœurs au total). À partir du troisième lit, chaque lit intermédiaire détruit offre 8 TNT au total à l’équipe, déposées sur le générateur de son île de spawn.
- **Boutiques** : Le Bâtisseur, Le Terroriste, Le Tavernier et L’Armurier ; 17 offres reprenant les prix de référence. Menu de choix commun aux marchands centraux, puis commerce Minecraft natif ; accès direct aux échanges chez les quatre spécialistes latéraux. Les ressources sont déposées dans les cases d’entrée et consommées en récupérant le résultat. Les plastrons vendus sont en cuir.
- **Générateurs** : un seul type, bronze 1 s, fer 15 s, or 60 s ; diamant à 3:00 puis toutes les 5 minutes, uniquement sur les îles de spawn.
- **Construction** : hauteur du pont +9 blocs ; Y=72 sur MDT. Grès lisse, pierre de l’End et barrières en chêne noir de la carte cassables, restaurés à chaque manche.
- **Format conservé** : 1v1/2v2/3v3/4v4/5v5, 9 îles, 8 lits (2 spawns, 6 îles), une seule manche par partie (`best_of: 1`, 3 ou 5 possibles). Lits détruits définitivement pour la manche, survie et respawn uniquement grâce au lit de spawn de l’équipe, remise à zéro entre manches et un résultat Elo par série.
- **Autres réglages conservés** : TNT sans limite d’allumage, dégâts de chute ÷5, pas de dégâts alliés. Faim active en partie (steaks chez Le Tavernier), désactivée au lobby. Combat sans cooldown moderne, knockback configurable. Mort subite à 50 minutes, fin à 60 minutes.

Les durabilités non précisées et les offres marquées « ! » sont distinguées des règles confirmées dans le document de référence. Les tests et leurs limites sont consignés dans [docs/validation.md](docs/validation.md).

## Configuration et diagnostics

Modifier `config/settings.json` pour les valeurs partagées ; `runtime/settings.json` permet des surcharges locales. Les réglages PvP sont indépendants pour chaque mode : `attack_speed`, `hurt_ticks`, knockback horizontal/vertical, bonus de sprint `knockback_sprint_horizontal`/`knockback_sprint_vertical`, saut TNT (vitesse verticale `tnt_vertical`, diviseur des dégâts 1.8 `tnt_jump_divisor`, zone `tnt_jump_reach`). Une surcharge de `pvp` dans `runtime/settings.json` remplace le bloc entier : y recopier toutes les clés. La boutique est dans `config/shop.json`, les délais et règles dans `config/gameplay.json` (dont `tnt_damage_divisor`, `fall_damage_divisor` et `chain_tnt_fuse_seconds`). **Redémarrer le réseau après modification.** Aucun rechargement à chaud ne change les règles d’une partie en cours.

L’API utilise le port 8787 par défaut. Dans l’espace de travail où le projet a été développé, ce port était occupé : la surcharge locale utilise **18787**.

```sh
python3 -m orchestrator.cli start --diagnostic
python3 scripts/analyze_logs.py runtime
```

Les événements de cycle de vie sont toujours enregistrés. `--diagnostic` ajoute les coups, dégâts, achats, équipements, générateurs, expirations, poses de blocs, interactions de lit, `tnt_launch` et des mesures TPS : UUID, dégâts, distance, ping, vecteur de propulsion et durée d’invulnérabilité. Les fichiers JSONL tournent par tranches de 10 Mo, avec cinq générations.

| Fichier | Contenu |
|---|---|
| `runtime/events.jsonl` | Files, déploiements, disponibilités, résultats, permissions et erreurs API |
| `runtime/servers/<id>/plugins/Rush/events-*.jsonl` | Partie et diagnostic PvP |
| `runtime/servers/<id>/console.log` | Console Paper |
| `runtime/proxy/console.log` | Connexions et transferts |
| `runtime/rush.sqlite3` | Amis, équipes, rôles, résultats et classements |

Sauvegarder SQLite avec son API de sauvegarde ou arrêter le réseau avant de copier la base. À l’arrêt d’une partie, son dossier est réduit à `console.log`, `logs/` et `plugins/Rush/events-*.jsonl` (quelques dizaines de Ko) : le monde, les jars et `instance.json` (qui contient le jeton API) sont supprimés. Purger ces journaux selon la durée de conservation choisie, par exemple `find runtime/servers -maxdepth 1 -name 'rush-*' -mtime +14 -exec rm -rf {} +`. Les fichiers contiennent des UUID et pseudos ; limiter leur accès et choisir une durée de conservation.

## Performances

Chaque partie est un processus Paper isolé. Les instances réutilisent par lien symbolique le jar serveur que paperclip a patché au premier démarrage du lobby, ne chargent ni Nether ni End, ne sauvegardent pas leur monde et laissent la compression réseau au proxy. Les JVM utilisent G1 avec les réglages d’Aikar et `-Xms` égal à `-Xmx`. La capacité dépend de `max_instances` × `memory_mb` : aucun test de charge n’a été réalisé.

## Tests

```sh
python3 -m unittest discover -s tests -v
bash scripts/build.sh
# Réseau démarré dans un autre terminal :
python3 -m orchestrator.cli deploy-test --mode 1v1
python3 -m orchestrator.cli deploy-test --mode 2v2
python3 -m orchestrator.cli deploy-test --mode 4v4
# Partie complète avec deux clients 1.9.4 minimaux écrits en Python (sans Node) :
python3 scripts/smoke_legacy.py
python3 scripts/smoke_legacy.py /chemin/vers/une/map/1.21   # vérifie aussi sa conversion
# Partie complète avec deux clients automatisés 1.9.4 :
npm install --prefix .cache/bots mineflayer@4.33.0 --no-audit --no-fund
python3 scripts/smoke_network.py
```

`smoke_legacy.py` monte le même type de réseau isolé sous `.cache/network-legacy-*`. Il parcourt :
- le menu et la file ;
- le déploiement et le transfert ;
- un coup avec son recul, puis la propulsion TNT ;
- un achat chez un marchand 1.9, qui ne donne pas d’expérience ;
- les commandes console 1.9 de `tests_gameplay.py` ;
- le rayon de fusion des objets au sol : deux tas à 2 blocs d’écart, comme deux générateurs, restent séparés ;
- l’anti-triche, en deux temps :
  - acceptés : une pose légitime et un pont de 10 blocs ;
  - refusés : une pose hors de portée, une pose sur une face cachée, une pose et une casse à travers un mur ;
  - alertes reçues par un modérateur : anti-KB (comparé à un recul suivi normalement), portée, coups sans bras, CPS, pont sans viser et vol ;
  - en fin de partie : aucun autre refus (TNT allumée au lit, blocs posés, coups) et coût des contrôles ;
- la réapparition, un lit détruit à la TNT et la fin de partie, où les deux joueurs tiennent le lit « Retour au spawn », même celui tué par le dernier coup ;
- l’éditeur, avec un monde 1.9 enregistré, puis `deploy-test`.

Il sort avec le code 1 si une étape échoue.

`deploy-test` démarre un vrai processus, attend le plugin, interroge le protocole Minecraft et arrête l’instance. `smoke_network.py` utilise un réseau distinct sous `.cache/network-*`, une base séparée et un proxy offline **limité à localhost**. Il ne désactive pas l’authentification du réseau normal. Les bots vérifient les commandes sociales, l’interface, le matchmaking, le transfert, des attaques répétées, la boutique, la TNT, les lits, la réapparition, une élimination, le classement, le retour au lobby et une partie privée sans points. Les téléportations et ressources de préparation sont exécutées par la console de test. La simulation de déplacement de Mineflayer est désactivée car elle produit des coordonnées non finies avec ce client ancien : ces tests ne valident donc pas le ressenti des déplacements, la trajectoire réelle du knockback ni le TNT fly côté client.

Voir `docs/validation.md` pour les essais réellement effectués et leurs limites. Le ressenti Funcraft, les maps finales et un test de charge sur la machine d’hébergement restent des validations de terrain.

## Références

- [Archive du forum Funcraft recommandant 1.9.4](https://funcraft.nixuge.me/forum/threads/un-probleme-avec-mon-launcher-help.74738/).
- [Compatibilité et transfert d’identité Velocity](https://docs.papermc.io/velocity/player-information-forwarding/).
- [Installation officielle BungeeGuard](https://github.com/lucko/BungeeGuard/blob/master/INSTALLATION.md).
- [Documentation ViaVersion](https://viaversion.atlassian.net/wiki/spaces/VIAVERSION/pages/54100023/).

Les binaires amont sont épinglés dans `config/artifacts.lock.json` et vérifiés par SHA-256. Les dépendances API Maven utilisent les versions SNAPSHOT propres aux projets Paper/Velocity ; le cache local fige les artefacts résolus pour ces builds.
