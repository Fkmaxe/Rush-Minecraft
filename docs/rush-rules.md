# Règles Rush

Référence fournie par le propriétaire le **7 décembre 2026**, corrigée les **8 et 9 décembre 2026** (lits, commerces, résistance du stuff aux explosions et drops groupés aux pieds), appliquée au profil du projet. Les valeurs provisoires sont indiquées ci-dessous. Cette liste remplace les anciens catalogues d’entraînement ; elle ne prétend pas confirmer les détails historiques encore inconnus.

Le « Smooth Sandstone » du client 1.9.4 est le matériau moderne `CUT_SANDSTONE` (grès taillé), renommé lors de la 1.13 : [historique du bloc](https://minecraft.wiki/w/Cut_Sandstone). Le kit, le shop et son icône utilisent ce matériau pour préserver le bloc d’origine.

## Départ, mort et construction

- À chaque apparition : **20 smooth sandstone (grès lisses)**, une **pioche en pierre Efficacité II** (comme la Pioche II), un casque, un pantalon et des bottes en cuir à la couleur de l’équipe. Aucun plastron ni épée gratuits.
- Bottes : **Chute amortie III au premier spawn**, puis **Chute amortie II** aux réapparitions. Si une partie se joue en plusieurs manches (`best_of` 3 ou 5), le premier spawn est réinitialisé à chaque manche.
- Pioche de départ : **25 utilisations** ; réglage `starter_pickaxe_uses`.
- Mort dans le vide au plus tard à **Y=0** (environ 4 secondes de chute depuis les îles), même avec des cœurs supplémentaires. La hauteur de vide d’une carte ne s’applique que si elle est plus basse.
- Tout l’équipement tombe à la mort, y compris armes, pioches et plastron, sauf les trois pièces de cuir gratuites. Rien d’acheté n’est automatiquement rendu au respawn. Les objets sont **éparpillés sur le carré de 3×3 blocs autour de l’endroit de la mort**, sans projection aléatoire. Les objets au sol **résistent aux explosions**, y compris le stuff tombé à la mort et les ressources des spawners. Ils restent ramassables ; leur expiration normale à 60 secondes et leur perte dans le vide restent actives.
- Réapparition après **5 secondes**, si l’équipe possède encore son **lit de spawn**. Les autres lits ne permettent jamais de réapparaître. Pendant l’attente, le joueur est déjà sur son lit, **invisible pour tous** (sans effet d’invisibilité), immobile et intouchable ; il n’est pas spectateur. Un joueur éliminé, lui, devient spectateur.
- Équipes : **orange** et **rose** (cuir, lits, noms, TAB, scoreboard, menus et notifications).
- Hauteur de construction : **Y du bloc du pont de base + 9**, inclus (+8 jusqu’au 13 décembre 2026). La carte MDT utilise `bridge_y: 63`, donc Y=72 maximum. L’éditeur permet `/map pont <y>` ; sans argument, il prend le bloc sous les pieds. Une ancienne carte sans `bridge_y` conserve sa limite explicite.
- **Pas de pont direct entre les deux spawns voisins** (depuis le 15 décembre 2026). Quand les îles de spawn sont voisines, comme sur MDT où elles se font face dans le coin nord-ouest, une bande interdite à la pose de 24 blocs de large part du centre de la carte, passe entre les deux lits de spawn et va jusqu’à la bordure. Elle commence à 22 blocs du centre : le mid reste constructible. Pour aller d’un spawn à l’autre, il faut donc passer par le mid ou faire le tour par les autres îles. Les spawns opposés de part et d’autre du mid n’ont pas de bande.
- **Portée de construction** (depuis le 20 décembre 2026) : une pose, une casse ou un allumage de TNT n’est accepté que si le bloc est à 5 blocs au plus des yeux et visible. Pour une pose contre un bloc plein, la face doit aussi être tournée vers le joueur. Sinon, l’action est annulée sans message. Un client normal atteint 4,5 blocs et ne vise que ce qu’il voit : il ne remarque rien. Les alertes envoyées au staff sont décrites dans le README, section « Anti-triche ».

## TNT, feu et lits

Une TNT allumée porte une étiquette qui la suit, affichant le temps restant avec deux décimales, par exemple **`1.45s`**. Ce sont des centièmes de seconde ; la précision effective suit les ticks Minecraft (0,05 s). Le compte à rebours suit la mèche réelle, y compris pour une TNT amorcée par une autre explosion. L’étiquette disparaît avec la TNT.

**Saut TNT, repris du plugin TNTFuncraft** (depuis le 13 décembre 2026). Un joueur assez près de la TNT, c’est-à-dire dont la hitbox touche celle de la TNT élargie de 1,5 bloc (`tnt_jump_reach`, environ 2,3 blocs entre les centres), est projeté **dans la direction où il regarde**, inclinaison comprise. Sa vitesse horizontale vaut les dégâts qu’aurait faits l’explosion en 1.8, divisés par 15 (`tnt_jump_divisor`) ; sa vitesse verticale est fixe (`tnt_vertical: 1.0`). Ces dégâts 1.8 baissent avec la distance, avec les blocs entre la TNT et le joueur, et avec l’armure (4 % par point, enchantements non comptés). Regarder vers le bas fait donc monter sans avancer. La distance de chute repart de zéro au décollage. Toute TNT fait sauter, y compris celle d’un adversaire.

Chaque joueur à 8 blocs ou moins reçoit aussi la poussée vanilla, du centre de l’explosion vers ses yeux, plus faible avec la distance et derrière des blocs. Elle s’ajoute au saut ; hors de la zone de saut, elle s’ajoute à l’élan du joueur, qui garde sa trajectoire s’il est en vol. Avec le kit (4 points d’armure), dos à la TNT à 1 bloc, le calcul donne 3,44 de vitesse horizontale et 1,74 de vitesse verticale, soit environ 37 blocs de portée pour 16 de haut selon la simulation ; à 2,5 blocs, hors de la zone, il ne reste que la poussée (environ 4 blocs).

**Dégâts de TNT** : les dégâts d’explosion vanilla sont divisés par 15 (`tnt_damage_divisor`) avant l’armure. Sa propre TNT blesse, celle d’un coéquipier non. Un joueur tué par la TNT d’un adversaire, ou qui tombe dans le vide dans les 10 secondes, compte comme un kill pour celui qui l’a allumée.

**Mèche** : une TNT allumée tombe droit, sans l’écart aléatoire vanilla. Une TNT amorcée par une autre explosion reçoit une mèche complète de 4 secondes (`chain_tnt_fuse_seconds`, 0 pour la mèche vanilla de 0,5 à 1,45 s) et reste attribuée à celui qui a allumé la première.

**Chutes** : les dégâts de chute sont divisés par 5 (`fall_damage_divisor`) avant l’armure et Chute amortie, qui ne les réduisent donc qu’une fois.

Le feu est désactivé : le briquet sert à allumer les TNT, sans poser de feu. La combustion et les dégâts de feu/lave sont désactivés.

**Un lit détruit reste détruit jusqu’à la fin de la manche**, qu’il soit de départ ou intermédiaire. Il ne change jamais de propriétaire. Chaque équipe n’a **qu’un lit de spawn** ; c’est le seul qui permet de réapparaître et qui compte pour sa survie : une fois perdu, ses joueurs encore vivants continuent, mais leur prochaine mort les élimine. Les autres îles (6 sur MDT) ont un lit normal.

Chaque lit détruit donne **2 cœurs permanents supplémentaires à l’équipe**, jusqu’à **4 cœurs supplémentaires maximum** : 10 → 12 → 14 cœurs. Ils persistent à travers les morts, puis sont remis à zéro à la manche suivante. Les réglages utilisent les points de vie : `heart_bonus: 4`, `heart_bonus_cap: 8`.

À partir du troisième lit détruit par l’équipe, chaque nouveau lit intermédiaire détruit offre **8 TNT au total à l’équipe**, en plus du plafond de cœurs déjà atteint. Réglage actif : `extra_bed_rewards: {"TNT": 8}`. Les TNT apparaissent sur le ou les générateurs de son île de spawn (partagées entre eux s’il y en a plusieurs). Si l’île de spawn n’a aucun générateur, les 8 TNT apparaissent au spawn initial de l’équipe.

Le message affiché est :

> BOOM ! Lit intermédiaire détruit par XXXX ! Objets supplémentaires au spawn de l’équipe

La récompense se déclenche à chaque lit intermédiaire éligible, sans ajouter de cœurs au-delà des 4 cœurs supplémentaires. Le compteur repart de zéro à chaque manche.

### Entraînement TNT

Mode à part, lancé depuis le lobby (icône TNT du menu ou `/rush entrainement`), depuis le 15 décembre 2026. Le joueur, ou toute son équipe si c’est le chef qui le lance, se retrouve seul sur une carte de jeu choisie comme pour un 1v1, dans l’équipe orange.

- Même physique de saut et même armure de cuir que dans une vraie partie, mêmes limites de construction et même bande interdite entre les spawns.
- TNT et grès lisse remis à 64 chaque seconde, briquet et pioche incassables.
- Aucun dégât, ni TNT, ni chute, ni coup. Pas de faim, pas de PNJ ni de générateurs, et les lits ne cassent pas.
- Chaque saut est mesuré du décollage à l’atterrissage : distance horizontale, hauteur gagnée, durée, et nombre de TNT si d’autres l’ont relancé en vol. Le meilleur saut de chacun s’affiche dans le scoreboard.
- Tomber à plus de 5 blocs sous le bas de la zone constructible ramène au dernier décollage. La plume y ramène aussi à tout moment. L’horloge remet la carte à zéro : blocs posés retirés, blocs cassés remis, TNT allumées supprimées.
- Rien n’est classé ni enregistré dans l’historique. La session se ferme quand plus personne n’y est, ou au bout de `time_limit_seconds` (1 h).

## PNJ et boutiques

Tous les PNJ centraux de l’île ouvrent le même premier inventaire au clic droit : choix entre les quatre marchands. Les quatre PNJ latéraux ouvrent directement leur **fenêtre de commerce Minecraft**. Après le menu de choix des PNJ centraux, chaque catégorie ouvre cette même fenêtre de commerce.

Le joueur choisit une recette, dépose les ressources dans les une ou deux cases d’entrée, puis récupère l’objet dans la case de résultat. Ouvrir la fenêtre ou sélectionner une recette ne retire aucune monnaie. Les ingrédients sont consommés uniquement lors de la récupération du résultat ; fermer le commerce restitue les ingrédients inutilisés. Les prix sont fixes et les recettes ne s’épuisent pas.

| Emplacement, depuis le spawn en regardant vers le lit / le centre | Marchand |
|---|---|
| Droite, loin | L’Armurier |
| Droite, proche | Le Bâtisseur |
| Gauche, proche | Le Terroriste |
| Gauche, loin | Le Tavernier |

La carte MDT fournit ces quatre spécialistes sur chacune des huit îles avec lit, en plus de leur marchand central. Le mid conserve son marchand commun. Tous les PNJ sont ouverts aux deux équipes, y compris ceux des bases (changement du 12 décembre 2026).

**Bronze = brique ; argent / fer = lingot de fer ; or = lingot d’or ; diamant = diamant.** Les prix « + » exigent les deux monnaies ; les prix « ou » sont deux achats distincts.

### Le Bâtisseur — icône grès lisse

| Article | Caractéristiques | Prix |
|---|---|---|
| Grès lisse | 4 blocs | 1 bronze |
| Pierre de l’End | 1 bloc | 4 bronze |
| Pioche III | Fer, Efficacité III | 1 or |
| Pioche II — signalée « ! » | Pierre, Efficacité II | 3 fer |
| Pioche I — signalée « ! » | Pierre, Efficacité I | 1 fer |

Les deux offres signalées « ! » sont incluses selon les valeurs fournies ; le sens de ce marqueur reste à confirmer.

### Le Terroriste — icône épée en fer enchantée

| Article | Caractéristiques | Prix |
|---|---|---|
| Épée III | Fer, Tranchant II, Recul I | 7 fer |
| Épée II | Fer, Tranchant II | 3 fer |
| Épée I | Fer, Tranchant I | 1 fer |
| Épée IV | Diamant, Tranchant II, Recul I | 1 diamant + 5 fer |
| TNT | 1 bloc | 1 diamant **ou** 3 fer |
| Briquet | 14 utilisations | 1 or |

### Le Tavernier — icône pomme dorée

| Article | Quantité | Prix |
|---|---|---|
| Pomme dorée | 1 | 1 fer |
| Steak | 2 | 4 bronze |

### L’Armurier — icône plastron en fer

L’icône est en fer, mais **les trois plastrons vendus sont en cuir**, teintés à la couleur de l’équipe.

| Article | Caractéristiques | Prix |
|---|---|---|
| Armure I | Plastron en cuir | 2 bronze |
| Armure II | Plastron en cuir, Protection I | 2 fer |
| Armure III | Plastron en cuir, Protection II | 1 or |

Le catalogue contient **17 offres**, dont les deux prix de TNT. Chez les marchands, on remplit les cases d’échange à la main, par Maj + clic ou avec les touches 1 à 9 (échange avec la barre rapide), et la mise reste en place quand on change d’offre. **Tous les objets portent un nom** : le kit de départ (« Casque de départ », « Pioche de départ »…), les objets achetés (« Épée II », « Armure I »…) et, avec un nom unique par type, les ressources (Bronze, Fer, Or, Diamant), les blocs (Grès lisse, Pierre de l’End, TNT) et la nourriture. Un même objet a le même nom qu’il vienne de la boutique, du kit, d’un générateur ou d’un bloc cassé, donc les piles se regroupent. Un plastron obtenu par échange est remis comme objet : il peut être équipé normalement, conservé ou échangé à nouveau. Une armure ramassée va dans l’inventaire : **le joueur l’équipe lui-même**. Le commerce natif contrôle les deux ingrédients et la place pour récupérer le résultat, sans achat instantané au clic sur une icône. Choisir un échange **ne remplit pas les cases** : le joueur y met les ressources à la main ou par **Maj + clic** depuis son inventaire. Le Tavernier propose la nourriture en premier. Les outils, armes et plastrons achetés restent incassables selon le réglage antérieur du projet ; leur durabilité n’a pas été précisée dans la nouvelle liste. La pioche gratuite et le briquet ont, eux, une durabilité limitée.

## Générateurs

| Ressource | Cadence | Premier spawn / emplacement |
|---|---|---|
| Bronze | 1 seconde | Après 1 seconde |
| Argent / fer | 15 secondes | Après 15 secondes |
| Or | 1 minute | Après 1 minute |
| Diamant | 5 minutes | Premier à 3 minutes, uniquement sur les îles de spawn |

Interprétation retenue pour le diamant : **3:00, 8:00, 13:00…** depuis le début de la manche. Les compteurs repartent de zéro entre les manches. Il n’existe qu’**un seul type de générateur** (depuis le 12 décembre 2026) : chacun produit bronze, fer et or à ces cadences. Ceux des îles de spawn produisent en plus le diamant et reçoivent les bonus liés aux lits. Sur MDT (2 îles de spawn, 6 îles normales et le mid), chaque île et le mid ont donc bronze, fer et or ; seules les 2 îles de spawn ont le diamant. Les cartes enregistrées avec deux lits de spawn pour une même équipe sont corrigées au chargement : seul celui le plus proche du départ reste un spawn.

L’éditeur place un générateur au-dessus de chaque ender chest. Un générateur appartient à l’île du lit le plus proche, à moins de 24 blocs ; il est « de spawn » si ce lit est un lit de spawn. Les générateurs typés des anciennes cartes (dont `maps/mdt/map.json`) sont fusionnés au chargement : un seul par île, à l’emplacement du bronze, et un par groupe hors des îles. Les cadences par générateur n’existent plus : seules celles de `generator_seconds` comptent.

## Réglages du projet conservés

Les éléments suivants existaient déjà et ne sont pas redéfinis par la liste fournie :

- **Fin de partie** : le résultat est enregistré tout de suite, puis tout le monde reste sur la carte pendant `post_game_seconds` (3 minutes) : survie avec vol, sans PvP ni blocs, inventaire vidé et un lit « Retour au spawn » dans la barre (clic droit = lobby). Un admin a en plus « Renvoyer tout le monde au lobby » et « Rematch » (mêmes équipes, nouvelle partie dès qu’une place se libère). Ensuite, retour au lobby pour tous.
- **Éditeur à plusieurs** : un admin qui ouvre une map déjà en cours d’édition rejoint l’éditeur ouvert (il arrive à côté de l’admin présent et suit l’éditeur quand il est enregistré puis rouvert).
- **Départ** : pendant l’attente et le compte à rebours, les joueurs sont immobilisés comme pendant la réapparition (ils peuvent regarder autour d’eux).
- MDT 1v1/2v2/3v3/4v4/5v5 (groupes de 5 maximum), carte à 9 îles et 8 lits. **Une seule manche par partie** (`best_of: 1`, depuis le 13 décembre 2026) : aucune notion de manche n’apparaît alors (ni numéro, ni score, ni « BO1 »). 3 ou 5 restent possibles.
- TNT adverse nécessaire pour détruire un lit ; lit allié protégé. Les lits intermédiaires sont détruits définitivement pour la manche et n’ouvrent aucun point de réapparition. Seul le lit de spawn de l’équipe, tant qu’il est actif, permet de réapparaître.
- Aucune limite de TNT allumées en même temps (`max_tnt_per_team: 0`), mèche vanilla de 4 secondes. Saut TNT, dégâts de TNT ÷15 et de chute ÷5 repris de TNTFuncraft : voir « TNT, feu et lits ».
- Les blocs posés par les joueurs se cassent, ainsi que le grès lisse (`SMOOTH_SANDSTONE`, `CUT_SANDSTONE`) , la pierre de l’End et les barrières en chêne noir (`DARK_OAK_FENCE`) de la carte ; la TNT casse les blocs posés et ces barrières ; ces blocs de la carte sont remis en place à la manche suivante. Aucun bloc ne peut être posé sur les deux blocs juste au-dessus d’un lit de spawn ; autour, rien n’est interdit.
- Pas de dégâts alliés, combat sans cooldown moderne ; coefficients PvP dans `config/settings.json`.
- Les parties se jouent toujours de nuit (heure fixe 18000, minuit), sans cycle jour/nuit ni météo. Le lobby et l’éditeur restent de jour.
- Faim active pendant la partie pour les joueurs en jeu (jauge pleine à chaque apparition) ; désactivée au lobby, dans l’éditeur et pour les spectateurs. Le Tavernier vend des steaks.
- Drops supprimés après 60 secondes ; plafond de 64 ressources proches par matériau.
- Mort subite à 50 minutes, fin à 60 minutes ; Elo attribué une seule fois par série.

## Configuration et mise à jour

- [`config/gameplay.json`](../config/gameplay.json) : kit, délais, cœurs, générateurs et récompenses de lits.
- [`config/shop.json`](../config/shop.json) : catalogue et prix.
- [`maps/mdt/map.json`](../maps/mdt/map.json) : PNJ, positions, appartenance et périodes des générateurs, hauteur du pont.
- `runtime/settings.json` : les surcharges locales restent prioritaires.

Recompiler puis redémarrer le réseau pour appliquer les changements aux nouvelles parties. Une partie en cours garde ses règles. L’ancienne définition MDT livrée est migrée uniquement si elle correspond exactement à `maps/mdt/previous-map.json`, hors activation et modes : le monde et les choix de rotation sont conservés. Une carte personnalisée n’est jamais remplacée. Les identifiants historiques de lits contenant `rouge` ou `bleu` restent stables ; ils ne déterminent plus la couleur affichée. Les anciennes commandes d’éditeur `rouge` / `bleu` restent des alias.

## Points à confirmer

1. Durabilité de la pioche de départ : 25 utilisations (confirmée le 13 décembre 2026).
2. Sens des « ! » devant les pioches I et II (offres présentes pour l’instant).
3. Confirmer l’interprétation du diamant (premier à 3:00, puis toutes les 5 minutes) et du premier spawn Chute amortie III à chaque manche.
