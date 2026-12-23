**English** | [Français](fr/reverse-proxy.md)

# Behind a reverse proxy

This page publishes Hulotask at `https://apps.example.com/hulotask/`, behind an Apache or Nginx server that runs in its own Docker Compose project. It requires version 0.3.0 or later.

| Use | Command |
|---|---|
| Local, http://localhost:4200 | `docker compose up -d` |
| Behind a proxy | `docker compose -f compose.yaml -f compose.proxy.yaml up -d` |

## 1. Start Hulotask on the proxy's network

`compose.proxy.yaml` completes `compose.yaml`: it connects the console to a Docker network shared with the proxy, under the name `hulotask-front`. Create the network once, unless it already exists:

```bash
docker network create proxy
docker compose -f compose.yaml -f compose.proxy.yaml up -d
```

If the network has another name, set it as `HULOTASK_PROXY_NETWORK` in `.env`.

To avoid repeating the `-f` options, set `COMPOSE_FILE=compose.yaml,compose.proxy.yaml` and `COMPOSE_PATH_SEPARATOR=,` in `.env`; `docker compose up -d` is then enough.

## 2. Connect the proxy to the same network

In the proxy's own Compose file (here with a service named `apache`):

```yaml
services:
  apache:
    networks: [default, proxy]

networks:
  proxy:
    external: true
```

Inside the proxy container, `localhost` is that container: Hulotask is reached at `http://hulotask-front:8080`, not `localhost:4200`.

## 3. Configure the proxy

### Apache

In the HTTPS virtual host, with the modules `proxy`, `proxy_http`, `headers` and `alias`:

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

- Keep the trailing slashes, and the `/api/stream` line (live updates) before the general one.
- Keep `ProxyPassReverseCookiePath` inside `<Location>`: elsewhere it would also change the cookies of other applications.
- `X-Forwarded-Proto` tells Hulotask that the browser uses HTTPS, so that the session cookie is marked `Secure`.

### Nginx

In the HTTPS `server` block:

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

- Keep the trailing slashes: they remove `/hulotask` before the request reaches Hulotask.
- `client_max_body_size` allows plugin jars to be uploaded from the console.
- Nginx looks up `hulotask-front` when it starts: start Hulotask first, and run `nginx -s reload` after recreating its containers.

### Another path

To use another path, replace `/hulotask` everywhere. Hulotask itself has no path to configure.

## Single sign-on

With [single sign-on](sso.md), set the public addresses in `.env` and register the first one with the provider:

```
HULOTASK_OIDC_REDIRECT_URI=https://apps.example.com/hulotask/api/auth/sso/callback
HULOTASK_OIDC_POST_LOGIN_URL=/hulotask/
```
