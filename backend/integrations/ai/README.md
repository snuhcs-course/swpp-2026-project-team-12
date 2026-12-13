# AI and family history

[provider.py](provider.py) builds feature inputs. The [search workers](../ai_workers/searching_workers.py)
bind retrieval to the family room selected by the server.

| Feature | Input and retrieval | Model group |
| --- | --- | --- |
| Post summary | Caption, ordered photos, author and viewer relationship | `SUMMARY_AI` |
| Memory description | Caption, author, time and ordered photos for indexing | `SUMMARY_AI` |
| Daily digest | Posts grouped by author, with up to eight photos from the first eight posts | `SUMMARY_AI` |
| Follow-up question | Caption, saved description, dialogue and relevant family history | `ANSWER_AI` |
| Family history | Retrieve family records before answering | `ANSWER_AI` |
| Voice reply correction | Decide whether to search, then correct the transcript | `QUERY_AI` and `STT_AI` |

## Post API

Send a bearer token and the room ID in `X-Family-Room`.
The [post views](../../apps/posts/views.py) load the post and check membership.

- `GET /api/posts/<id>/message/` generates or reuses the viewer's summary.
  A change to the prompt or summary model settings invalidates a ready summary.
  Use `POST` on the same endpoint to retry a failed request.
- `POST /api/posts/<id>/questions/` returns `{"text": "..."}`. Send a question
  of up to 1,000 characters and optionally up to 10 prior messages, each with
  a `user` or `assistant` role and up to 1,000 characters of text.

```json
{
  "question": "그 화분은 누구 거야?",
  "prior_dialogue": [
    {"role": "user", "text": "창가에 뭐가 있어?"},
    {"role": "assistant", "text": "작은 화분이 있어요."}
  ]
}
```

The client supplies dialogue for each request. Follow-up questions use the
saved post description for visual details. The [QA flow](post_flow.py) sends
no original photos, so details may be missing until indexing completes.
Family history searches exclude the current post when answering a follow-up.

## Configuration and indexing

Set `OPENAI_API_KEY` and the Neo4j connection settings before starting Django.
See [.env.example](../../../.env.example) for model, service tier and reasoning
effort overrides. `GRAPHITI_SEARCH_WORKERS` controls the search pool size.

By default, the server starts a construction worker for each room. The worker
caches the [generated description](feed_description.py) in `Post.description`
before writing a text episode to Neo4j through Graphiti. A failed graph write
can reuse that description on retry.

To index one room manually, set `GRAPHITI_AUTO_CONSTRUCTION=0` and restart
the server first. From the repository root, replace `12` with the room ID.

```sh
python backend/manage.py run_construction_worker --family-id 12 --once
```

For offline checks, see [backend tests](../../developer/DEV_README.md)
and [prompt tests](../../developer/test_ai_prompts/README.md).
