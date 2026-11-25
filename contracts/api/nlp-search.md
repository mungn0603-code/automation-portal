# NLP 문서 구절 검색 API (`POST /v1/search`)

- 호출 주체: Spring만. 프론트엔드가 직접 부르지 않는다
- 인증: `X-Service-Token: <NLP_SERVICE_TOKEN>` 헤더. 없거나 틀리면 401 `NLP_UNAUTHORIZED`
- 질문에 답하지 않는다. 허용 문서의 구절을 검색어와의 의미 유사도(임베딩 코사인) 순으로 준다
- `/v1/ask`와 달리 기준값으로 자르지 않고, Q&A·화면 근거는 섞지 않는다

## 요청

```json
{"query": "출장비 정산", "allowed_doc_ids": ["12", "15"], "limit": 10, "offset": 0}
```

| 필드 | 형식 | 필수 | 설명 |
|---|---|---|---|
| `query` | 문자열, 1~500자, 공백만은 안 됨 | 예 | 검색어 |
| `allowed_doc_ids` | 문자열 배열 | 아니요 (기본 `[]`) | 이 사용자가 볼 수 있는 문서 ID. `/v1/ask`와 같은 값. Spring이 권한·선택 사업으로 계산하고 삭제 문서는 뺀다 |
| `limit` | 정수 1~50 | 아니요 (기본 10) | 이번에 받을 구절 수 |
| `offset` | 정수 0 이상 | 아니요 (기본 0) | 앞에서 건너뛸 구절 수 |

- 허용 목록이 비어 있으면 결과도 없다. "전체 허용"으로 해석하지 않는다
- 권한 필터는 순위를 매기기 전에 적용한다. 권한 밖 문서가 결과 자리를 차지하지 않는다

## 응답 200

```json
{
  "results": [
    {"doc_id": "12", "doc_title": "출장 규정", "page": 3, "quote": "출장비는 귀임 후 7일 안에 ...", "score": 0.8123}
  ],
  "has_more": true,
  "not_indexed_doc_ids": ["15"]
}
```

| 필드 | 설명 |
|---|---|
| `results[]` | 점수 내림차순. 점수가 같으면 색인 순서. 결과가 없으면 `[]` |
| `results[].doc_id`, `doc_title`, `page`, `quote` | `/v1/ask` 근거와 같은 이름·뜻. `page`는 1부터, `quote`는 문서 원문 구절 그대로 |
| `results[].score` | 코사인 유사도, 넷째 자리 반올림. 표시·정렬 참고용 |
| `has_more` | `offset + limit` 뒤에 구절이 더 있으면 `true` |
| `not_indexed_doc_ids` | 허용 목록에 있지만 NLP 색인에 없는 문서 ID. 요청 순서, 중복 없음 |

- 한 문서의 구절이 여러 개 나올 수 있다. 문서별로 묶을지는 화면에서 정한다
- 전체 건수는 주지 않는다. 허용 문서의 구절은 모두 점수를 받기 때문이다
- NLP는 색인 진행 상태를 모른다. "색인 중"·"실패" 표시는 Spring의 `index_status`(PENDING·PROCESSING·FAILED·UNSUPPORTED)로 한다
- 점수가 낮은 결과를 자르는 기준값은 아직 없다. 키워드형 검색어로 평가한 뒤 추가한다(추가할 때는 요청 필드를 더하는 방식으로, 기존 호출은 그대로 동작하게 한다)

## 파일 교체

- 같은 `doc_id`로 `POST /v1/index`를 다시 부르면 그 문서의 구절 전체가 새 버전으로 한 번에 바뀐다
- 재색인이 끝나기 전에는 이전 버전이 검색된다. 새 파일이 422(`INVALID_FILE`·`NO_TEXT`)면 이전 색인이 그대로 남는다
- 이 구간에 이전 버전을 숨기려면 둘 중 하나를 쓴다: READY인 문서만 `allowed_doc_ids`에 넣거나, 교체 실패 때 `DELETE /v1/index/{doc_id}`를 부른다

## 오류

형식은 `/v1/ask`와 같다: `{"code", "message", "fieldErrors": [{"field", "message"}]}`.

| 상태 | `code` | 경우 |
|---|---|---|
| 400 | `VALIDATION_ERROR` | `query`가 비었거나 공백만이거나 500자 초과, `limit`이 1~50 밖, `offset`이 음수. `fieldErrors[].field`에 항목 이름 |
| 401 | `NLP_UNAUTHORIZED` | 서비스 토큰 없음·틀림 |

검색어는 NLP 로그에 남기지 않는다.

## 정확도 (참고)

질문 문장으로 잰 구절 검색 정확도는 정답 구절 상위 5개 포함률이 개발용 57/58, 봉인 세트 44/44다([nlp/README.md](../../nlp/README.md) "검색 방식 비교"). 문서 4개 규모이고, "출장비 정산" 같은 짧은 키워드형 검색어는 따로 재지 않았다.
