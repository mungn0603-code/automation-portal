# 관리자 안내: 물어보기 (NLP)

물어보기가 쓰는 지식을 고치고 결과를 확인하는 방법이다. 팀 관리자 매뉴얼(`docs/admin-manual/`)의 물어보기 절 원고로 쓴다.

> 관리 화면은 아직 없다(사이드바 "물어보기 관리" 메뉴는 꺼져 있음). Spring 관리 API는 있다. 질문 기록·답 없음 처리(PR #41), 의도·예시·Q&A 등록·수정·비활성화와 질문 기록 보관 설정(PR #43, [contracts/api/nlp-management.md](../../contracts/api/nlp-management.md))이다. 하지만 Spring이 NLP로 지식을 보내는 `PUT /v1/kb` 송신과 문서 업로드 때 색인 호출은 후속 구현이다 ([contracts/api/nlp-spring-storage.md](../../contracts/api/nlp-spring-storage.md) 1절). 그래서 지금은 아래처럼 두 곳을 같이 고친다. 송신이 구현되면 NLP 지식 파일 쪽 일은 없어지고, 화면이 생기면 API 호출을 화면 기준으로 고친다.
>
> | 고칠 것 | Spring 관리 API (원본, 허용 목록) | NLP 지식 파일·API (실제 답) |
> |---|---|---|
> | Q&A | 필요. 활성 Q&A의 공개 사업으로 사용자별 허용 목록을 만든다 | 필요. 답 문장은 여기서 나온다 |
> | 의도·예시 | 원본으로 같게 저장해 둔다. 지금은 답에 영향 없음 | 필요. 고쳐야 답에 반영된다 |
> | 문서 | 문서 관리 API 없음 | `POST /v1/index` 직접 호출 (2절) |

## 0. 물어보기가 답하는 것

물어보기는 답 문장을 새로 만들지 않는다. 등록된 근거 셋 중 하나를 찾아 그대로 보여 준다.

| 근거 | 어디서 오나 | 보이는 것 |
|---|---|---|
| 등록된 안내 (Q&A) | `qa.csv` | 등록 질문과 답변, 출처 문서·쪽 |
| 문서 구절 | 올린 PDF | 문서 이름·쪽·인용 |
| 화면 | `intents.csv`에서 `target_type`이 `SCREEN`인 의도 | 화면 경로 (예: `/my-tasks`) |

확신이 높으면 바로 답하고, 애매하면 후보를 최대 3개 보여 주고("되묻기"), 맞는 근거가 없으면 답 없음으로 알린다. 같은 대화에서 답 없음이 처음이면 다시 말해 달라고, 두 번째부터는 담당자에게 문의하라고 안내한다. 사용자는 자기 사업에 공개된 문서·Q&A만 받는다.

## 1. 의도·예시·Q&A 고치기

지식 파일은 NLP 지식 폴더(`NLP_KB_DIR`, 개발은 `seed/dummy-pack/07_물어보기/`)에 있다.

| 파일 | 열 | 고칠 때 |
|---|---|---|
| `intents.csv` | `intent_key,name,business,target_type,target` | 주제(의도)를 더하거나 이름을 바꿀 때. `target_type`은 `QA`·`DOC`·`SCREEN` |
| `intent_examples.csv` | `intent_key,example` | 사용자가 실제로 쓰는 말투를 더할 때 (3절) |
| `qa.csv` | `qa_key,business,question,answer,source_doc,source_page` | 안내 답변을 더하거나 고칠 때. `business`는 비우면 모든 사업, 여러 사업은 `사업 1;사업 2`. `source_doc`은 PDF를 올릴 때 쓴 제목과 같아야 출처가 붙는다 |
| `intent_definitions.yaml` | 의도별 정의·상황 문장, 핵심 명사 | 의도의 뜻을 바꿀 때. 담당자 확인이 필요하다 |

순서

1. 파일을 고친다. 엑셀로 열었다면 UTF-8 CSV로 저장한다.
2. NLP를 다시 시작한다. 지식은 시작할 때 읽는다.
   - 주의: `NLP_DATA_DIR/kb/`에 Spring이 보낸 지식 판이 있으면 그쪽이 먼저다. 지금은 Spring이 보내지 않으므로 보통 비어 있다.
3. 4절대로 평가를 다시 재서 오답이 생기지 않았는지 본다.
4. Spring에도 같은 내용을 저장한다 ([contracts/api/nlp-management.md](../../contracts/api/nlp-management.md), 관리자 로그인 필요).

   | 할 일 | API | 맞출 값 |
   |---|---|---|
   | Q&A 새로 | `POST /api/admin/nlp/qa` | `qaKey` = `qa.csv`의 `qa_key` |
   | Q&A 수정·비활성화 | `GET`으로 상세를 받아 고친 뒤 `PUT /api/admin/nlp/qa/{qaId}` (전체 편집본) | 같음 |
   | 의도·예시 새로 | `POST /api/admin/nlp/intents` | `intentKey` = `intents.csv`의 `intent_key` |
   | 의도·예시 수정·비활성화 | `GET`으로 상세를 받아 고친 뒤 `PUT /api/admin/nlp/intents/{intentId}` (예시는 전체 목록) | 같음 |

   - Spring은 지우지 않고 `active: false`로 비활성화한다. 비활성 Q&A는 허용 목록에서 빠지므로 `qa.csv`에 남아 있어도 답으로 나가지 않는다.
   - Q&A를 비활성화하면 그 Q&A를 가리키는 의도도 같이 비활성화한다. Spring은 자동으로 바꾸지 않는데, 그대로 두면 송신이 구현됐을 때 NLP가 지식 판 전체를 거절한다 ([contracts/api/nlp-kb.md](../../contracts/api/nlp-kb.md) 4절).
   - 저장에는 상세 조회(새로 등록이면 `GET /api/admin/nlp/knowledge`)에서 받은 `revision`을 보낸다. 409면 다른 관리자가 먼저 고쳤거나 키가 겹친 것이니 최신 상세를 다시 보고 저장한다.
   - Spring 저장 성공은 NLP 반영이 아니다. NLP가 쓰는 판은 NLP `GET /health`의 `kb_revision`이고, 송신 전에는 바뀌지 않는다.

## 2. 문서 올리기·삭제

NLP는 밖으로 열려 있지 않다. 서버 안에서 호출한다(개발은 `127.0.0.1:8000`). 토큰은 `NLP_SERVICE_TOKEN` 값이다.

```bash
# 올리기 또는 교체 (같은 doc_id면 바꿔 끼운다)
curl -X POST http://127.0.0.1:8000/v1/index -H "X-Service-Token: $NLP_SERVICE_TOKEN" \
  -F doc_id=7 -F "title=사내 생활 안내서 (예시)" -F file=@사내생활안내서.pdf

# 삭제
curl -X DELETE http://127.0.0.1:8000/v1/index/7 -H "X-Service-Token: $NLP_SERVICE_TOKEN"
```

- `doc_id`는 Spring의 문서 ID와 같아야 한다. Spring이 사용자별 허용 문서를 그 ID로 보낸다.
- `title`은 `qa.csv`의 `source_doc`과 같게 쓴다.
- 결과: 200은 등록됨. 422 `INVALID_FILE`은 PDF가 아님, 422 `NO_TEXT`는 글자가 없음(스캔 PDF 등)이다. 422면 기존 색인은 그대로 남는다. 삭제할 문서가 없으면 404다.
- 올린 문서는 `NLP_DATA_DIR`에 저장돼 다시 시작해도 남는다. 다시 시작할 필요는 없다.

## 3. 답 없음 질문 처리

질문 기록은 Spring에 있다. 질문 원문 대신 개인정보를 가린 질문만 저장한다.

1. 답 없음 질문을 모은다: `GET /api/admin/questions?status=no_answer&handled=false` (관리자 로그인 필요, [contracts/api/questions.md](../../contracts/api/questions.md) 4절).
2. 질문마다 셋 중 하나로 정한다.
   - 지식에 답이 있는데 못 찾았다 → 예시를 보강한다(아래).
   - 답이 지식에 없다 → 담당자에게 확인해 Q&A를 더하거나 문서를 올린다 (1·2절).
   - 회사 업무와 관계없는 질문이다 → 그대로 둔다.
3. 처리했다고 표시한다: `POST /api/admin/questions/{id}/handle`. 처리자와 시각이 남는다.

질문 기록 보관 기간은 `GET`·`PUT /api/admin/questions/retention`으로 정한다([contracts/api/questions.md](../../contracts/api/questions.md) 7절). 기본은 삭제 안 함이고, 일수를 정하면 그보다 오래된 기록을 Spring이 주기적으로 지운다. 처리하지 않은 답 없음 질문은 기간과 관계없이 남는다. 바꿀 때는 조회한 `version`을 함께 보낸다.

예시 보강 방법

- 질문 문장을 그대로 예시로 넣지 않는다. 그 질문에만 맞춰지고 비슷한 다른 말은 여전히 못 찾는다.
- 무엇 때문에 헷갈렸는지 낱말을 찾아, 그 낱말을 맞는 의도 쪽 표현으로 넣는다. 예: "노트북 거치대 신청"이 와이파이로 갔다면 비품 신청 예시에 "노트북 받침대 하나 신청할게요"처럼 넣는다.
- 한 의도에 몇 개씩만 더하고 4절로 다시 잰다. 다른 의도의 정답이 줄면 되돌린다.

## 4. 평가 다시 재기와 결과 읽기

`nlp/` 폴더에서 실행한다. 실제 모델을 쓴다.

```bash
python -m eval.run_eval                       # 저장소의 네 세트(개발용·테스트·범위 밖 둘)
python -m eval.run_eval --questions 세트.csv   # 운영 측이 준 세트 (열: question,intent)
```

결과는 `eval/results/report_<모델>_<세트>.md`다(`--questions`는 `eval/results/experiments/`). 보고서에서 볼 것

| 위치 | 볼 것 | 기준 |
|---|---|---|
| 맨 위 "명세 합격 기준" | 의도 상위 3개 포함률 | 0.8 이상이면 통과 |
| "현재 설정 결과" 표 | 최종 정답률 = 바로 답해서 맞음 + 후보를 골라 맞음 | 고치기 전보다 줄면 안 된다 |
| 같은 표 | 답 있음 오답률, 답 없음 즉답률 | 0이어야 한다. 틀린 안내를 바로 주는 경우다 |
| "틀린 것과 답 있는데 거절한 것" | 질문별 실패 이유 | 3절 예시 보강의 재료 |
| 맨 위 "설정 지문" | 서비스 `GET /health`의 `config_fingerprint`와 같은지 | 다르면 다른 지식·설정으로 잰 결과다 |
