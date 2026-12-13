# TalkDock Web

Django serves the browser interface and API from the same address. The web
and Android clients share accounts, family rooms and posts. The browser
loads HTML, CSS and JavaScript directly, with no frontend build step.

## Run locally

If the [Django server](../README.md#run-locally) is already running, open
[TalkDock](http://127.0.0.1:8000/). Otherwise, use the launcher below from
the repository root with Python 3.12 and a virtual environment.

1. Run `python -m pip install -r web/requirements.txt`.
2. For a new setup, copy [.env.example](../.env.example) to `.env`.
   Set `OPENAI_API_KEY` and `NEO4J_PASSWORD` before startup because the server
   initializes its search workers immediately. Start Neo4j and check its URI
   and username. Set `ELEVENLABS_API_KEY` for speech features.
3. Run `python web/run.py` and open [http://127.0.0.1:8000/](http://127.0.0.1:8000/).

The [launcher](run.py) applies migrations before starting the development
server. Use `--port 8001` to change ports or `--skip-migrate` if the database
is already up to date.

To connect from another device on the same network, add the host computer’s
LAN IP to `DJANGO_ALLOWED_HOSTS` and run `python web/run.py --host 0.0.0.0`.
Open the server’s LAN address on port 8000. Microphone access requires
browser permission and either HTTPS or a local address such as `localhost`.

## Deployment and maintenance

The [service launcher](../deploy/run-service.sh) runs Waitress on
`127.0.0.1:8002` by default. The [Nginx configuration](../deploy/nginx/nginx.conf)
listens on `127.0.0.1:8080` and forwards requests to that address.
Use `deploy/nginx/` as the Nginx prefix so relative paths resolve correctly.

During a restart, create `deploy/nginx/maintenance.flag` to return HTTP 503
with a maintenance page for browsers and JSON for API clients. Edit
[maintenance-message.txt](../deploy/maintenance-message.txt) for a custom
notice. Once `http://127.0.0.1:8002/api/test_reply/` returns `{"status":"ok"}`,
remove the flag. Nginx picks up both changes without a reload.

## Tests

From the repository root, run the Django integration tests and the JavaScript
module tests. [CI](../.github/workflows/ci.yml) uses Node.js 22.

```sh
python -m pytest web/test_web.py
node --test web/test_*.mjs
```

See [backend tests](../backend/developer/DEV_README.md) for offline settings
and [assistant checks](developer/floating-assistant.md) for browser interactions.
