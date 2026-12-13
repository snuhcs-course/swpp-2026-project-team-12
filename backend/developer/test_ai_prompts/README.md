# AI prompt tests

From the repository root, run both suites with mocked model calls.

```sh
python -m pytest backend/developer/test_ai_prompts
```

- [Feed descriptions](test_feed_description.py) check caption and author metadata,
  photo order, text-only posts, missing credentials and incomplete responses.
- [Daily digests](test_digest_input.py) check grouping by author ID, photo assignment
  across posts and the order and completeness of the returned summaries.
  The digest includes at most eight photos from the first eight posts.

These tests check request structure and response handling. For output quality,
use the [AI testbed](../../../testbed/README.md). See [AI integration](../../integrations/ai/README.md)
for the production flows.
