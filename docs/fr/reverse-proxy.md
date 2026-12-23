[English](../reverse-proxy.md) | **Français**

# Derrière un reverse proxy

Cette page publie Hulotask sur `https://apps.example.com/hulotask/`, derrière un serveur Apache ou Nginx qui tourne dans son propre projet Docker Compose. Il faut la version 0.3.0 ou une version plus récente.

| Utilisation | Commande |
|---|---|
| En local, http://localhost:4200 | `docker compose up -d` |
| Derrière un proxy | `docker compose -f compose.yaml -f compose.proxy.yaml up -d` |

## 1. Démarrer Hulotask sur le réseau du proxy

`compose.proxy.yaml` complète `compose.yaml` : il relie la console à un réseau Docker partagé avec le proxy, sous le nom `hulotask-front`. Créer ce réseau une seule fois, sauf s'il existe déjà :

```bash
docker network create proxy
docker compose -f compose.yaml -f compose.proxy.yaml up -d
```

Si le réseau porte un autre nom, l'indiquer dans `HULOTASK_PROXY_NETWORK` de `.env`.

Pour ne pas répéter les options `-f`, mettre `COMPOSE_FILE=compose.yaml,compose.proxy.yaml` et `COMPOSE_PATH_SEPARATOR=,` dans `.env` ; `docker compose up -d` suffit alors.

## 2. Relier le proxy au même réseau

Dans le fichier Compose du proxy (ici avec un service nommé `apache`) :

```yaml
services:
  apache:
    networks: [default, proxy]

networks:
  proxy:
    external: true
```

Dans le conteneur du proxy, `localhost` désigne ce conteneur : Hulotask est joignable sur `http://hulotask-front:8080`, pas sur `localhost:4200`.

## 3. Configurer le proxy

### Apache

Dans l'hôte virtuel HTTPS, avec les modules `proxy`, `proxy_http`, `headers` et `alias` :

```apache
    RedirectMatch "^/hulotask$" "/hulotask/"
    ProxyPass "/hulotask/api/stream" "http://hulotask-front:8080/api/stream" flushpackets=on timeout=3600
    ProxyPass "/hulotask/" "http://hulotask-front:8080/"
    <Location "/hulotask/">
        ProxyPassReverse "http://hulotask-front:8080/"
        ProxyPassReverseCookiePath "/api" "/hulotask/api"
        RequestHeader set X-Forwarded-Proto "https"
    </Location>
```

- Garder les barres obliques finales, et la ligne `/api/stream` (suivi en direct) avant la ligne générale.
- Garder `ProxyPassReverseCookiePath` dans `<Location>` : ailleurs, elle modifierait aussi les cookies des autres applications.
- `X-Forwarded-Proto` indique à Hulotask que le navigateur utilise HTTPS, pour que le cookie de session soit marqué `Secure`.

### Nginx

Dans le bloc `server` HTTPS :

```nginx
    location = /hulotask { return 301 /hulotask/; }

    location /hulotask/api/stream {
        proxy_pass http://hulotask-front:8080/api/stream;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_buffering off;
        proxy_read_timeout 1h;
    }

    location /hulotask/ {
        proxy_pass http://hulotask-front:8080/;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_cookie_path /api /hulotask/api;
        client_max_body_size 51m;
    }
```

- Garder les barres obliques finales : elles retirent `/hulotask` avant que la requête arrive à Hulotask.
- `client_max_body_size` permet d'envoyer des jars de plugins depuis la console.
- Nginx cherche `hulotask-front` à son démarrage : démarrer Hulotask d'abord, et lancer `nginx -s reload` après avoir recréé ses conteneurs.

### Autre chemin

Pour utiliser un autre chemin, remplacer `/hulotask` partout. Hulotask lui-même n'a aucun chemin à configurer.

## Connexion SSO

Avec la [connexion SSO](sso.md), indiquer les adresses publiques dans `.env` et déclarer la première chez le fournisseur :

```
HULOTASK_OIDC_REDIRECT_URI=https://apps.example.com/hulotask/api/auth/sso/callback
HULOTASK_OIDC_POST_LOGIN_URL=/hulotask/
```
