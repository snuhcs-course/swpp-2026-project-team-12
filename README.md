<p align="center">
  <img src="client/app/src/main/res/drawable-nodpi/todak_logo.png" width="112" alt="토닥">
</p>

<h1 align="center">TalkDock (토닥)</h1>

<p align="center">
  Seoul National University · SWPP 2026 · Team 12
</p>

<p align="center">
  <a href="./T12_demo_video.mp4"><strong>Watch the demo</strong></a> &nbsp;·&nbsp;
  <a href="https://github.com/snuhcs-course/swpp-2026-project-team-12/wiki"><strong>Project Wiki</strong></a> &nbsp;·&nbsp;
  <a href="https://m.onestore.co.kr/v2/ko-kr/app/0001013271"><strong>ONEStore</strong></a>
</p>

## Making everyday connection easier

Family daily updates can be difficult to follow when small text, unfamiliar expressions, or typing become barriers. TalkDock helps older adults understand family stories and respond in their own words.

<img src="docs/assets/teaser.png" width="100%" alt="A grandmother finds the slang in a family message confusing. TalkDock explains the post aloud and lets her reply by voice.">

TalkDock uses AI to explain posts in the context of family relationships.
Families can share photos and text, answer a daily question, or ask about a
shared memory.

## Answering questions with less context

**Motivation.** Apps that rely on paid AI APIs face an extra hurdle to profitability.
Every request adds token costs that revenue must cover on top of other operating
expenses. To keep TalkDock affordable to run as family histories grow, we reduced
the tokens needed per question without sacrificing accuracy.

**Temporally evolving knowledge graph.** TalkDock searches the family’s knowledge graph for facts and posts relevant to
each question. Compared with sending every past post to the model, this improved
accuracy on both tasks and used **78–92% fewer tokens per question**.

Each row compares **Full History → TalkDock**. Full History includes every past
post in the prompt. Token counts cover model generation and exclude embeddings.

| Task | Accuracy | Tokens per question | Average response time |
| --- | ---: | ---: | ---: |
| Family memories (270 trials) | 97.8% → **99.6%** | 32,111 → **2,480** | 1.67 → 2.22 s (+0.55 s) |
| Questions about a post (100 trials) | 79% → **85%** | 21,948 → **4,783** | 2.25 → 1.47 s (−0.78 s) |

## Run locally

Use Python 3.12 (the version used in CI) and a running Neo4j instance.
From the repository root, install the dependencies in a virtual environment.

```sh
python -m pip install -r backend/requirements.txt
```

For a new setup, copy [.env.example](.env.example) to `.env` in the repository
root. Environment variables take precedence over the file.

| Setting | Purpose |
| --- | --- |
| `OPENAI_API_KEY`, `NEO4J_PASSWORD` | Required when the server initializes its search workers |
| `NEO4J_URI`, `NEO4J_USER` | Default to `bolt://localhost:7687` and `neo4j` |
| `ELEVENLABS_API_KEY` | Speech playback and transcription |
| `PUBLIC_ORIGIN` | Leave empty for local use. Set an HTTPS origin for the public Android build. |

```sh
python backend/manage.py migrate
python backend/manage.py runserver 127.0.0.1:8000
```

Open [the web app](http://127.0.0.1:8000/) or connect the [Android app](client/README.md).
Create an account and a family room. A second family member can join with the
invitation code and room password, then select their place in the family tree.

## Services

Django serves the web app and the [HTTP API](backend/configs/urls.py).
The server starts the search pool and, by default, a background worker for
each family room to index posts in Neo4j. See [AI and family history](backend/integrations/ai/README.md).

Run each additional service in its own terminal from the repository root.

| Service | Command |
| --- | --- |
| Scheduled daily summaries | `python backend/manage.py run_digest_scheduler` |
| Android notifications | `python backend/manage.py run_push_worker` |
| Local telemetry dashboard | `python backend/manage.py run_telemetry_dashboard --port 8765` |
| Standby replication status | `python backend/manage.py run_replication_worker --status` |

For notifications, configure [Firebase on Android](client/README.md#firebase)
and give the push worker Application Default Credentials for the same project.
Keep service account keys outside the repository.

For server deployment, see the [service launcher](deploy/run-service.sh),
[systemd unit](deploy/systemd/talkdock@.service.example) and [Nginx configuration](deploy/nginx/nginx.conf).

## Testing

- [Backend and web integration tests](backend/developer/DEV_README.md) cover the Django API and web assets.
- [Android tests](client/README.md#tests) cover JVM logic and device interactions.
- [AI prompt tests](backend/developer/test_ai_prompts/README.md) check model inputs and output validation offline.
- [AI testbed](testbed/README.md) contains datasets, evaluation scripts and recorded experiments.
- [CI workflow](.github/workflows/ci.yml) lists the full set of checks and build artifacts.

## AI collaboration

AI generated nearly all project code. The team specified feature requirements,
module boundaries and refactoring tasks, then reviewed the generated code.
See the [project Wiki](https://github.com/snuhcs-course/swpp-2026-project-team-12/wiki)
for the AI Collaboration Report and other project documentation.
