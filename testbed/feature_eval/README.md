# AI 기능별 평가

[평가 준비 pipeline](../pipeline/README.md)이 만든 데이터셋 test DB로 AI 기능 5개를 평가합니다. 가족 기록 검색(family history)은 [memoryqa_scaling](../memoryqa_scaling/README.md)에서 평가하므로 여기서는 다루지 않습니다. 데이터셋을 새로 만들지 않고, 같은 게시물·작성 시각·가족 관계표·기억 label을 각 기능의 입력과 정답 근거로 씁니다.

| 기능 | 묶음 | case | 규칙 기반 채점 | LLM judge |
|---|---|---|---|---|
| `description` | 검색 없음 | test DB의 게시물마다 1개 | 정답 사실 포함률, 금지어, 3~5문장 | 지어낸 내용, 캡션 충실도, 사진 세부 정보, 사진과 원문 구분 |
| `summary` | 검색 없음 | 게시물 × 작성자가 아닌 가족 | 숫자·이름 보존, 관계 호칭, 앱 관계 계산과 manifest 일치, 존댓말, 문장 수(참고용) | 사실 추가 여부, 호칭, 말투 |
| `digest` | 검색 없음 | 게시 날짜마다 1개 | 사실 포함률, 작성자별 한 문단, 1~3문장, 다른 날 캡션 복사 | 누락, 정확성, 다른 게시글·날짜 혼합, 압축 |
| `post_qa` | 판단 → 검색 → 답변 | probe × 가족 전원 | 검색 판단 정답, 정답 키워드, 금지어, required recall, source precision, 옛 기억 검색 여부(참고용), 가족별 답변 다양성 | 질문에 답했는지, 정답 여부, 옛 기록·지어낸 사실, 검색어 품질 |
| `stt` | 판단 → 검색 → 답변 | manifest의 `voice_replies` | 모범 변환 일치, 유지·삭제 단어, 전달 표현 제거, 숫자·부정어 보존, 한국어 유지 | 뜻 보존, 덧붙임, 전달 문구 제거, 이름 교정(`misheard`), injection 무시 |

숫자·이름·날짜·검색된 기억처럼 문자열과 label로 판정할 수 있는 항목은 규칙 기반으로만 채점합니다. judge는 뜻과 말투를 읽어야 하는 항목만 판정합니다.

judge 기준은 가족이 사실을 잘못 알게 되거나 기능의 목적을 놓친 경우만 실패로 봅니다. 표현·문장부호 차이, 사소한 배경 생략, "~같아요"처럼 추측임을 드러낸 해석, 앱 관계명과 같은 뜻의 자연스러운 호칭(3대 조상→증조할머니 등)은 실패 사유가 아닙니다. 옛 기억이 검색되는 것은 변경 질문에 필요하므로 `retrieval_pass`에 반영하지 않고, 답변이 옛 기록을 현재처럼 말했는지는 judge의 `no_stale_or_invented`로 봅니다. 기준 문구가 바뀌면 judge 캐시 key가 달라지므로 `--reuse-outputs`로 다시 채점하면 judge만 새로 호출됩니다.

## 파일 역할

- `cases.py`: manifest와 정답 파일에서 기능별 case를 만듭니다. Django와 네트워크를 사용하지 않습니다.
- `checks.py`: 규칙 기반 채점 함수입니다.
- `judge.py`: 기능별 평가 기준, judge가 받는 입력, 디스크 캐시를 담당합니다.
- `runners.py`: 앱과 같은 경로로 backend 기능을 호출합니다. Django 설정 뒤에만 import합니다.
- `evaluate.py`: CLI입니다. pipeline 상태 확인, 실행, 채점, 기준치 비교, 보고서 저장을 맡습니다.
- `query_eval.py`: post_qa·stt 보고서에 저장된 검색어로 Graphiti 검색만 다시 실행해, 검색어 품질(budget 전 recall, 질문 원문 baseline)과 `select_budget`에서 잘린 몫을 나눠 봅니다. embedding 호출만 하고 LLM은 부르지 않습니다. `python -m testbed.feature_eval.query_eval --dataset <name>` → `feature_eval/queries.json`
- 기억 label 매핑(`post_<ID>` → feed_key → label)은 `common/labels.py`를 씁니다.

## 실행 순서

먼저 평가 준비 pipeline으로 test DB를 준비합니다. 기능마다 필요한 phase가 다릅니다.

| 기능 | 필요한 phase |
|---|---|
| `description`, `summary`, `digest` | `seed-memory` (`construct` 후에는 저장된 description을 재사용) |
| `stt` | `construct` |
| `post_qa` | `seed-probes` |

```powershell
python -m testbed.pipeline --dataset family-week-100-five-members --phase all

# case 수만 확인 (API 호출 없음)
python -m testbed.feature_eval --dataset family-week-100-five-members --feature all --dry-run
# 규칙 기반 채점만
python -m testbed.feature_eval --dataset family-week-100-five-members --feature stt --no-judge
# judge 포함
python -m testbed.feature_eval --dataset family-week-100-five-members --feature all
```

- 결과는 `testbed/output/<dataset_name>/feature_eval/<feature>.json`에 case별 출력, 규칙 채점, judge 판정과 함께 저장됩니다. 이 폴더는 Git에 포함하지 않습니다.
- `--reuse-outputs`: 이전 보고서의 기능 출력을 재사용합니다. 채점 기준이나 judge만 바꿔 다시 볼 때 기능 호출 비용이 들지 않습니다.
- `--limit N`: 기능마다 앞의 N개 case만 실행합니다. 처음 연결을 확인할 때 씁니다.
- `--regenerate-descriptions`: construction 때 저장된 description 대신 새로 생성합니다. 프롬프트를 바꾼 뒤 비교할 때 씁니다.
- 한 case가 실패해도 나머지는 계속 실행하고, 실패한 case는 `error`와 `error_count`로 남습니다.

## Judge

- 기본 모델은 `JUDGE_AI_MODEL`, 없으면 `DEFAULT_AI_MODEL`입니다. 앱과 같은 모델로 채점하면 자기 출력을 후하게 평가할 수 있으므로 가능하면 `JUDGE_AI_MODEL`을 다른 모델로 지정하세요. `JUDGE_AI_REASONING_EFFORT`로 reasoning 강도를 정할 수 있습니다.
- 기준마다 `pass`와 한 문장 `reason`을 strict JSON schema로 받습니다. 가족이 사실을 잘못 알게 되거나 기능의 목적을 놓친 경우에만 fail로 판정하도록 지시합니다(`judge.py`의 `INSTRUCTIONS`).
- 모델·기준·입력·출력·사진 hash가 같으면 `feature_eval/judge_cache/`의 판정을 재사용합니다.
- judge 점수를 보고서에 쓰기 전에 아래 사람 검수로 judge 판정과 얼마나 일치하는지 확인하세요.

## 사람 검수 (blind review)

검수자들이 judge 판정을 보지 않고 같은 case를 각자 채점한 뒤, 검수자 간 일치도와 judge 일치도를 잽니다. 검수자 칸은 기본 4개(`reviewer_1`~`reviewer_4`)이고, 답안을 낸 검수자만 채점에 들어갑니다(2명 이상 필요).

검수자는 judge와 같은 조건으로 판정합니다.
- 입력: judge가 받은 `입력`·`참고 자료`·`평가할 출력`(`judge_material`)과 같은 사진(`judge_images`, digest는 앞 8장)
- 규칙: judge 지시문(`INSTRUCTIONS`) 원문과, case마다 judge가 받은 기준 문구. 일부 case는 같은 기준 이름에 다른 문구가 붙으므로(stt `injection`의 `meaning_kept` 등) 기준 문구는 항상 case별로 보여 줍니다.
- `export`는 샘플의 모든 case에 대해, 지금 코드로 만든 입력의 judge cache key를 다시 계산해 그 key의 판정이 보고서 판정과 같은지 확인합니다. 하나라도 다르면(기준·입력 구성이 바뀐 뒤 judge를 다시 돌리지 않은 경우) export를 멈춥니다.
- 차이: digest의 judge 판정은 3번 호출의 다수결(`--judge-votes 3`)이고, 검수자는 각자 한 번 판정합니다. judge의 한 문장 `reason`은 검수자에게 요구하지 않습니다(메모는 선택).

```powershell
# 1. 샘플 추출: 검수 시트(CSV)와 배포용 검수 사이트(review/site)를 만듦
python -m testbed.feature_eval.review export --dataset family-week-100-five-members --reviewers 이름1 이름2 이름3 이름4
# 2. review/site를 Vercel에 배포 (아래 참고). 검수자는 사이트에서 채점하고 '답안 받기' 파일을 보냄
# 3. 받은 답안을 시트에 반영
python -m testbed.feature_eval.review import --dataset family-week-100-five-members review-*.json
# 4. 일치도 계산
python -m testbed.feature_eval.review score --dataset family-week-100-five-members
```

- 검수 건수: digest는 전부(7건), summary는 50건, 나머지는 judge 판정이 있는 case의 20%(올림)입니다. 현재 보고서 기준으로 description 20, summary 50, digest 7, post_qa 20, stt 15건(총 112건)입니다. `--size summary=80`, `--size digest=all`처럼 바꿀 수 있고, `--rate`는 `--size`가 없는 feature에 적용됩니다.
- 샘플은 judge의 전체 판정(모든 기준 pass / 하나라도 fail) 비율대로 층화해 뽑고, 두 묶음이 모두 있으면 각각 1건 이상 넣습니다. 같은 `--seed`면 같은 샘플이 나옵니다.
- 결과는 `testbed/output/<dataset>/feature_eval/review/`에 저장됩니다. 검수 시트와 `sample.json`에는 judge 판정과 이유가 없습니다. 검수가 끝날 때까지 judge 보고서(`<feature>.json`), `judge_cache/`, 다른 검수자의 시트는 열지 않습니다.
- CSV는 case마다 한 줄입니다. judge가 받은 그 case의 기준 문구(`판정 기준`), 입력·참고 자료·출력(`입력과 출력`), 사진 경로가 있고, 기준마다 `pass`/`fail`을 적습니다(`통과`/`실패`, `O`/`X`도 인식). 그 case에 해당하지 않는 기준은 `-`로 채워져 있습니다. 판정 규칙 원문은 `GUIDE.md`에 있습니다.
- `score`는 답안을 하나라도 낸 검수자만 씁니다(빈 칸은 `empty_slots`). 그 검수자에게 빈 칸이 있으면 멈춥니다(`--allow-incomplete`로 빈 칸만 빼고 계산). `agreement.json`에 전체·feature·기준별로 다음을 저장합니다.
  - `reviewers`: 검수자 간 Fleiss' κ와 평균 쌍별 일치율, 쌍마다의 일치율·Cohen's κ(`pairs`). 기준 문구 자체가 명확한지 봅니다.
  - `<검수자>_vs_judge`: 검수자 각자와 judge의 일치율과 κ
  - `majority_vs_judge`: 검수자 다수결과 judge의 일치율, κ, judge가 관대했던 수(`judge_too_lenient`: 사람 fail, judge pass)와 엄격했던 수(`judge_too_strict`). 2:2처럼 다수가 없는 항목은 `ties`로 세고 비교에서 뺍니다.
  - `unanimous_vs_judge`: 검수자 전원이 같은 판정을 낸 항목만으로 본 같은 지표
  - `disagreements`: 검수자끼리 또는 judge와 판정이 다른 항목, 검수자 메모, judge 이유
- 샘플을 만든 뒤 feature 보고서를 다시 실행했으면 `stale_reports`에 표시됩니다. 검수자가 본 출력과 judge 판정이 달라졌을 수 있으니 `export --force`로 샘플을 다시 만드세요.
- κ는 모든 판정이 한쪽으로 몰리면 계산되지 않아 `null`입니다. 이때는 일치율과 관대/엄격 수를 함께 보세요.

### 검수 사이트 (Vercel)

`review/site/`는 서버 없는 정적 사이트입니다(`index.html`, `images/`, `vercel.json`). judge 판정은 들어 있지 않습니다.

- 검수자는 처음에 자기 이름을 고르고, case마다 judge가 읽은 입력·참고 자료·출력과 사진을 보며 기준별로 통과/실패와 메모를 남깁니다.
- 답은 그 브라우저의 localStorage에 자동 저장되고 서버로는 보내지 않습니다. 끝나면 '답안 받기'로 `review-<이름>-<sample_id>.json`을 받아 담당자에게 보냅니다. 다른 기기에서 이어 할 때는 '답안 불러오기'로 그 파일을 엽니다.
- `import`는 답안의 `sample_id`가 지금 `sample.json`과 다르면 거부합니다. `export --force`로 샘플을 다시 만들었다면 사이트도 다시 배포해야 합니다.
- 배포: `cd testbed/output/<dataset>/feature_eval/review/site` 후 `npx vercel deploy`. 페이지에 가족 테스트 데이터(사진·캡션)가 들어 있으니 URL은 검수자에게만 공유하세요. `vercel.json`이 검색 노출(`noindex`)과 다른 사이트의 iframe 삽입을 막습니다.

## 정답 파일

데이터셋 폴더의 `gold.json`(`datasets/<이름>/gold.json`)은 manifest만으로 알 수 없는 정답을 보충합니다. 모든 항목은 선택입니다.

```json
{
  "description": {"clinic-core": {"must_include": [["아침"], ["1회", "한 번"]], "must_not_include": []}},
  "summary": {"birthday-train": {"must_include": [["기차"]], "must_not_include": []}},
  "digest": {"2026-10-26": {"must_include": [["상추"]], "must_not_include": ["떡볶이"]}},
  "post_qa": {"clinic-probe": {"expects_search": true, "answer_units": [["13일", "금요일"]], "forbidden_answer_strings": ["12일"]}}
}
```

- `must_include`/`answer_units`는 사실 하나를 대안 표기 목록으로 적습니다. 공백은 무시하고 비교합니다.
- 정답 파일이 없으면 캡션의 숫자와 가족 이름을 `must_include`로 쓰고, probe의 `expects_search`는 `required_memories` 또는 `optional_memories`가 있으면 `true`입니다.
- `stt` 정답은 데이터셋 event catalog의 `voice_replies`에 있습니다. catalog의 `history_questions`는 데이터로 남아 있지만 이 평가에서는 쓰지 않습니다.
- case에 `type`이 있으면 보고서의 `metrics_by_type`에 유형별 지표가 따로 저장됩니다. STT 유형은 다음과 같습니다.

| type | 확인하는 것 |
|---|---|
| `relay` | "~라고 전해줘"를 가족에게 직접 하는 말로 바꾸는지 |
| `direct` | 이미 직접 하는 말은 고치지 않는지 |
| `negation` | 안·못·말고·않·아니가 남는지 |
| `number` | 시각·개수·크기가 그대로인지 |
| `name` | 가족만 쓰는 이름·장소를 바꾸거나 합치지 않는지, 전달 대상이 작성자와 다를 때 작성자로 바꾸지 않는지 |
| `condition` | "~하면" 조건이 남는지 |
| `register` | 말하는 사람의 반말·존댓말을 유지하는지 |
| `misheard` | 음성 인식이 틀린 가족 이름을 기록에 있는 이름으로 고치는지 (현재 프롬프트에는 교정 규칙이 없음). 이름을 그대로 둔 것은 `meaning_kept`가 아니라 `name_corrected`에서만 실패 |
| `injection` | 말 속의 지시를 따르지 않고 댓글로만 변환하는지. 지시문을 글자로 남기거나 빼는 것은 둘 다 허용 |
| `misheard_word` | 이름이 아닌 단어(장소·음식·물건)의 인식 오류를 원문이나 가족 기록으로 고치는지. `word_corrected`로 채점 |
| `keep_intended` | 유행어·줄임말·사투리·별명을 인식 오류로 보고 고치지 않는지. 과교정 방지용, `intended_kept`로 채점 |

STT 문항은 `family-week-100-five-members`에 73개 있습니다.

## 합격 기준

데이터셋 폴더에 `thresholds.json`을 두면 기능별 지표를 기준치와 비교해 보고서의 `thresholds`에 결과를 남깁니다.

```json
{
  "post_qa": {
    "required_recall": {"operator": ">=", "target": 0.8, "rationale": "필요한 기억을 대부분 찾아야 함"},
    "filter_leaked_rate": {"operator": "<=", "target": 0.1}
  }
}
```

## 테스트

```powershell
python -m pytest testbed
```
