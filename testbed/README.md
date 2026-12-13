# TalkDock AI Testbed

같은 가족 게시물로 사진 설명, 게시물 요약, 하루 요약, 게시물 질의응답, 음성 인식 결과 보정을 평가합니다.

기존 실험 결과는 [가족 기억 검색 평가](memoryqa_scaling/RESULTS.md)와 [검색 방식 비교](search_experiments/README.md)에서 확인할 수 있습니다. 두 실험은 아래 기능별 평가와 별도로 진행했습니다.

## 기능별 평가

[백엔드 실행 환경](../README.md#run-locally)을 준비하고 저장소 루트에서 실행합니다.

| 데이터셋 | 구성 | 결과 폴더 |
| --- | --- | --- |
| `example` | 가족 4명, 게시물 20개 | `testbed/output/family-week-v1/` |
| `family-week-100-five-members` | 가족 5명, 게시물 100개 | `testbed/output/family-week-100-five-members/` |

처음 평가할 때는 [준비 단계](pipeline/README.md)를 실행해 테스트 DB와 검색용 그래프를 만듭니다. 이 과정에서 사진을 내려받고 Neo4j와 유료 OpenAI API를 사용합니다. 준비가 끝난 데이터셋은 이 단계를 건너뛰세요. 다시 빌드하면 진행 기록이 초기화됩니다.

```sh
python -m testbed.pipeline --dataset family-week-100-five-members --phase all
```

`--dry-run`으로 API 호출 없이 기능별 문항 수를 확인합니다. 마지막 명령은 모델을 호출해 답변을 생성하고 채점하므로 비용이 발생합니다.

```sh
python -m testbed.feature_eval --dataset family-week-100-five-members --feature all --dry-run
python -m testbed.feature_eval --dataset family-week-100-five-members --feature all
```

결과 폴더의 `feature_eval/<feature>.json`에 모델 응답과 채점 결과가 저장됩니다.
입력을 바꾸려면 [데이터셋 설정](datasets/README.md)을, 특정 기능만 평가하거나 기존 응답을 다시 채점하려면 [평가 옵션](feature_eval/README.md)을 참고하세요.

## 가족방 ID와 Graphiti

Graphiti는 가족방 ID를 기준으로 `family_<ID>` 그룹에 기억을 저장합니다.
테스트용 ID는 데이터셋 이름에서 계산한 1000~9999 사이의 값입니다.
같은 Neo4j에서 다른 가족방과 ID가 겹치면 데이터셋의 `config.json`에 고유한 `family_id`를 지정한 뒤 테스트 DB를 만드세요.

## 오프라인 테스트

외부 API 호출 없이 데이터셋 생성과 평가 코드를 검사합니다.

```sh
python -m pytest testbed/tests -c testbed/pytest.ini
```
