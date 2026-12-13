# Backend and web tests

Run commands from the repository root with [backend dependencies](../requirements.txt)
installed. The root [pytest configuration](../../pytest.ini) collects `test_codes/`,
`test_ai_prompts/` and `web/test_web.py`. The [AI testbed](../../testbed/README.md)
runs separately.

## Offline checks

Use the same environment as [CI](../../.github/workflows/ci.yml) in a Bash shell.
Empty API keys keep live provider tests from using credentials in `.env`.

```bash
export MOCK_AI_TESTS=1 LIVE_GRAPHITI_TESTS=0
export OPENAI_API_KEY="" ELEVENLABS_API_KEY=""
python backend/manage.py makemigrations --check --dry-run
python -m pytest --cov --cov-report=term
```

For a focused run, pass a file or directory to pytest in the same shell.

```bash
python -m pytest backend/developer/test_codes/test_post_qa.py
python -m pytest backend/developer/test_ai_prompts
python -m pytest web/test_web.py
```

The proxy integration checks use Nginx. CI also runs the dashboard browser
check separately with Playwright and Chromium.

```bash
python -m pip install playwright
python -m playwright install chromium
python backend/developer/check_telemetry_browser.py
```

## Live checks

Use a separate shell with test credentials. Some post and voice tests call
OpenAI or ElevenLabs when keys are present. `MOCK_AI_TESTS=1` alone does
not disable live speech calls.

Set `LIVE_GRAPHITI_TESTS=1` to run the local graph checks in
[test_searching.py](test_codes/test_searching.py). The questions come from
[samples](samples/graph_history_questions.json). Generated reports go to
`backend/developer/test_media/`, which Git ignores.
